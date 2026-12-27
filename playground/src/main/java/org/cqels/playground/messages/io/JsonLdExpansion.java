package org.cqels.playground.messages.io;

import java.io.StringReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import no.hasmac.jsonld.JsonLd;
import no.hasmac.jsonld.JsonLdError;
import no.hasmac.jsonld.JsonLdOptions;
import no.hasmac.jsonld.document.JsonDocument;
import no.hasmac.jsonld.loader.DocumentLoader;

/**
 * Expands a JSON-LD document before RDF4J 5.3.3 converts it, and refuses what the conversion would
 * change without an error. In expanded form a keyword alias, a map key and a term's type are all
 * plain {@code @id} and {@code @type}, so one check covers every way to write them.
 *
 * <p>Refused, with an {@link IllegalArgumentException}:
 * <ul>
 *   <li>a relative IRI that is no valid reference ({@code s t}, {@code sensor[1]}), which the
 *       processor (hasmac-json-ld 0.10.2) resolves to the base IRI itself;</li>
 *   <li>a base direction ({@code @direction}), which it drops
 *       (<a href="https://github.com/cqels/CQELS4J/issues/133">#133</a>), and a malformed language
 *       tag;</li>
 *   <li>a number beyond {@code xsd:double};</li>
 *   <li>in a {@code @json} literal, a number whose value its canonical form would change: one of
 *       10^21 or more, one below 10^-6, or one with more digits than a double holds.</li>
 * </ul>
 * A number typed {@code xsd:decimal} or {@code xsd:integer} that JSON-LD 1.1 would write with an
 * exponent ({@code 2.15E1}, which those types do not allow) keeps its plain digits instead.
 *
 * <p>The playground and the SPARQL endpoint are separate projects; each has this class.
 */
final class JsonLdExpansion {

    private static final String MARKER = "#cqels4j-unresolved";
    private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
    private static final BigDecimal E21 = BigDecimal.TEN.pow(21);

    private JsonLdExpansion() {
    }

    /**
     * The document's expanded form; empty if it holds no triple. Parse it with no base IRI: what is
     * still relative in it is so because the document says {@code "@base": null}, and no RDF comes of it.
     */
    static ArrayNode expand(JsonNode document, String baseIri, DocumentLoader loader, JsonMapper json) {
        ArrayNode expanded = run(document, baseIri, loader, json);
        if (!baseIri.isEmpty() && (document.findValue("@base") != null || hasIri(expanded, baseIri, false))) {
            // A reference may have collapsed to a base. Expand again with every base marked and ""
            // written "#", which means the same document but does not resolve to the marked base.
            String marked = baseIri.replaceFirst("#.*", "") + MARKER;
            if (hasIri(run(marked(document), marked, loader, json), MARKER, true)) {
                throw new IllegalArgumentException("a relative IRI with a character no IRI may contain, or"
                        + " otherwise not a valid reference; it would become the base IRI");
            }
        }
        for (int i = expanded.size() - 1; i >= 0; i--) {
            if (expanded.get(i).isNull()) {                 // what is left of a @graph with no triple
                expanded.remove(i);
            }
        }
        check(expanded);
        return expanded;
    }

    private static ArrayNode run(JsonNode document, String base, DocumentLoader loader, JsonMapper json) {
        try {
            JsonLdOptions options = new JsonLdOptions();
            options.setDocumentLoader(loader);
            options.setUriValidation(false);                // as RDF4J sets it; RDF4J checks IRIs itself
            options.setExceptionOnWarning(true);
            if (!base.isEmpty()) {
                options.setBase(new URI(base));
            }
            JsonDocument input = JsonDocument.of(new StringReader(json.writeValueAsString(document)));
            return (ArrayNode) json.readTree(JsonLd.expand(input).options(options).get().toString());
        } catch (JsonLdError | URISyntaxException | JsonProcessingException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    private static JsonNode marked(JsonNode node) {
        if (node.isTextual() && node.textValue().isEmpty()) {
            return JsonNodeFactory.instance.textNode("#");
        }
        if (node instanceof ArrayNode array) {
            ArrayNode copy = JsonNodeFactory.instance.arrayNode();
            array.forEach(item -> copy.add(marked(item)));
            return copy;
        }
        if (node instanceof ObjectNode object) {
            ObjectNode copy = JsonNodeFactory.instance.objectNode();
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                JsonNode value = field.getValue();
                copy.set(field.getKey().isEmpty() && !object.has("#") ? "#" : field.getKey(), field.getKey().equals("@base") && value.isTextual()
                        ? JsonNodeFactory.instance.textNode(value.textValue().replaceFirst("#.*", "") + MARKER)
                        : marked(value));
            }
            return copy;
        }
        return node;
    }

    private static boolean hasIri(JsonNode node, String iri, boolean suffix) {
        if (node instanceof ObjectNode object) {
            if (isJsonLiteral(object)) {
                return false;
            }
            for (String key : new String[] {"@id", "@type"}) {
                JsonNode value = object.path(key);
                for (JsonNode item : value.isArray() ? value : JsonNodeFactory.instance.arrayNode().add(value)) {
                    if (suffix ? item.asText().endsWith(iri) : item.asText().equals(iri)) {
                        return true;
                    }
                }
            }
        }
        for (JsonNode child : node) {
            if (hasIri(child, iri, suffix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isJsonLiteral(JsonNode node) {
        return node.has("@value") && node.path("@type").asText().equals("@json");
    }

    private static void check(JsonNode node) {
        if (node.has("@direction")) {
            throw new IllegalArgumentException("@direction, which RDF4J 5.3.3 would drop (#133)");
        }
        if (isJsonLiteral(node)) {
            checkJsonNumbers(node.get("@value"));
            return;
        }
        if (node instanceof ObjectNode object && node.path("@value").isNumber()) {
            BigDecimal number = node.get("@value").decimalValue();
            if (!Double.isFinite(number.doubleValue())) {
                throw new IllegalArgumentException("the number " + number + ", beyond the range of xsd:double");
            }
            String type = node.path("@type").asText();
            boolean whole = number.stripTrailingZeros().scale() <= 0;
            if ((type.equals(XSD + "decimal") && number.scale() < 1000 || type.equals(XSD + "integer") && whole)
                    && (!whole || number.abs().compareTo(E21) >= 0)) {
                object.put("@value", number.toPlainString());
            }
        }
        node.forEach(JsonLdExpansion::check);
    }

    private static void checkJsonNumbers(JsonNode node) {
        if (node.isNumber() && node.decimalValue().signum() != 0) {
            BigDecimal number = node.decimalValue();
            double d = number.doubleValue();
            if (!Double.isFinite(d) || Math.abs(d) >= 1e21 || Math.abs(d) < 1e-6
                    || new BigDecimal(Double.toString(d)).compareTo(number) != 0) {
                throw new IllegalArgumentException("the number " + number + " in a @json literal, whose value"
                        + " RDF4J 5.3.3 would change");
            }
        }
        node.forEach(JsonLdExpansion::checkJsonNumbers);
    }
}
