# RDF Messages in CQELS

The W3C RSP Community Group's [RDF Messages](https://w3c-cg.github.io/rsp/spec/messages) draft
defines how RDF is cut into discrete messages for streaming, and how a stream of messages is
written to a file and read back. A continuous query engine is exactly the consumer that draft has
in mind, and CQELS already treats a stream element as one atomic unit. This document records how
the two fit, what the engine provides, what this repository adds, and what is still missing.

Everything below was measured against `2.0.0-alpha.23` and the draft dated **22 October 2026**
(a Living Document; its profiles section is still a TODO, and its JSON-LD and YAML-LD parts are
marked preliminary).

The worked examples are
[`MessageLogReplay`](playground/src/main/java/org/cqels/playground/messages/MessageLogReplay.java)
(a message log replayed from a file),
[`MessageStreamOverSse`](playground/src/main/java/org/cqels/playground/messages/MessageStreamOverSse.java)
(the same messages over Server-Sent Events) and
[`NanopublicationMessages`](playground/src/main/java/org/cqels/playground/messages/NanopublicationMessages.java)
(messages that are datasets, read with `GRAPH`, and new messages emitted with `CONSTRUCT`).

## 1. What the draft defines

- **RDF Message:** an RDF dataset "intended to be interpreted atomically as a single communicative
  act". It may be empty.
- **RDF Message Stream:** an ordered, possibly unbounded sequence of messages. The transport
  (WebSockets, Server-Sent Events, MQTT, Kafka, a programming-language stream) is out of scope.
- **Scope:** by default each message is its own "world": what one message asserts is not asserted
  by the others. A *stream profile* may say otherwise (§3, unwritten). Blank nodes are scoped to
  their message.
- **RDF Message Log:** a stream written to a file. In N-Triples, N-Quads, Turtle and TriG a
  version label with a `-messages` suffix (`VERSION "1.2-messages"`, also `1.1-messages` and
  `1.2-basic-messages`) announces it, and `MESSAGE` (Turtle/TriG also `@message .`) separates
  messages. A delimiter before any statement makes the first message empty; a trailing delimiter
  adds none. `PREFIX` and `BASE` carry over and may be redefined. The draft also defines
  NDJSON-LD (§2.2), YAML-LD (§2.3, marked as still under discussion) and an RDF/XML wrapper
  (§2.4).
- **Version labels (§1.7):** `1.2-messages` is RDF 1.2 *with triple terms*; `1.2-basic-messages`
  and `1.1-messages` have none.
- **Carrying a stream (§4.1, illustrative):** Server-Sent Events with an `RDF-Message-Content-Type`
  header and one event per message; WebSocket subprotocols; the MQTT 5 content type.

## 2. How it maps onto CQELS

| Draft | CQELS (measured on `2.0.0-alpha.23`) |
|---|---|
| RDF Message | One stream element: one `DataStream.push(Collection<Statement>, long)`. `[TRIPLES n]` counts elements, not statements (CQELS-QL_SPEC.md §3) |
| Empty message | `push(List.of(), t)` is accepted and takes a window slot: under `[TRIPLES 2]`, pushing a two-statement element, an empty one, then a one-statement element gives counts 2, 2, 1, because the empty element pushed the first one out |
| RDF Message Stream | A `DataStream`. Elements are delivered in arrival order (pushed at event times 3000, 1000, 2000, they arrive in that order); time windows use each element's event time |
| Each message its own world | `[NOW]` and `[TRIPLES 1]` see one message at a time |
| A profile that combines messages | A wider window (`[RANGE]`, `[TRIPLES n]`) joins and aggregates across messages. The draft allows combining when a profile says so (§1.3) but has not yet defined profiles (§3), so treating the window as that choice is this demo's reading, not the draft's |
| Blank nodes scoped to a message | Holds when each message is parsed on its own, which both readers below do |
| A message is a dataset | The engine keeps a quad's graph name, and since `2.0.0-alpha.23` a query reads it with `GRAPH ?g { … }` inside the `STREAM` block ([#125](https://github.com/cqels/CQELS4J/issues/125)): one element holding a quad in graph `g` and a triple in the default graph gives one row, `g` with the quad's object. `NanopublicationMessages` (§5) joins a message's graphs on their names |
| Producing messages (§4.4, `CONSTRUCT` results) | Since `2.0.0-alpha.23`, a continuous `CONSTRUCT` over one stream, registered with `CQELSEngine.registerConstructQuery`, emits one RDF Message per solution whose filled template is not empty ([#45](https://github.com/cqels/CQELS4J/issues/45)); a static graph pattern, a second stream or `SEQ` is refused. The template has no `GRAPH`, so every emitted message is one default graph. `NanopublicationMessages` (§5) emits its messages this way; `MessageLogReplay` builds them from `SELECT` rows |

## 3. What the engine provides

`org.cqels.stream.codec.RdfMessageCodec` (cqels-core) reads and writes N-Quads message logs, which
covers N-Triples too. The existing
[`RdfMessageIngestion`](playground/src/main/java/org/cqels/playground/messages/RdfMessageIngestion.java) demo
uses it. Measured against the draft's own §2.1.2 examples and some edge cases:

| Case | Codec |
|---|---|
| two messages; empty first message; trailing delimiter adds nothing; three trailing delimiters | correct |
| `1.1-messages`, `1.2-basic-messages`, `1.2-messages` labels | accepted |
| blank nodes: the same `_:x` in two messages | two different blank nodes |
| a quad's graph name | kept |
| CRLF line endings; a comment after a triple or after `VERSION`; a comment on its own line between two messages | correct |
| **`MESSAGE # comment`** (the draft's own example uses it), and `MESSAGE#comment` | **rejected**: `RDFParseException: Expected '<' or '_', found: M` ([#126](https://github.com/cqels/CQELS4J/issues/126)) |
| **a comment-only line after the last delimiter**, or as the only line after `VERSION` | **opens an empty message**: triple · `MESSAGE` · `# tail` reads as `[1, 0]`, not `[1]`; `VERSION` · `# c` as `[0]`, not `[]` (#126) |
| **writing a log whose last message is empty** | **lost on re-reading**: `[1, 0]` comes back as `[1]`, `[0]` as `[]` (#126) |
| `MESSAGE` with no version label, or a label without `-messages` | split into messages rather than rejected (lenient; noted in #126) |
| an RDF 1.2 triple term `<<( <a> <b> <c> )>>` as an object | read, and written back as `<<( … )>>`, since `2.0.0-alpha.23` ([#133](https://github.com/cqels/CQELS4J/issues/133)); a triple term as a subject, which RDF 1.2 does not allow, and the RDF-star form `<< … >>` are rejected |

What it does not cover: Turtle, TriG, and the JSON-LD, YAML-LD and RDF/XML forms. RDF4J 4.3.8, the
version the engine ships, rejects both `VERSION` and `MESSAGE` in Turtle and N-Triples, so a Turtle
log cannot simply be handed to RDF4J.

RDF4J 4.3.8 also predates RDF 1.2, and some RDF 1.2 syntax it reads *as different data*, without
an error (#133): in Turtle, `<< s p o >>` becomes an RDF-star quoted triple rather than a reifier,
`{| |}` an RDF-star annotation, and `"x"@ar--rtl` the language tag `ar--rtl`; in RDF/XML,
`rdf:parseType="Triple"` becomes an XML literal and `rdf:annotation` an extra triple. Its JSON-LD
parser (jsonld-java 0.13.4) implements JSON-LD 1.0, so it drops `@direction` and ignores a term's
scoped `@context`. The readers below refuse all of these rather than pass the misreading on.
Where JSON-LD 1.0 and 1.1 read the same input differently, the readers cannot tell, and the 1.0
reading applies (§4.3).

## 4. What this repository adds

The readers and writers are in `org.cqels.playground.messages.io`, the demos that use them in
`org.cqels.playground.messages`. Every reader returns one `List<Statement>` per message, which
is one `push`; every writer's output reads back to the same messages (the RDF/XML writer checks
each message, since RDF/XML cannot hold every graph).

| Format | Reader and writer | Built on |
|---|---|---|
| N-Triples, N-Quads (§2.1) | [`RdfMessageLog`](playground/src/main/java/org/cqels/playground/messages/io/RdfMessageLog.java) `parse`, `writeNQuads` | the engine codec, with workarounds for #126 |
| Turtle, TriG (§2.1) | `RdfMessageLog` `parse`, `writeTurtle`, `writeTriG` | a tokeniser here, RDF4J per message |
| NDJSON-LD (§2.2) | [`JsonLdMessageLog`](playground/src/main/java/org/cqels/playground/messages/io/JsonLdMessageLog.java) `parseNdjson`, `writeNdjson` | Jackson per line, `rdf4j-rio-jsonld` 4.3.8 per message |
| YAML-LD (§2.3) | `JsonLdMessageLog` `parseYaml`, `writeYaml` | snakeyaml-engine (YAML 1.2), `rdf4j-rio-jsonld` per document |
| RDF/XML (§2.4) | [`RdfXmlMessageLog`](playground/src/main/java/org/cqels/playground/messages/io/RdfXmlMessageLog.java) `parse`, `write` | StAX, `rdf4j-rio-rdfxml` 4.3.8 per message |
| Server-Sent Events (§4.1.1) | [`SseMessageChannel`](playground/src/main/java/org/cqels/playground/messages/io/SseMessageChannel.java) `Producer`, `consume` | the JDK's HTTP server and client |

### 4.1 N-Triples and N-Quads

These go to the engine codec, with three workarounds for #126. Before parsing, a comment after
`MESSAGE` (with or without a space) is removed, and so is every comment-only line. When the last
message is empty, the writer adds one more delimiter so that the message survives re-reading. The
probe (§7) says when each workaround can go.

### 4.2 Turtle and TriG

These are tokenised here, and each message is parsed by RDF4J's ordinary parser.

- **Tokens.** Strings (including long strings spanning lines), IRIs, numbers, language tags and
  names are read by Turtle's own token rules.
  - `MESSAGE` inside any of them is not a delimiter: `ex:MESSAGE`, `ex:x..MESSAGE`,
    `MESSAGE.foo:s`, and escaped names such as `ex:x\.MESSAGE`.
  - A dot right after a token still ends the statement. `1.MESSAGE`, `1.e2.MESSAGE`,
    `true.MESSAGE`, `"x"@en.@message .` and `ex:.MESSAGE` all cut there, and a `PREFIX` glued to
    such a dot is carried forward.
  - Name characters include non-ASCII ones, and only ASCII digits start a number, so a prefix
    such as `١:` is a prefix.
- **Where a delimiter counts.** Only where a statement may start: not inside `[ ]`, `( )` or a
  graph block. A `MESSAGE` inside an open graph block is a parse error, as the companion test
  1.5.3 requires.
- **Comments** may stand wherever whitespace may, including inside directives.
- **`VERSION` / `@version`** is removed before parsing. Its label:
  - must be a short quoted string with valid escapes (Turtle's VersionSpecifier);
  - is decoded, so a hyphen written as `\u002D` is a hyphen;
  - applies from where it stands.
- **`PREFIX` / `BASE`** (and their `@` forms) are carried into later messages. A redefinition
  applies from that point on.
- **Blank nodes** are scoped to their message, because each message is parsed separately.
- **Errors.** An unterminated string, IRI or label is an error.
- **Stricter than the codec.** A delimiter is accepted only while the most recently announced
  label ends in `-messages`.
- **RDF 1.2 syntax** that RDF4J 4.3.8 would misread or cannot read is refused with an error that
  names #133: `<<( )>>`, `<< >>`, `{| |}`, and a base direction such as `@ar--rtl`.

The writers terminate every message with `MESSAGE`, so an empty last message round-trips. Each
message carries its own `@prefix` lines, which §2.1.3 allows. Numbers are written as typed
literals, because RDF4J's short form would turn `"01"^^xsd:integer` into `1`. The Turtle writer
refuses a statement with a graph name; the TriG writer keeps it.

Every writer refuses two things rather than change them: a triple term (#133; `writeNQuads`
excepted, which writes one in the object position through the codec), and an IRI
containing a character that no syntax can write unescaped (a space, a
backslash, or one of `` < > " { } | ^ ` ``).

### 4.3 NDJSON-LD and YAML-LD

**NDJSON-LD** follows §2.2's algorithm as written:
- Every line is one JSON object. Blank lines, duplicate keys and trailing tokens are errors. CRLF
  line ends and a byte-order mark before the first line are accepted.
- `{}` is an empty message.
- A line whose only key is `@context` is a context message: it emits nothing and becomes the
  active context C.
- Any other line L is converted as `{"@context": C, "@graph": L}` while C is set, and as itself
  otherwise. Its own `@context` applies to it alone.

RDF4J 4.3.8 ships its own NDJSON-LD parser (`application/x-ld+ndjson`). It reads all lines as one
document, so it shares blank nodes across lines and knows no context messages. A test pins that
behaviour, because it is the reason the parser is not used here.

**YAML-LD** follows §2.3's proposal: each YAML document is one message, read as a JSON-LD
document. The draft leaves some questions open; the choices made here are:
- **YAML 1.2 with the Core schema.** `yes` stays a string and `0o17` is 15. Jackson's YAML
  reader would make `yes` the boolean true, which is why it is not used. A `%YAML 1.1` directive
  is refused.
- **Aliases are expanded,** up to snakeyaml-engine's guard against alias bombs (50 aliases to
  collections per document). Refused, because they have no JSON form or would lose a value:
  - a recursive alias;
  - a tag the Core schema lacks (`!!binary`, `!!set`, a custom tag);
  - `!!bool` or `!!null` on a value not spelled that way (the library would make `!!bool yes`
    null, which JSON-LD then drops);
  - a key that is not a string;
  - `.inf` or `.nan`;
  - an untagged plain `<<` key, which the library merges as YAML 1.1 did, already while reading;
    in YAML 1.2 it is an ordinary key (`"<<"` or `!!str <<` is accepted). A plain `<<` *value*,
    a valid YAML 1.2 string, is refused by the library itself (it has no constructor for the
    merge tag); quote it.
- **An empty document is refused** rather than guessed at. An empty message is written `{}`.
- **Library limit:** a bare document after a `...` end marker (valid YAML 1.2) is refused by
  snakeyaml-engine; start the next document with `---`.
- **No context messages,** because §2.3 defines none.

**Both formats:**
- Blank nodes are scoped per message.
- Remote contexts are never fetched. A context URL is served from a map the caller passes, and
  any other URL is an error.
- **JSON-LD 1.0, not 1.1.** The processor implements JSON-LD 1.0 (#133).
  - **Refused:** what it would drop or reject: JSON-LD 1.1 keywords, a term's scoped `@context`,
    and a property-valued `@index`. The check reads keys without the context. It therefore also
    refuses such a keyword when it is the key of an index map, where JSON-LD 1.0 would read it as
    data.
  - **Read with the 1.0 meaning, without an error.** Examples of input that 1.0 and 1.1 read
    differently, measured against Titanium, a JSON-LD 1.1 processor (the list is not complete):
    - any term works as a prefix of a compact IRI. In 1.1, a term does so only if it is
      defined as a plain string ending in a gen-delim such as `/` or `#`, or has
      `"@prefix": true`. So `"ex": "http://example.org/ns"`, or an expanded definition
      `"ex": {"@id": "http://example.org/ns#"}`, makes `ex:foo` `http://example.org/nsfoo`
      or `http://example.org/ns#foo` here, and leaves it `ex:foo` in 1.1;
    - redefining a term that is itself a compact IRI, to an IRI other than its own expansion, is
      accepted (1.1: an error);
    - an `@id` of `"@foo"` (keyword-like) becomes an IRI (1.1: dropped);
    - a JSON number written with a fraction or an exponent but with a whole value below
      10²¹ (`1.0`, `1e2`, `1.5e2`) becomes `xsd:double` (1.1: `xsd:integer`);
    - an integer of 10²¹ or more (`123456789012345678901234567890`) becomes `xsd:integer`
      (1.1: `xsd:double`);
    - a number that is not whole but rounds to a whole double (`1.000000000000000000001`,
      `1e-400`) becomes `xsd:double` (1.1: `xsd:integer`);
    - a double's lexical form: `0.30000000000000004` becomes `"3.0000000000000004E-1"` (1.1:
      `"3.0E-1"`, 16 digits, a different value);
    - a typed number keeps its JSON spelling: `{"@value": 1.0, "@type": "xsd:decimal"}` gives
      `"1.0"` (1.1: `"1"`).
  - **Numbers.** Otherwise every number is typed exactly as RDF4J types it read directly. A
    floating-point number beyond `xsd:double` (`1e400`) is refused rather than read as the string
    "Infinity"; an integer is kept exactly, up to Jackson's 1000 digits (see below).
- **Invalid IRIs.** An `@id` with characters IRIs do not allow (`s t`) is percent-encoded, as RDF4J
  does. The writers refuse such IRIs instead.
- **Line size.** Jackson's limits apply to a line: 20 million characters in a string, nesting depth
  1000, 1000 digits in a number. Direct RDF4J has the same limits.
- **A question for the draft.** While a context C is set, a data line with its own `@graph`
  becomes a named graph with a blank-node name, because §2.2 wraps it in another `@graph`.
  JSON-LD 1.1 reads the wrapped document the same way. The code follows the draft as written.
- The writers emit expanded JSON-LD, one `{"@graph": [...]}` object per message, with named
  graphs kept.

### 4.4 RDF/XML

The `<rdfm:MessageLog>` is read with StAX, one `<rdf:RDF>` element at a time. Each element is
copied out as a standalone document and parsed by RDF4J. The copy writes a carriage return, and a
tab or newline in an attribute, as character references, so XML's line-end and attribute
normalisation leave them as they were.

- **Scope.** `rdf:nodeID` is scoped to its message (§2.4.1).
- **Inheritance (§2.4.2).** Namespace declarations, `xml:base` and `xml:lang` are inherited from
  the log element unless the message overrides them. A relative `xml:base` is resolved against
  the base in force.
- **Refused, as §2.4 requires:** a root other than `rdfm:MessageLog`, a child other than
  `rdf:RDF`, and text between messages. Comments and processing instructions between messages
  are ignored. Anything after `</rdfm:MessageLog>` other than comments, processing instructions
  and whitespace is refused.
- **Also refused:**
  - an `rdf:version` without `-messages`;
  - a DOCTYPE (DTDs and external entities are not processed);
  - `rdf:parseType="Triple"`, `rdf:annotation` and `rdf:annotationNodeID` (#133), except inside
    the content of an XML literal, where they are just XML.
- **XML 1.0 only.** Each message is copied out as an XML 1.0 document, so a character that only
  XML 1.1 allows (`&#1;`) is refused.
- **The writer** wraps RDF4J's `<rdf:RDF>` output for each message in an `<rdfm:MessageLog>`
  carrying `rdf:version="1.2-messages"`. It refuses graph names, since RDF/XML has none.
- **Read-back check.** RDF/XML cannot hold every graph, and RDF4J writes some of these anyway:
  - characters XML 1.0 forbids;
  - an ill-formed `rdf:XMLLiteral`;
  - `rdf:li`, which reads back as `rdf:_1`;
  - `rdf:nodeID` as a predicate;
  - a predicate with no XML name.

  So the writer reads each message back and refuses it unless it is the same. The comparison runs
  in linear time: the statements with blank nodes masked, the number of blank nodes, and each
  blank node's masked neighbourhood. A full graph-isomorphism check would take factorial time on
  alike blank nodes (eight took 20 s). The comparison is not an isomorphism test: it would miss a
  rewiring that leaves each blank node's one-step neighbourhood the same. The RDF4J 4.3.8 writer's
  only change to blank-node structure is merging two blank nodes whose IDs it mangles to the same
  name, which lowers the blank-node count, and the comparison refuses that. A review fuzzed
  100,000 messages against an exact isomorphism check and found no wrong acceptance.
- **`rdf:version`** is refused as a predicate (writer), and by the reader, outside the content of
  an XML literal, as an element and as an attribute anywhere but `<rdf:RDF>`. RDF 1.2 XML makes it a syntax term; RDF4J 4.3.8 would read
  `<rdf:Description rdf:version="1.2">` as an extra `rdf:version` triple, and write and read the
  predicate as an ordinary property.

### 4.5 Server-Sent Events

`SseMessageChannel` carries a message stream as §4.1.1 illustrates.
- **Producer:** a `text/event-stream` response, the header
  `RDF-Message-Content-Type: application/ld+json` (or `application/n-quads`), and one
  `event: rdf-message` per message. With JSON-LD, the payload is one line, and an empty message is
  `{}`.
- **Consumer:** follows the WHATWG event-stream rules: UTF-8 whatever charset the response names;
  CR, LF or CRLF line ends; `:` comments;
  one leading space dropped; several `data:` lines joined; dispatch at a blank line, and none for
  empty data. It skips other event types and decodes each payload as one standalone message.
- **Media types** are compared case-insensitively.
- **Scope:** a demonstration transport. One fixed list of messages per client (clients are served
  in parallel), loopback only, no `Last-Event-ID` resumption.

### 4.6 Tests

[`RdfMessagesTestSuiteTest`](playground/src/test/java/org/cqels/playground/messages/io/RdfMessagesTestSuiteTest.java)
runs **every test of the draft's companion
[RDF Messages Tests](https://w3c-cg.github.io/rsp/spec/messages-tests)** (22 October 2026). It
runs each in every format the test applies to: 75 test runs, all passing. The inputs and
expectations are copied byte for byte from the page into
[`src/test/resources/rdf-messages-tests/`](playground/src/test/resources/rdf-messages-tests/README.md).
Two adaptations, both stated in the test:
- The NDJSON-LD tests name `https://schema.org/` and `https://example.org/other-vocab/` as
  contexts. Since nothing is fetched, each is served as a stand-in context with that `@vocab`.
- §1.4's round trips also run for NDJSON-LD, YAML-LD and RDF/XML. RDF/XML, Turtle and N-Triples
  have no named graphs, so the round trip with named graphs is refused in those formats rather
  than run.

Beside the suite, there are four more test classes:

| Test class | Tests | What it covers |
|---|---|---|
| [`RdfMessageLogTest`](playground/src/test/java/org/cqels/playground/messages/io/RdfMessageLogTest.java) | 31 | Turtle/TriG token boundaries checked against RDF4J's own parse, prefix carry, version labels, the RDF 1.2 refusals, N-Quads triple terms, writer round trips |
| [`JsonLdMessageLogTest`](playground/src/test/java/org/cqels/playground/messages/io/JsonLdMessageLogTest.java) | 20 | NDJSON line rules, context messages, offline contexts, JSON-LD 1.1 refusals (including a property-valued `@index`), numbers typed as direct RDF4J types them and those beyond `xsd:double`, YAML 1.2 scalars, tags, merge keys, versions and document rules, writer round trips (number spellings, unwritable IRIs) |
| [`RdfXmlMessageLogTest`](playground/src/test/java/org/cqels/playground/messages/io/RdfXmlMessageLogTest.java) | 13 | inheritance and overrides, `xmlns=""`, character references, XML literals, content after the log, `rdf:version`, refusals, round trips, and the writer's read-back check (including its speed on 200 alike blank nodes and a ring of 200) |
| [`SseMessageChannelTest`](playground/src/test/java/org/cqels/playground/messages/io/SseMessageChannelTest.java) | 4 | the event-stream rules, UTF-8 and CR line ends, case-insensitive media types, two clients in parallel, and a loopback run with both payload types |

## 5. The worked examples

[`MessageLogReplay`](playground/src/main/java/org/cqels/playground/messages/MessageLogReplay.java)
replays [`cabin-temperatures.ttl`](playground/src/main/resources/messages/cabin-temperatures.ttl), a
Turtle message log: a message describing the stream, four `sosa:Observation` messages whose result
is the blank node `_:r` (the same label in each), an empty heartbeat, a `MESSAGE # comment`, and a
`PREFIX ex:` redefined for the second bus. Event time is each message's `sosa:resultTime`.

| Step | Measured |
|---|---|
| Read the log | 6 messages, sizes `[2, 6, 6, 0, 6, 6]` (the trailing delimiter adds none) |
| `Reading` over `[TRIPLES 1]`: one message at a time | 4 rows, each observation with its own value |
| `CabinAverage` over `[RANGE 30s]`: messages combined | `bus-17-front` averages 22.0 over 2 readings; the heartbeat adds no reading but re-reports the groups, as a windowed `GROUP BY` does on every arrival |
| The same log as one plain Turtle document | the four `_:r` become **1** blank node, and `Reading` returns **16** rows: every observation joined to every value |
| Each `Reading` row written as one message of a new Turtle log | 4 messages of 5 statements, read back as `[5, 5, 5, 5]` |

The fourth row is the draft's case for per-message blank-node scoping, measured.

[`MessageStreamOverSse`](playground/src/main/java/org/cqels/playground/messages/MessageStreamOverSse.java)
serves the same six messages from a producer over Server-Sent Events, with JSON-LD payloads. A
consumer in the same process reads them as they arrive and pushes each into the engine. The result
is 6 events, the empty heartbeat among them, and 4 `Reading` rows, the same as the replay.

[`NanopublicationMessages`](playground/src/main/java/org/cqels/playground/messages/NanopublicationMessages.java)
replays [`battery-nanopubs.trig`](playground/src/main/resources/messages/battery-nanopubs.trig), a
TriG message log: a message describing the stream, then four nanopublications (the draft's §4.6
use case) assessing the battery state of health of three buses. Each nanopublication is one
message of four named graphs: a head naming the other three, the assertion, its provenance and its
publication info. The prefix `this:` is redefined in each message, so each has graph names of its
own. Every provenance graph also holds the uncorrected figure the battery management system
reported, with the same predicate and the same bus as the assertion: a deliberate trap for a query
that ignores graphs, not how a nanopublication's provenance records such a figure. Event time is each
nanopublication's `dct:created`; every query runs over `[TRIPLES 1]`.

| Step | Measured |
|---|---|
| Read the log | 5 messages, sizes `[1, 8, 8, 8, 8]`; the first has only the default graph, each other four named graphs |
| `LowAnyGraph`: `?bus ex:batteryStateOfHealth ?soh` with no `GRAPH`, `FILTER(?soh < 0.80)` | 3 rows, bus 40 (0.78), bus 23 (0.79) and bus 17 (0.76): on this engine a pattern outside `GRAPH` matches every graph of the element, where SPARQL would match the default graph only (CQELS-QL_SPEC.md §4). Bus 23's 0.79 is from a provenance graph; its assertion says 0.84 |
| `Assessment`: `GRAPH ?head` binds the assertion and provenance graph names, `GRAPH ?assertion` the value, `GRAPH ?provenance` who asserted it | 4 rows, one per nanopublication, with the asserted value only |
| `BatteryCheck`: a continuous `CONSTRUCT` over the same pattern with `FILTER(?soh < 0.80)` | 2 messages of 3 statements, for bus 40 and bus 17, each with the event time of the arrival evaluated, which under `[TRIPLES 1]` is the nanopublication it came from; none for bus 23 |
| The constructed messages written as a new Turtle log | read back as `[3, 3]`, the same statements |

The second and fourth rows are the case for reading a message as a dataset: without `GRAPH`, a
figure the provenance records is taken for one the nanopublication asserts.

## 6. Not done yet

- **RDF 1.2 reifiers, annotations and base direction, and triple terms outside N-Triples and
  N-Quads.** Those two formats carry a triple-term object since `2.0.0-alpha.23`, through the
  engine's codec; the codec rejects a base direction (`"x"@ar--rtl`: "literals here have none").
  The other formats go through RDF4J 4.3.8, which predates RDF 1.2, so these are refused, not read
  ([#133](https://github.com/cqels/CQELS4J/issues/133)). For the same reason the JSON-LD
  readers are JSON-LD 1.0 processors: what 1.0 would drop is refused, and where 1.0 and 1.1 differ
  in meaning, the 1.0 meaning applies (§4.3).
- **Other transports.** The draft's WebSocket and MQTT examples (§4.1) are not built.
- **Binary formats.** Jelly (§2.5) is not built.
- **Profiles.** Once the draft's §3 is written, check this demo's reading in §2 (a window wider
  than one message is how messages are combined) against it.
- **YAML-LD context messages.** §2.3 defines none, and the format itself is still under discussion.

## 7. Keeping this true

[`CapabilityProbe`](playground/src/main/java/org/cqels/playground/probe/CapabilityProbe.java)
(`scripts/ci/capability-probe.sh`, run on every PR) checks the engine gaps above in both
directions, so this document and the workarounds cannot outlive a fix unnoticed. These four
gaps are open on `2.0.0-alpha.23`:

- #126, `MESSAGE # comment` rejected by the codec. A control checks that the same log without the
  comment reads as two messages.
- #126, a comment-only line after the last delimiter opening an empty message.
- #126, a trailing empty message lost by `writeNQuads`.
- #133, the engine's Turtle parser reading `<< s p o >>` as an RDF-star quoted triple, not an RDF
  1.2 reifier.

Two more were open before `2.0.0-alpha.23` and are fixed since; the probe now checks
them as capabilities: `GRAPH ?g` inside `STREAM` reads a pushed quad's graph name (#125), and the
codec writes a triple-term object as `<<( … )>>` and reads it back (#133).

As capabilities the demos rely on, the probe also checks that the codec keeps empty messages,
scopes blank nodes per message and keeps a quad's graph name, and that a continuous `CONSTRUCT`
over `GRAPH` blocks joined on a graph name emits one message per solution under `[TRIPLES 1]`,
stamped with the event time of the element the solution came from. (Under a wider window the
stamp is the event time of the arrival evaluated, so a solution from an earlier element carries a
later time; measured, not checked by the probe.) The test classes in §4.6 run in the
same CI job.
