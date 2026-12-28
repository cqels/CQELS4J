package org.cqels.playground.messages;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

import org.cqels.engine.CQELSEngine;
import org.cqels.engine.DataStream;
import org.cqels.playground.messages.io.RdfMessageLog;
import org.cqels.stream.GraphStreamElement;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Statement;
import org.eclipse.rdf4j.rio.RDFFormat;

/**
 * Example — <strong>RDF Messages that are datasets</strong>: reading a message's named graphs
 * with {@code GRAPH} inside a {@code STREAM} block, and emitting new RDF Messages with a continuous
 * {@code CONSTRUCT}. Both work since {@code 2.0.0-alpha.23}
 * (<a href="https://github.com/cqels/CQELS4J/issues/125">#125</a>,
 * <a href="https://github.com/cqels/CQELS4J/issues/45">#45</a>).
 *
 * <p>The <a href="https://w3c-cg.github.io/rsp/spec/messages">RDF Messages</a> draft (15 December
 * 2026) defines a message as an RDF <em>dataset</em>, and its
 * <a href="https://w3c-cg.github.io/rsp/spec/primer#nanopublications">primer</a> names
 * nanopublications as a use case: each nanopublication is one dataset of four named graphs, a head that names the other
 * three, the assertion, its provenance and its publication info. The log,
 * {@code src/main/resources/messages/battery-nanopubs.trig}, is a TriG message log: a message
 * describing the stream, then four nanopublications assessing the battery state of health of
 * three buses. Every provenance graph also holds a second figure for the same bus, with the same
 * predicate as the assertion: the battery management system's uncorrected reading, as the log's
 * comments say. That triple is a deliberate trap for a query that ignores graphs; a real
 * nanopublication's provenance describes how the assertion came about rather than restating a
 * domain fact.
 *
 * <p>What the demo shows, in order:
 * <ol>
 *   <li><em>Reading the log.</em> {@link RdfMessageLog} splits it into five messages and parses
 *       each on its own; every quad keeps its graph name. The prefix {@code this:} is redefined in
 *       each message, so each nanopublication's graphs have names of their own.</li>
 *   <li><em>Without {@code GRAPH}.</em> On this engine a pattern outside {@code GRAPH} matches a
 *       statement in any graph of the message, where SPARQL would match the default graph only
 *       ({@code CQELS-QL_SPEC.md} §4). {@code LowAnyGraph} asks for a state of health below 0.80 and gets
 *       three rows: two assertions, and bus 23's uncorrected 0.79 from a provenance graph, whose
 *       assertion says 0.84.</li>
 *   <li><em>With {@code GRAPH}.</em> {@code Assessment} follows the head: {@code GRAPH ?head}
 *       binds the assertion and provenance graph names, {@code GRAPH ?assertion} reads the value
 *       and {@code GRAPH ?provenance} who asserted it. One row per nanopublication, with the
 *       asserted value only.</li>
 *   <li><em>Results as messages.</em> {@code BatteryCheck} is a continuous {@code CONSTRUCT},
 *       registered with {@code CQELSEngine.registerConstructQuery}, over the same {@code GRAPH}
 *       pattern with {@code FILTER(?soh < 0.80)}. The engine hands the listener one
 *       {@link GraphStreamElement}, an RDF Message, per solution, stamped with the event time of
 *       the arrival that was evaluated, which under {@code [TRIPLES 1]} is the message the solution
 *       came from (under a wider window a solution from an earlier message is stamped with the
 *       later arrival's time): two, for bus 40 and bus 17, and none for bus 23. They are
 *       written as a new Turtle message log and read back.</li>
 * </ol>
 *
 * <p>Event time: each nanopublication's {@code dct:created}; the stream description takes the
 * first one. {@code [TRIPLES 1]} evaluates one message at a time, so a nanopublication's graphs
 * are never joined with another's.
 *
 * <p>What the engine does not do here, as measured on {@code 2.0.0-alpha.24}: a {@code CONSTRUCT}
 * template has no {@code GRAPH}, so every emitted message is a single default graph (a
 * {@code GRAPH} in the template is a syntax error); and {@code GRAPH} and {@code CONSTRUCT} each
 * run on one stream with no static graph pattern. See {@code CQELS-QL_SPEC.md} §4 and §9.
 *
 * <p>The template uses only IRIs and literals for a different reason. A blank node in a template
 * gets a new blank node per solution, as SPARQL's {@code CONSTRUCT} specifies, but its label
 * differs from run to run, and {@code DemoOutputTest} compares this demo's output exactly.
 *
 * <p>Run: {@code mvn -q compile exec:java -Dexec.mainClass=org.cqels.playground.messages.NanopublicationMessages}
 */
public class NanopublicationMessages {

    private static final String LOG = "/messages/battery-nanopubs.trig";
    private static final String BASE = "https://example.org/fleet/";
    private static final String CREATED = "http://purl.org/dc/terms/created";

    static final String PREFIXES = """
            PREFIX ex:   <https://example.org/fleet/>
            PREFIX np:   <http://www.nanopub.org/nschema#>
            PREFIX prov: <http://www.w3.org/ns/prov#>
            """;

    /** The nanopublication's head, assertion and provenance graphs, joined on their names. */
    static final String NANOPUB_PATTERN = """
                STREAM Nanopubs {
                  GRAPH ?head { ?np a np:Nanopublication ; np:hasAssertion ?assertion ; np:hasProvenance ?provenance }
                  GRAPH ?assertion { ?bus ex:batteryStateOfHealth ?soh }
                  GRAPH ?provenance { ?assertion prov:wasAttributedTo ?by }
                }
            """;

    public static void main(String[] args) throws Exception {
        // 1 — read the log: one statement list per message, graph names kept
        List<List<Statement>> messages = RdfMessageLog.parse(MessageLogReplay.readResource(LOG), RDFFormat.TRIG, BASE);
        System.out.println("read " + LOG + ": " + messages.size() + " messages, sizes "
                + messages.stream().map(List::size).toList());
        for (int i = 0; i < messages.size(); i++) {
            TreeSet<String> graphs = new TreeSet<>();
            for (Statement st : messages.get(i)) {
                graphs.add(st.getContext() == null ? "(default)" : brief(st.getContext()));
            }
            System.out.println("  message " + (i + 1) + " graphs " + graphs);
        }

        List<GraphStreamElement> checks = Collections.synchronizedList(new ArrayList<>());
        // what each query flagged, as "bus soh in message n" (see flag): results arrive within
        // push, so the message being pushed is the one the result came from
        AtomicInteger current = new AtomicInteger();
        List<String> lowAnyGraph = Collections.synchronizedList(new ArrayList<>());
        List<String> asserted = Collections.synchronizedList(new ArrayList<>());

        try (CQELSEngine engine = CQELSEngine.builder()
                .id("nanopublication-messages")
                .withMemoryStore()
                .build()) {

            DataStream nanopubs = engine.createStream("Nanopubs");

            // 2 — no GRAPH: the pattern matches the assertion and the provenance graph alike
            engine.registerCqelsQuery(PREFIXES + """
                    REGISTER QUERY LowAnyGraph AS
                    SELECT ?bus ?soh
                    FROM STREAM Nanopubs [TRIPLES 1]
                    WHERE {
                      STREAM Nanopubs { ?bus ex:batteryStateOfHealth ?soh }
                      FILTER(?soh < 0.80)
                    }
                    """, row -> {
                        lowAnyGraph.add(flag(row.get("bus"), row.get("soh"), current.get()));
                        System.out.println("  [low, any graph] " + brief(row));
                    });

            // 3 — GRAPH: follow the head to the assertion and its provenance
            engine.registerCqelsQuery(PREFIXES + """
                    REGISTER QUERY Assessment AS
                    SELECT ?np ?bus ?soh ?by
                    FROM STREAM Nanopubs [TRIPLES 1]
                    WHERE {
                    """ + NANOPUB_PATTERN + """
                    }
                    """, row -> System.out.println("  [assessment] " + brief(row)));

            // 4 — CONSTRUCT: one new RDF Message per low assertion
            engine.registerConstructQuery(PREFIXES + """
                    REGISTER QUERY BatteryCheck AS
                    CONSTRUCT {
                      ?bus ex:needsBatteryCheck ?np .
                      ?np ex:stateOfHealth ?soh ;
                          ex:assertedBy ?by .
                    }
                    FROM STREAM Nanopubs [TRIPLES 1]
                    WHERE {
                    """ + NANOPUB_PATTERN + """
                      FILTER(?soh < 0.80)
                    }
                    """, element -> {
                        checks.add(element);
                        // each message holds one solution: read its bus and its asserted value
                        Object bus = null;
                        Object soh = null;
                        for (Statement st : element.getStatements()) {
                            switch (st.getPredicate().getLocalName()) {
                                case "needsBatteryCheck" -> bus = st.getSubject();
                                case "stateOfHealth" -> soh = st.getObject();
                                default -> { }
                            }
                        }
                        asserted.add(flag(bus, soh, current.get()));
                        System.out.println("  [battery check] a message of " + element.getStatements().size()
                                + " statements at " + Instant.ofEpochMilli(element.getTimestamp()));
                    });

            engine.start();

            long eventTime = messages.stream().map(NanopublicationMessages::created)
                    .flatMap(Optional::stream).findFirst().orElse(0L);
            int n = 0;
            for (List<Statement> message : messages) {
                current.set(++n);
                eventTime = created(message).orElse(eventTime);
                System.out.println("\npush message " + n + " (" + message.size() + " statements) at "
                        + Instant.ofEpochMilli(eventTime));
                nanopubs.push(message, eventTime);
            }
        }

        // a multiset difference: each asserted flag cancels one equal flag, so a provenance figure
        // equal to its assertion still shows
        List<String> onlyWithoutGraph = new ArrayList<>(lowAnyGraph);
        for (String a : asserted) {
            onlyWithoutGraph.remove(a);
        }
        System.out.println("\nbelow 0.80 in any graph: " + lowAnyGraph);
        System.out.println("asserted below 0.80:     " + asserted);
        System.out.println("flagged only without GRAPH: " + onlyWithoutGraph);

        // 5 — the constructed messages as an RDF Message Log
        List<List<Statement>> out = new ArrayList<>();
        synchronized (checks) {
            for (GraphStreamElement element : checks) {
                out.add(element.getStatements());
            }
        }
        // ex: for the fleet, and one prefix per nanopublication the checks name (soh-2: and so on)
        Map<String, String> ns = new LinkedHashMap<>();
        ns.put("ex", BASE);
        for (List<Statement> message : out) {
            for (Statement st : message) {
                String s = st.getSubject().stringValue();
                if (s.startsWith(BASE + "np/") && s.contains("#")) {
                    String nanopub = s.substring(0, s.indexOf('#') + 1);
                    ns.putIfAbsent(nanopub.substring((BASE + "np/").length(), nanopub.length() - 1), nanopub);
                }
            }
        }
        String written = RdfMessageLog.writeTurtle(out, ns);
        System.out.println("\n--- the battery checks as an RDF Message Log (Turtle) ---");
        System.out.print(written);
        System.out.println("--- end ---");
        List<List<Statement>> back = RdfMessageLog.parse(written, RDFFormat.TURTLE, BASE);
        System.out.println("read back: " + back.size() + " messages, sizes " + back.stream().map(List::size).toList()
                + (back.equals(out) ? ", the same statements" : ", DIFFERENT statements"));
        System.out.println("\nDone.");
    }

    /** The message's dct:created, in epoch millis. */
    static Optional<Long> created(List<Statement> message) {
        return message.stream()
                .filter(st -> st.getPredicate().stringValue().equals(CREATED))
                .map(st -> ((Literal) st.getObject()).calendarValue().toGregorianCalendar().getTimeInMillis())
                .findFirst();
    }

    /** One flag: the bus, the value as a number (see {@link #number}), and the message it came from. */
    static String flag(Object bus, Object soh, int message) {
        return brief(bus) + " " + number(soh) + " in message " + message;
    }

    /**
     * A state of health as text both queries agree on. A SELECT row holds a numeric value as a Java
     * number (a {@code Double} for a decimal, float or double; a {@code Long} or {@code BigInteger}
     * for an integer), while a constructed message holds the literal itself, so both go through a
     * double: 0.80 and 0.8 come out alike, a decimal or integer too long for a double is rounded the
     * same way on both sides (so the flag shows the rounded figure, not the one in the log), and
     * {@code "-INF"^^xsd:double} becomes {@code -Infinity}.
     */
    static String number(Object value) {
        double d;
        if (value instanceof Number n) {
            d = n.doubleValue();
        } else if (value instanceof Literal l) {
            d = l.doubleValue();
        } else {
            return brief(value);
        }
        return Double.isFinite(d)
                ? java.math.BigDecimal.valueOf(d).stripTrailingZeros().toPlainString()
                : Double.toString(d);
    }

    static String brief(Object value) {
        String s = value instanceof Literal l ? l.getLabel() : String.valueOf(value);
        return s.replace(BASE + "np/", "").replace(BASE, "");
    }

    static String brief(Map<String, Object> row) {
        Map<String, String> sorted = new java.util.TreeMap<>();
        row.forEach((k, v) -> sorted.put(k, brief(v)));
        return sorted.toString();
    }
}
