# CQELS 2.0 — Standalone CQELS Engine in Java

**CQELS** (Continuous Query Evaluation over Linked Streams) is a native engine for
continuous querying and reasoning over high-throughput RDF / graph streams. This is
the next generation of the [CQELS engine prototyped in 2013](https://github.com/cqels/CQELS-1.x),
rebuilt for edge-to-cloud deployments — code name **COSMO**.

> **Latest release:** [`2.0.0-alpha.24`](https://github.com/cqels/CQELS4J/releases/tag/v2.0.0-alpha.24) · **License:** MIT · **Requires:** JDK 17+
>
> **New here? → [GETTING_STARTED.md](GETTING_STARTED.md)** &nbsp;·&nbsp; **Runnable demos → [playground/](playground/)**

---

## What it does

- **CQELS-QL** — SPARQL-style continuous queries over streams, with time- and
  count-based windows (`[NOW]`, `[RANGE]`, `[SLIDE … STEP …]`, `[TRIPLES]`) and
  directional (LARS-style) windows.
- **Cypher** — continuous property-graph pattern matching over the same streams.
- **Complex Event Processing** — declarative sequences via `FILTER(SEQ(…))` with
  quantifiers and negation, plus a programmatic pattern API.
- **Reasoning & validation** — RDFS/OWL inference (RETE), SHACL validation, and
  Answer-Set Programming over windowed streams.
- **Geospatial** — GeoSPARQL functions (JTS): spatial relations, plus `distance` and `buffer` in
  metres. On some query routes, a stream-to-static `geof:distance(…) <= r` filter with a
  constant `r` probes a spatial index; other shapes scan the static side
  ([spec §9](CQELS-QL_SPEC.md#geosparql-cqels-geo) lists which).
- **Extensible functions** — call user-defined functions by IRI in queries (SPARQL 1.1 §17.6);
  `cqels-functions-ext` ships reference functions (`cqfn:haversine`, `cqfn:levenshtein`) that
  self-register via `ServiceLoader` — on the classpath, no Java glue.
- **Aggregation & joins** — incremental (F-IVM) and parallel windowed aggregation,
  multi-way stream joins, and stream + static-graph composition.
- **Durable & embeddable** — pluggable storage backends (LMDB and IoTDB TsFile published; RocksDB not yet) with
  event-journal recovery; runs on ARM hardware (Raspberry Pi, Jetson) as well as servers.
- **Standards-based & interoperable** — plain RDF with [SPARQL 1.1](https://www.w3.org/TR/sparql11-query/)
  semantics; works out of the box with standard vocabularies such as W3C
  [SOSA/SSN](https://www.w3.org/TR/vocab-ssn/) (sensor observations) and
  [COVESA VSS](https://covesa.global/) (connected-vehicle signals).
- **Reachable over HTTP**: a [SPARQL 1.1 Protocol endpoint](#query-the-engine-over-http) over
  the engine's background graph for one-shot queries, and the MCP server's Streamable-HTTP
  transport for continuous ones.

See **[Query language and standards](#query-language-and-standards)** for the full list of
specifications CQELS builds on and aligns with.

---

## Quick start

Three lines, no credentials at any point — Git, JDK 17+ and Maven 3.8+ are all you need:

```bash
git clone https://github.com/cqels/CQELS4J.git
cd CQELS4J/playground
mvn -q compile exec:java -Dexec.mainClass=org.cqels.playground.basics.HelloCqels
```

It should print a low-battery alert for each reading below 20 %:

```
  LOW BATTERY -> {obs=https://example.org/fleet/obs/2, soc=18.5}
  LOW BATTERY -> {obs=https://example.org/fleet/obs/4, soc=12.0}
```

Every other demo runs the same way, swapping `-Dexec.mainClass`. Full walkthrough in
**[GETTING_STARTED.md](GETTING_STARTED.md)**, including the
[known limitations](GETTING_STARTED.md#6-known-limitations-on-this-release) of this alpha — a short
list of constructs that are accepted at registration but do not behave as SPARQL 1.1 specifies.
Most give no diagnostic at all; worth reading before you debug your own data.

```java
// Smart EV fleet: alert when a vehicle's battery state-of-charge drops below 20 %.
try (CQELSEngine engine = CQELSEngine.builder().withMemoryStore().build()) {
    DataStream telemetry = engine.createStream("Telemetry");

    engine.registerCqelsQuery("""
        PREFIX sosa: <http://www.w3.org/ns/sosa/>
        REGISTER QUERY LowBattery AS
        SELECT ?obs ?soc
        FROM STREAM Telemetry [NOW]
        WHERE { STREAM Telemetry { ?obs sosa:hasSimpleResult ?soc . } FILTER(?soc < 20) }
        """, row -> System.out.println("LOW BATTERY: " + row));

    engine.start();
    telemetry.push("https://example.org/fleet/obs/1",
                   "http://www.w3.org/ns/sosa/hasSimpleResult", 18.0);
}
```

### Use it as a dependency

```xml
<repositories>
  <repository>
    <id>cqels</id>
    <url>https://raw.githubusercontent.com/cqels/maven/main/releases</url>
  </repository>
</repositories>

<dependencies>
  <dependency>
    <groupId>org.cqels</groupId>
    <artifactId>cqels-engine</artifactId>
    <version>2.0.0-alpha.24</version>
  </dependency>
</dependencies>
```

> **No account, no token, no `settings.xml`.**

Pin the version, as above. Since the `2.0.0-alpha.21` release the repository also serves
`maven-metadata.xml`, so version ranges resolve. A range picks up the next alpha unreviewed, though,
and alphas change behaviour — see each release's notes.

---

## Demonstration scenarios

Runnable, verified demos in [`playground/`](playground/), grouped by use-case category —
new scenarios can be added under the matching heading.

All demos share **one coherent world**: a *smart electric-vehicle fleet / V2G depot*, layered
W3C [SOSA/SSN](https://www.w3.org/TR/vocab-ssn/) → [VSSo](https://www.w3.org/TR/vsso/) →
[COVESA VSS](https://covesa.global/project/vehicle-signal-specification/). Vehicles stream
telemetry — speed, battery state-of-charge, location, charge power — as `sosa:Observation`s whose
`observedProperty` is a VSS signal, joined against a static fleet graph (depot, charging stations,
geofenced zones, drivers, GTFS-style service duties). The shared vocabulary, fixed entities, and
push helpers live in [`Fleet.java`](playground/src/main/java/org/cqels/playground/Fleet.java), so the
examples connect into a single story rather than ad-hoc per-demo data. (The domain models a smart
electric-vehicle fleet / vehicle-to-grid (V2G) scenario.)

**Basics**
| Demo | Feature |
|------|---------|
| [`HelloCqels`](playground/src/main/java/org/cqels/playground/basics/HelloCqels.java) | `[NOW]` window + `FILTER` — the minimal continuous query |

**Windowing & aggregation**
| Demo | Feature |
|------|---------|
| [`WindowedAggregation`](playground/src/main/java/org/cqels/playground/windows/WindowedAggregation.java) | rolling `[RANGE]` + `GROUP BY` aggregates, re-emitted on every arrival |
| [`SlidingWindowTrends`](playground/src/main/java/org/cqels/playground/windows/SlidingWindowTrends.java) | sliding `[SLIDE … STEP …]` windows |
| [`CountWindow`](playground/src/main/java/org/cqels/playground/windows/CountWindow.java) | count-based `[TRIPLES N]` window |
| [`DirectionalWindow`](playground/src/main/java/org/cqels/playground/windows/DirectionalWindow.java) | directional/LARS `[FUTURE … EMIT …]` window |
| [`DirectionalMultiPatternJoin`](playground/src/main/java/org/cqels/playground/windows/DirectionalMultiPatternJoin.java) | `[FUTURE …]` + 2-pattern star join (since alpha.7; opt-in at first, runs without the property on alpha.22) |
| [`CollisionWarningReview`](playground/src/main/java/org/cqels/playground/windows/CollisionWarningReview.java) | combined `[PAST … FUTURE … STEP …]` window: reviewing collision warnings with `SEQ` and `NOT` |
| [`GroupConcatSummary`](playground/src/main/java/org/cqels/playground/windows/GroupConcatSummary.java) | `GROUP_CONCAT` string aggregation |

**Advanced query patterns**
| Demo | Feature |
|------|---------|
| [`StreamStaticJoin`](playground/src/main/java/org/cqels/playground/basics/StreamStaticJoin.java) | stream–static lookup join (static patterns outside `STREAM {}`) |
| [`AdvancedQueryOperators`](playground/src/main/java/org/cqels/playground/basics/AdvancedQueryOperators.java) | `OPTIONAL` / `UNION` / `FILTER NOT EXISTS` / `BIND` |

**Complex event processing**
| Demo | Feature |
|------|---------|
| [`ComplexEventPattern`](playground/src/main/java/org/cqels/playground/cep/ComplexEventPattern.java) | declarative CEP `FILTER(SEQ(…))` sequence detection |
| [`CepQuantifier`](playground/src/main/java/org/cqels/playground/cep/CepQuantifier.java) | CEP quantifier `?e+` (one-or-more) |

**Advanced CDSP analytics & CEP**
| Demo | Feature | Scenario |
|------|---------|----------|
| [`CorrelatedFaultCascade`](playground/src/main/java/org/cqels/playground/cep/CorrelatedFaultCascade.java) | CEP multi-triple (reified) events + cross-event `STR()` correlation filters + `FILTER(SEQ(?e1; ?e2; ?e3))` | Fault cascade: three different subsystem alerts from the same vehicle within 15 s → send it to the depot; the same alerts spread across two vehicles stay silent. |
| [`DriverAttentionWatchdog`](playground/src/main/java/org/cqels/playground/cep/DriverAttentionWatchdog.java) | CEP correlated negated sequence step `FILTER(SEQ(?e1; NOT ?e2; ?e3))` + same-vehicle guards, including on the negated step | Driver-attention watchdog: fast driving, then no braking by the same vehicle before its next fast reading → attention alert; another vehicle's brake does not suppress it. |
| [`SuddenSwerveDetector`](playground/src/main/java/org/cqels/playground/cdsp/SuddenSwerveDetector.java) | Two-reading temporal self-join in one `[RANGE 3s]` window + `BIND(ABS(…))` delta | Sudden-swerve incident: the steering wheel swings > 90° between two readings while above 50 km/h. |
| [`WetRoadBraking`](playground/src/main/java/org/cqels/playground/cdsp/WetRoadBraking.java) | Context-gated self-join (rain triple gates the reading pair) | Hard braking specifically on a wet road: a > 20 km/h drop fires only when it was raining as braking began. |
| [`FleetRiskLeaderboard`](playground/src/main/java/org/cqels/playground/cdsp/FleetRiskLeaderboard.java) | Windowed `GROUP BY` + `COUNT(*)`/`AVG` over a multi-pattern join + `HAVING` floor | Rolling per-vehicle risk score: speeding / violent-steering violations per 10 s window. |
| [`LiveEfficiencyTicker`](playground/src/main/java/org/cqels/playground/cdsp/LiveEfficiencyTicker.java) | `[SLIDE 3s STEP 1s]` sliding window + `GROUP BY` over two co-bound metrics | Live per-vehicle efficiency ticker: trailing average battery power vs speed. |

**S2DM model from a real export**
| Demo | Feature | Scenario |
|------|---------|----------|
| [`TrailerHealthMonitor`](playground/src/main/java/org/cqels/playground/s2dm/TrailerHealthMonitor.java) | Stream–static joins over the RDF that COVESA s2dm's own exporter wrote (`data_graph.ttl` + `skos.ttl`), a supplement of units and field descriptions read from the same schema, and QUDT unit conversions, plus a windowed `GROUP BY` over instance tags | Trailer wheel telemetry: each reading is placed in the model (wheel → tire or brake, with its description), every boolean alarm is caught without the query naming one (all three boolean fields in this schema are fault flags), a reading sent in another unit than the schema's (PSI for a kPa field) is converted with QUDT's factors, one that cannot be converted is flagged, and the lowest tire pressure is tracked per trailer and axle in the schema's unit. A misspelled field matches nothing, because the model does not contain it. |

**Query dialects**
| Demo | Feature |
|------|---------|
| [`CypherGraphQuery`](playground/src/main/java/org/cqels/playground/basics/CypherGraphQuery.java) | CypherQL `MATCH … RETURN` over a stream |

**Reasoning & validation** (add-on modules)
| Demo | Feature |
|------|---------|
| [`RdfsReasoning`](playground/src/main/java/org/cqels/playground/reasoning/RdfsReasoning.java) | RDFS/OWL inference over a stream (`cqels-reasoning-rete`) |
| [`ShaclValidation`](playground/src/main/java/org/cqels/playground/reasoning/ShaclValidation.java) | continuous [SHACL](https://www.w3.org/TR/shacl/) validation (`cqels-shacl`) |
| [`AspReasoning`](playground/src/main/java/org/cqels/playground/reasoning/AspReasoning.java) | Answer-Set Programming rules (`cqels-asp`) |

**Reasoning showcase**
| Demo | Feature | Scenario |
|------|---------|----------|
| [`TaxonomyEntailment`](playground/src/main/java/org/cqels/playground/reasoning/TaxonomyEntailment.java) | Multi-hop RDFS entailment — subclass-chain + type lifting + sub-property propagation (`cqels-reasoning-rete`) | A two-level depot taxonomy: queries against the top class and super-property still find a vehicle registered only at the bottom. |
| [`BoundedTransitiveClosure`](playground/src/main/java/org/cqels/playground/reasoning/BoundedTransitiveClosure.java) | Recursive (transitive-closure) inference with a work bound — `enableRecursiveInference` + `maxRecursionDepth` | A 4-level site containment chain: one transitive rule derives the long-range containments under a depth cap. |
| [`RetractableInference`](playground/src/main/java/org/cqels/playground/reasoning/RetractableInference.java) | Opt-in truth maintenance — `enableTruthMaintenance(true)` + `ReteNetwork.retract(...)` (`cqels-reasoning-rete`) | An overheat alert derived from a coolant reading is withdrawn when the reading is retracted. |
| [`MissionPreservationAsp`](playground/src/main/java/org/cqels/playground/reasoning/MissionPreservationAsp.java) | ASP negation-as-failure default rule (`cqels-asp`) | Mission preservation: a low-SoC vehicle is only "at risk" if it is not currently charging. |
| [`PersistentViolationAsp`](playground/src/main/java/org/cqels/playground/reasoning/PersistentViolationAsp.java) | ASP temporal persistence with stratified negation-as-failure (`cqels-asp`) | Persistent depot-zone speeding: flagged only on the 3rd consecutive over-limit reading. |

**Geospatial** (add-on module)
| Demo | Feature |
|------|---------|
| [`GeoSpatialFilter`](playground/src/main/java/org/cqels/playground/geo/GeoSpatialFilter.java) | OGC [GeoSPARQL](https://www.ogc.org/standard/geosparql/) `geof:sfWithin` (`cqels-geo`) |

**Extension functions** (add-on module)
| Demo | Feature |
|------|---------|
| [`ChargerRangeFilter`](playground/src/main/java/org/cqels/playground/basics/ChargerRangeFilter.java) | user-defined function by IRI (SPARQL 1.1 §17.6, alpha.11) — `cqels-functions-ext`, e.g. `cqfn:haversine(...)` |

**Standard vocabularies & domains**
| Demo | Feature |
|------|---------|
| [`SosaObservations`](playground/src/main/java/org/cqels/playground/basics/SosaObservations.java) | W3C [SOSA/SSN](https://www.w3.org/TR/vocab-ssn/) + [VSSo](https://www.w3.org/TR/vsso/) + VSS: per (vehicle × observed signal) averages |
| [`VehicleSignalsCdsp`](playground/src/main/java/org/cqels/playground/cdsp/VehicleSignalsCdsp.java) | flagship COVESA [VSS](https://covesa.global/) speeding detection + `GROUP BY` / `HAVING` |
| [`MessageLogReplay`](playground/src/main/java/org/cqels/playground/messages/MessageLogReplay.java) | W3C RSP CG [RDF Messages](https://w3c-cg.github.io/rsp/spec/messages): replay a Turtle message log (one message, one atomic element), per-message blank nodes, `[TRIPLES 1]` vs `[RANGE]` across messages, and results written back as a message log |
| [`MessageStreamOverSse`](playground/src/main/java/org/cqels/playground/messages/MessageStreamOverSse.java) | RDF Messages over [Server-Sent Events](https://w3c-cg.github.io/rsp/spec/primer#sse-live-streams): a producer serves each message as one `rdf-message` event with a JSON-LD payload; a consumer pushes each into the engine as one atomic element |
| [`NanopublicationMessages`](playground/src/main/java/org/cqels/playground/messages/NanopublicationMessages.java) | RDF Messages that are datasets: nanopublications from a TriG message log read with `GRAPH` inside `STREAM`, and new messages emitted by a continuous `CONSTRUCT` (both alpha.23) |

---

## Use CQELS as an MCP server

[`mcp-server/`](mcp-server/) packages the **published CQELS MCP server**
(`org.cqels:cqels-mcp`, a [Model Context Protocol](https://modelcontextprotocol.io/) server)
as a runnable jar behind a thin launcher that seeds the [`playground/`](playground/) demos'
**EV-fleet / V2G** world, so an MCP client such as Claude Desktop gets the full production
tool surface — **24 tools** covering the four agent-memory types
(`store_memory`/`recall_memory`, episodic `record_event`/`recall_episodes`, procedural
`save_procedure`/`run_procedure`, working-memory `assemble_context`), continuous stream
queries (`create_stream`, `push_stream_events`, `register_stream_query`, `remove_stream`), standing SHACL
invariants (`watch_invariant`) and ASP rules (`register_rules`), one-shot RDFS/OWL/SHACL/ASP
reasoning, decision lineage, and governance — plus **9 resources** and **10 prompt templates**, with
a fleet knowledge graph already loaded to query, watch, and reason over. Its single
dependency is the published `org.cqels:cqels-mcp`.

```bash
cd mcp-server            # from the repository root, not playground/
mvn -q package          # -> target/cqels-mcp-server.jar
```

Then point your MCP client at `java -jar …/cqels-mcp-server.jar` — see
[`mcp-server/README.md`](mcp-server/README.md) for the Claude Desktop configuration and a
smoke test. [`mcp-server/TUTORIAL.md`](mcp-server/TUTORIAL.md) runs the playground's use cases
from Claude Code or Claude Desktop, one prompt at a time, with the exact tool calls and results.
[`mcp-server/VIBE_TUTORIAL.md`](mcp-server/VIBE_TUTORIAL.md) is the relaxed version: plain-language
prompts only, from setup to a new demo.

---

## Query the engine over HTTP

[`sparql-endpoint/`](sparql-endpoint/) serves the engine's **background graph**, the graph its
streams join against, as a standard
[SPARQL 1.1 Protocol](https://www.w3.org/TR/sparql11-protocol/) endpoint. Any SPARQL client
(curl, YASGUI, rdflib, Jena, RDF4J) can query it. It is a thin launcher over the published
`org.cqels:cqels-engine`, like `mcp-server/`, and can seed the same EV-fleet world:

```bash
cd sparql-endpoint       # from the repository root, not playground/
mvn -q package          # -> target/cqels-sparql-endpoint.jar
CQELS_SPARQL_SEED_FLEET=true java -jar target/cqels-sparql-endpoint.jar
```

Defaults are loopback-only, read-only, with no federation (`SERVICE`/`LOAD`) and a
30-second execution limit. A non-loopback bind without a token refuses to start. Continuous
queries need the MCP server above; [GETTING_STARTED.md §7](GETTING_STARTED.md#7-reaching-the-engine-over-http)
explains which route fits which job, and
[`sparql-endpoint/README.md`](sparql-endpoint/README.md) has the configuration and security model.

---

## Connect nodes with the P2P plugin

[CQELS P2P](https://github.com/cqels/cqels-p2p) is a separate plugin that connects CQELS MCP servers directly to each
other. A node can follow another node's stream, query it continuously, or ask a named peer a one-shot SPARQL query.
Nodes behind NAT connect through a relay hub, with traffic encrypted end to end.

It is an alpha with its own [releases](https://github.com/cqels/cqels-p2p/releases), and it is off until you
enable it. It runs with the `cqels-mcp-<version>-shaded.jar` from this repository's
[releases](https://github.com/cqels/CQELS4J/releases); use the same version of both. Its
[README](https://github.com/cqels/cqels-p2p#readme) has the install steps and an example with a hub and two nodes.
Read its [security notes](https://github.com/cqels/cqels-p2p/blob/main/SECURITY.md) before you open a port.

---

## Interoperability with COVESA CDSP

[CDSP_MAPPING.md](CDSP_MAPPING.md) maps the [COVESA CDSP](https://github.com/COVESA/cdsp)
knowledge layer onto CQELS rule by rule — what its RDFox Datalog rules and SPARQL output queries
become as continuous queries, which CQELS features the port needs, and which are not ready yet.
The worked example is runnable:
[`CdspDrivingStyle`](playground/src/main/java/org/cqels/playground/cdsp/CdspDrivingStyle.java).

## Interoperability with COVESA S2DM

[S2DM_MAPPING.md](S2DM_MAPPING.md) records what [COVESA S2DM](https://github.com/COVESA/s2dm)'s
RDF export contains, what a continuous query can do with it, and what it leaves out (units,
`@range`, instance-tag markings, field descriptions). The export is real s2dm output, regenerated
offline in Docker by [`scripts/s2dm/export-trailer.sh`](scripts/s2dm/export-trailer.sh), which
also writes two clearly separate files of this repository's own: a supplement with the parts the
export drops, read from the same schema, and the schema's units linked to QUDT with the
conversions between them. The
worked example is
[`TrailerHealthMonitor`](playground/src/main/java/org/cqels/playground/s2dm/TrailerHealthMonitor.java).

## RDF Messages (W3C RSP CG)

[RDF_MESSAGES_MAPPING.md](RDF_MESSAGES_MAPPING.md) maps the RSP Community Group's
[RDF Messages](https://w3c-cg.github.io/rsp/spec/messages) draft onto CQELS: one message is one
atomic stream element, the window decides whether messages are read alone or together, and the
engine's N-Quads codec covers that log format. It records the measured gap
([#133](https://github.com/cqels/CQELS4J/issues/133), outside N-Quads) and what closed: since
`2.0.0-alpha.24` the codec reads comments and keeps an empty last message
([#126](https://github.com/cqels/CQELS4J/issues/126)); since `2.0.0-alpha.23`, `GRAPH` inside a
`STREAM` block reads a message's named graphs ([#125](https://github.com/cqels/CQELS4J/issues/125)), a continuous `CONSTRUCT` emits one message
per solution with a non-empty template ([#45](https://github.com/cqels/CQELS4J/issues/45)), and the codec carries RDF 1.2
triple terms.

It also describes what this repository adds:
- readers and writers for every log format the draft defines: Turtle, TriG, NDJSON-LD, YAML-LD
  and RDF/XML, beside the engine's N-Quads;
- a Server-Sent Events transport;
- the draft's companion test suite, run in CI.

The worked examples are
[`MessageLogReplay`](playground/src/main/java/org/cqels/playground/messages/MessageLogReplay.java),
[`MessageStreamOverSse`](playground/src/main/java/org/cqels/playground/messages/MessageStreamOverSse.java) and
[`NanopublicationMessages`](playground/src/main/java/org/cqels/playground/messages/NanopublicationMessages.java).

## Query language and standards

**CQELS-QL** is a continuous-query language: [SPARQL 1.1](https://www.w3.org/TR/sparql11-query/)
graph patterns extended with stream windows
(`FROM STREAM … [NOW | RANGE Ns | SLIDE Ns STEP Ms | TRIPLES N]`), directional (LARS) windows,
aggregation (`GROUP BY` / `HAVING`), and declarative complex-event patterns (`FILTER(SEQ(…))`).
Continuous property-graph queries use Cypher (CypherQL).

📘 **Full language reference: [`CQELS-QL_SPEC.md`](CQELS-QL_SPEC.md)** — focuses on the streaming
extensions over SPARQL (windows, stream–static joins, CEP; named windows are parsed but not yet
executed — see the spec), with grammar and examples.
The demos in [playground/](playground/) are runnable counterparts.

CQELS builds on and interoperates with these standards:

| Area | Standard / vocabulary |
|------|-----------------------|
| Graph query | [SPARQL 1.1](https://www.w3.org/TR/sparql11-query/) |
| RDF stream processing | [RSP-QL — W3C RSP Community Group](https://www.w3.org/community/rsp/) † |
| Quoted triples | [RDF-star / SPARQL-star](https://www.w3.org/2021/12/rdf-star.html) † |
| Property graphs | [openCypher](https://opencypher.org/) |
| Sensor observations | [W3C SOSA/SSN](https://www.w3.org/TR/vocab-ssn/) |
| Connected-vehicle signals | [COVESA VSS](https://covesa.global/) |
| Geospatial | [OGC GeoSPARQL](https://www.ogc.org/standard/geosparql/) |

† RSP-QL surface syntax and RDF-star/SPARQL-star are active alignment targets — see **Roadmap**.

---

## Roadmap

CQELS 2.0 (COSMO) is under active development toward a public release, aligned with the
[SmartEdge](https://smart-edge.eu/) project's open-source timeline; the current line is
the `2.0.0-alpha` series ([release verification](SUPPLY_CHAIN.md)).
Headline goals:

1. Run on ARM hardware (Raspberry Pi, Jetson Nano, …) as well as servers.
2. Support the recommended syntaxes of the [RSP Community Group](https://www.w3.org/community/rsp/)
   and RDF\*/SPARQL\*.
3. Support Cypher and CEP operators alongside CQELS-QL.

---

## License

CQELS is released as an open-science artifact under the **[MIT License](LICENSE)**.

## Funding & acknowledgments

CQELS 2.0 (COSMO) is funded by DFG, BMBF, Horizon Europe and Chips-JU across the
[COSMO](https://gepris.dfg.de/gepris/projekt/453130567?language=en) (DFG, project
453130567), [BIFOLD](https://bifold.berlin/), [SmartEdge](https://smart-edge.eu/)
(EU Horizon Europe, grant agreement 101092908), [AIoTwin](https://aiotwin.eu/) and
[SMARTY](https://www.smarty-project.eu/) projects. Before that, the team was funded by
EU and Irish funding agencies across more than ten projects over the past twelve years.
