# CQELS Engine — Getting-Started Examples

Self-contained programs demonstrating the capabilities of the CQELS 2.0 continuous query
engine — from a one-line filter through windows, joins, the SPARQL algebra, CEP, and the
Cypher dialect, to standard-vocabulary (W3C SOSA/SSN, VSSo, COVESA VSS) scenarios. Each is a
`main()` you can run directly.

To run the same use cases by asking Claude instead of writing Java, start with
[`mcp-server/VIBE_TUTORIAL.md`](../mcp-server/VIBE_TUTORIAL.md), which uses plain-language prompts
only. [`mcp-server/TUTORIAL.md`](../mcp-server/TUTORIAL.md) shows the exact tool calls and results.

## One coherent world: a smart EV fleet / V2G depot

Every demo tells one story: a depot operates a small fleet of electric vehicles streaming
telemetry — speed, battery state-of-charge, location, steering, charge power. Each reading is
wrapped as a `sosa:Observation` whose `observedProperty` is a COVESA VSS signal (e.g.
`vss:Speed`, `vss:Powertrain.TractionBattery.StateOfCharge.Current`), whose
`hasFeatureOfInterest` is the vehicle (a `vsso:Vehicle`), and which carries a numeric
`hasSimpleResult` value. The model layers **W3C SOSA/SSN → VSSo → COVESA VSS** for richer
semantics, and vehicle ids are pseudonymous asset ids (EV-7Q2 / EV-3K8 / EV-9TZ), never plates.

Shared vocabulary, the canonical observation push, and the seeded static context (depot,
charging stations, geofenced zones, drivers, GTFS-style service assignments) live in
[`Fleet.java`](src/main/java/org/cqels/playground/Fleet.java) so the demos form a single
connected world rather than ad-hoc per-demo data. The domain models a smart electric-vehicle fleet /
vehicle-to-grid (V2G) scenario.

> **Reading the output:** CQELS is a *continuous* engine, and what it emits per arrival depends on
> the query's shape. A window query of one triple pattern with a fixed predicate (`?o ex:v ?x`)
> reports each new solution once, as its element arrives. Multi-pattern window queries, a single
> pattern with a variable predicate, and rolling aggregates re-evaluate the window and re-emit the current
> results (RStream-style). Because each observation is pushed as several triples, you'll see a result
> row or aggregate **printed multiple times** as a reading streams in, and counts climb while the
> window fills. That repetition is the engine working, not a
> bug; the **latest / distinct values** are the answer. The demos print every emission so the dynamics
> are visible. Since `2.0.0-alpha.23`, a `[SLIDE d STEP s]` aggregate is the exception: it reports
> once per closed window, not per arrival (`SlidingWindowTrends`, `LiveEfficiencyTicker`).
> Since `2.0.0-alpha.22`, a windowed join of several patterns over one stream can
> report only its new rows with `SELECT Istream(?a ?b)`
> ([spec §8](../CQELS-QL_SPEC.md#8-stream-output-operators-rsp-ql)).

## Prerequisites

- JDK 17+ and Maven 3.8+

That is the whole list. Dependencies resolve anonymously from
`https://raw.githubusercontent.com/cqels/maven/main/releases`, which this project's POM already
points at — no account, no token, no `~/.m2/settings.xml`.

## Build & run

```bash
mvn -q compile

# Default (HelloCqels):
mvn -q exec:java

# Any scenario, by package:

# basics — the first query, joins with the static graph, operators, Cypher, SOSA, an extension function
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.basics.HelloCqels
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.basics.StreamStaticJoin
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.basics.AdvancedQueryOperators
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.basics.CypherGraphQuery
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.basics.SosaObservations
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.basics.ChargerRangeFilter

# windows — Windows and aggregation
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.windows.WindowedAggregation
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.windows.SlidingWindowTrends
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.windows.CountWindow
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.windows.DirectionalWindow
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.windows.DirectionalMultiPatternJoin
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.windows.CollisionWarningReview
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.windows.GroupConcatSummary

# cep — Complex event processing
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.cep.ComplexEventPattern
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.cep.CepQuantifier
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.cep.CorrelatedFaultCascade
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.cep.DriverAttentionWatchdog

# cdsp — COVESA VSS / CDSP analytics
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.cdsp.VehicleSignalsCdsp
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.cdsp.SuddenSwerveDetector
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.cdsp.WetRoadBraking
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.cdsp.FleetRiskLeaderboard
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.cdsp.LiveEfficiencyTicker
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.cdsp.CdspDrivingStyle

# s2dm — COVESA S2DM: the concept layer, then a real s2dm export
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.s2dm.S2dmConceptCatalog
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.s2dm.S2dmInstanceZones
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.s2dm.SkosConceptRollup
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.s2dm.TrailerHealthMonitor

# reasoning — Reasoning and validation (RDFS, SHACL, ASP)
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.reasoning.RdfsReasoning
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.reasoning.ShaclValidation
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.reasoning.AspReasoning
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.reasoning.TaxonomyEntailment
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.reasoning.BoundedTransitiveClosure
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.reasoning.RetractableInference
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.reasoning.MissionPreservationAsp
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.reasoning.PersistentViolationAsp

# geo — Geospatial
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.geo.GeoSpatialFilter

# messages — W3C RSP CG RDF Messages
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.messages.RdfMessageIngestion
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.messages.MessageLogReplay
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.messages.MessageStreamOverSse
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.messages.NanopublicationMessages

# Behaviour-truth probe (not a demo — asserts this repo's engine claims are still true):
mvn -q exec:java -Dexec.mainClass=org.cqels.playground.probe.CapabilityProbe
```

Each program prints what it pushes and what the engine emits, then exits on its own.

Every demo sits in a package named after its feature, as above. The vocabulary and helpers they
share, [`Fleet`](src/main/java/org/cqels/playground/Fleet.java), stay in `org.cqels.playground`;
the S2DM demos share theirs in [`s2dm/S2dm`](src/main/java/org/cqels/playground/s2dm/S2dm.java), and
the message demos use the RDF Message Log readers and writers in
[`messages/io`](src/main/java/org/cqels/playground/messages/io/).

## Every demo's output is tested

`mvn test` runs [`DemoOutputTest`](src/test/java/org/cqels/playground/DemoOutputTest.java). It runs
every class with a `main` (except `CapabilityProbe`, which CI runs on its own) in a separate JVM,
four at a time, and compares what each prints with its file in
[`src/test/resources/expected-output/`](src/test/resources/expected-output/). A new demo fails the
test until it has a file, and a file whose demo is gone fails it too.

For that, a demo must print the same thing on every run: nothing that varies between runs (random
IDs, ports, the wall clock), and windows that hold the same readings every time. So every demo with
a time window gives each reading an explicit event time, rather than letting the engine stamp it on
arrival. The demos don't sleep: a gap such as "5.5 s later" is a gap in event time, not a pause, so
what a demo prints doesn't depend on how fast the machine runs it. (The reasoning demos built on
the RETE processor still stamp facts on arrival; its facts expire after five minutes, which no run
comes near.)

When a demo's output changes on purpose, regenerate its file on JDK 17, the JDK CI uses, and review
the diff:

```bash
mvn -q test -Dtest=DemoOutputTest -Dexpected.update=true
```

## The scenarios

Grouped by use-case category — add new demos under the matching heading, put the class in the
matching package, and list it in the table + the `Build & run` block above.

### Basics
| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`HelloCqels`](src/main/java/org/cqels/playground/basics/HelloCqels.java) | `[NOW]` window + `FILTER` | Low-battery alert: raise an alert whenever a vehicle's state-of-charge drops below 20 % — the minimal continuous query. |

### Windowing & aggregation
| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`WindowedAggregation`](src/main/java/org/cqels/playground/windows/WindowedAggregation.java) | `[RANGE 3s]` rolling + `GROUP BY` | Per-vehicle average / peak speed and sample count over the last 3 seconds; every arrival re-emits the current per-vehicle rows. |
| [`SlidingWindowTrends`](src/main/java/org/cqels/playground/windows/SlidingWindowTrends.java) | `[SLIDE 4s STEP 2s]` + `GROUP BY` | Per-vehicle moving state-of-charge (battery-drain) trend — average / min / max, one row per vehicle as each 2-second step closes a window. |
| [`CountWindow`](src/main/java/org/cqels/playground/windows/CountWindow.java) | `[TRIPLES 30]` count-based window | Observations per vehicle over the most recent stream triples (the last N readings, not seconds). |
| [`DirectionalWindow`](src/main/java/org/cqels/playground/windows/DirectionalWindow.java) | `[FUTURE 2s EMIT EARLY_AND_FINAL]` (LARS) | Forward-looking charge-reading counts per vehicle during a V2G charging burst (running + final rows). |
| [`DirectionalMultiPatternJoin`](src/main/java/org/cqels/playground/windows/DirectionalMultiPatternJoin.java) | `[FUTURE 2s]` + 2-pattern star join (since alpha.7; opt-in at first, runs without the property since alpha.22) | V2G readiness: join each vehicle's SoC and charge-power readings observed inside the same forward window — with `cqels.directional.multiPatternSelect=true` set in `main()` for older alphas (since alpha.22 it runs unset); rows surface per closed window. |
| [`CollisionWarningReview`](src/main/java/org/cqels/playground/windows/CollisionWarningReview.java) | Combined past-and-future window `[PAST 2s FUTURE 1s STEP 1s]` with `SEQ` and a trailing `NOT`; `[NOW]` beside it | Forward-collision warnings on time to collision (TTC < 2 s). The live warning fires at once under `[NOW]`; a review over the combined window then judges each warning with context from both sides: did the vehicle close in gradually before it, and did the driver brake after it (with the reaction time)? "No brake" is only decided once the window's future second has passed. Anchors sit on a fixed 1 s grid and each window is `(anchor-2s, anchor+1s]`, so each warning appears in three windows; the demo judges it in the one where it falls in the second up to the anchor. |
| [`GroupConcatSummary`](src/main/java/org/cqels/playground/windows/GroupConcatSummary.java) | `GROUP_CONCAT(…; SEPARATOR=…)` | Per-vehicle observation count + the list of observed VSS signals per 3-second window. |

### Advanced query patterns
| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`StreamStaticJoin`](src/main/java/org/cqels/playground/basics/StreamStaticJoin.java) | stream–static lookup join | Enrich each speed reading with the vehicle's assigned driver and GTFS-style service route from the seeded fleet graph (static patterns outside `STREAM {}`). |
| [`AdvancedQueryOperators`](src/main/java/org/cqels/playground/basics/AdvancedQueryOperators.java) | `OPTIONAL` / `UNION` / `FILTER NOT EXISTS` / `BIND` | Enrich each speed reading against the static fleet graph: OPTIONAL battery state-of-health, a UNION supervisor-or-backup contact, FILTER NOT EXISTS to drop vehicles in maintenance, and BIND for speed headroom. |

### Complex event processing
| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`ComplexEventPattern`](src/main/java/org/cqels/playground/cep/ComplexEventPattern.java) | declarative CEP `FILTER(SEQ(...))` | Road-rage detection: a sharp speed **drop** then a sharp speed **spike** within a window (order matters). |
| [`CepQuantifier`](src/main/java/org/cqels/playground/cep/CepQuantifier.java) | CEP quantifier `?e+` | Impaired driving: a speed drop, then one-or-more lane-weaves, then a speed spike — a variable-length sequence. |

### Advanced CDSP analytics & CEP

Deeper query shapes adapted from the COVESA CDSP vehicle-signal scenario suite — multi-triple
CEP events with cross-event correlation, a negated sequence step, two-reading temporal
self-joins, and heavier windowed analytics. The detector demos push both a matching scenario
and a counter-example that must stay silent, so the discriminating power of each construct is
visible; the ticker instead demonstrates window eviction (the run outlasts the window).

| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`CorrelatedFaultCascade`](src/main/java/org/cqels/playground/cep/CorrelatedFaultCascade.java) | CEP multi-triple (reified) events + cross-event `STR()` correlation filters + `FILTER(SEQ(?e1; ?e2; ?e3))` | Fault cascade: three **different** subsystem alerts (inverter over-temp, brake wear, tire pressure) from the **same** vehicle within 15 s → send it to the depot; the same alerts spread across two vehicles stay silent. |
| [`DriverAttentionWatchdog`](src/main/java/org/cqels/playground/cep/DriverAttentionWatchdog.java) | CEP **correlated** negated sequence step `FILTER(SEQ(?e1; NOT ?e2; ?e3))` + cross-event `STR()` guards on the fast readings *and* on the negated step | Driver-attention watchdog: fast (> 80 km/h), then **no** braking reading (< 40) *by the same vehicle* before the next fast reading (> 60) → attention alert; the vehicle's own hard-brake in the gap keeps it quiet, a *different* vehicle braking in the gap no longer suppresses the alert, and two fast readings from *different* vehicles cannot pair. |
| [`SuddenSwerveDetector`](src/main/java/org/cqels/playground/cdsp/SuddenSwerveDetector.java) | Two-reading temporal self-join in one `[RANGE 3s]` window + `BIND(ABS(…))` delta + compound `FILTER` | Sudden-swerve incident: the steering wheel swings > 90° between two readings while above 50 km/h — a cruise wiggle and a hard swing at parking speed both stay silent. |
| [`WetRoadBraking`](src/main/java/org/cqels/playground/cdsp/WetRoadBraking.java) | Context-gated self-join: the deceleration pair counts only when a rain triple accompanies the first reading | Hard braking specifically on a wet road: a > 20 km/h drop fires only when it was raining as braking began — the identical drop on a dry road stays silent. |
| [`FleetRiskLeaderboard`](src/main/java/org/cqels/playground/cdsp/FleetRiskLeaderboard.java) | Windowed `GROUP BY` + `COUNT(*)`/`AVG` over a multi-pattern reading join, compound `OR` `FILTER`, `HAVING` floor | Rolling per-vehicle risk score: speeding / violent-steering violations per 10 s window — the hard-driven EV tops the board, a two-slip vehicle is gated out by `HAVING`, the clean one never groups. |
| [`CdspDrivingStyle`](src/main/java/org/cqels/playground/cdsp/CdspDrivingStyle.java) | Windowed two-reading self-join + `BIND(ABS(…))` + `GROUP BY`/`AVG` | The COVESA CDSP **aggressive-driving** use case: a steering swing > 210° within 3 s while moving > 10 km/h. CDSP implements the detection as eight RDFox Datalog rules; here it is one continuous query, because the window replaces the temporal bookkeeping the rules hand-roll. Its separate output query assembles *segments*, which this does not reproduce — that needs the pair ordered in time. A parked swing and a gentle correction at speed both stay silent, as does a vehicle that slowed before swerving — including when that case is replayed out of order, because the pair is ordered by `sosa:phenomenonTime` rather than by arrival. See [CDSP_MAPPING.md](../CDSP_MAPPING.md). |
| [`LiveEfficiencyTicker`](src/main/java/org/cqels/playground/cdsp/LiveEfficiencyTicker.java) | `[SLIDE 3s STEP 1s]` sliding window + `GROUP BY` over two co-bound metrics on a per-tick reading node | Live per-vehicle efficiency ticker: trailing average battery power vs speed — the hard-driven EV draws ~3× the power of the economical one at only ~2× the speed, the depot-parked EV shows positive (V2G charging) power at 0 km/h, and early ticks demonstrably age out of the window. |

### S2DM concept layer

The COVESA [S2DM](https://github.com/COVESA/s2dm) (Simplified Semantic Data Modeling) approach
lets subject-matter experts model in **GraphQL SDL**; its tooling projects that schema into
**SKOS** RDF, where each GraphQL type and field becomes a `skos:Concept` with a `skos:prefLabel`
and collection membership. Because that projection is ordinary RDF, it drops straight into CQELS
as static context — so a continuous query can be written against *modelled concepts* instead of
hard-coded VSS signal paths. [`S2dm`](src/main/java/org/cqels/playground/s2dm/S2dm.java) holds the
shared vocabulary and seeds a hand-built catalogue in the shape of s2dm's **older** SKOS exporter
(once run as `s2dm generate skos-skeleton`): each concept typed `s2dm:ObjectType` or `s2dm:Field`,
language-tagged labels, a `skos:definition` on fields as well as types, and the collection
structure. The concepts themselves are only partly drawn from the s2dm repository's own schemas,
with a couple added to give the rollup a hierarchy.

| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`S2dmConceptCatalog`](src/main/java/org/cqels/playground/s2dm/S2dmConceptCatalog.java) | Stream–static join against a SKOS concept graph; `[TRIPLES 1]` over atomic multi-statement elements | Readings are presented with the label and definition the *modeller* wrote: the query joins live telemetry to `skos:prefLabel` / `skos:definition`, so renaming a concept upstream changes every consumer with no query edit. |
| [`S2dmInstanceZones`](src/main/java/org/cqels/playground/s2dm/S2dmInstanceZones.java) | `FILTER` over instance-tag bindings + `GROUP BY` on a compound (row × side) key | S2DM **instance tags**: one `Door.isOpen` concept tagged with an `InCabinZone` (row × side) replaces VSS's exploded `…Row1.DriverSide.IsOpen` paths — "any door, any zone" binds row/side as data, a rear-passenger-side interlock filters on the tag, and a dashboard counts door-open *events* per vehicle and zone (current state would need the latest reading per zone, which this release cannot express). A third row changes the data, not the query. |
| [`SkosConceptRollup`](src/main/java/org/cqels/playground/s2dm/SkosConceptRollup.java) | Custom RETE rules (`cqels-reasoning-rete`) over `skos:broader` | Rolling observations up the concept hierarchy: `Seat`/`Door` readings answer a query that asks only about `Cabin`, and one two hops up that asks only about `Vehicle`; `Powertrain` — narrower than `Vehicle` but not than `Cabin` — answers the vehicle query and correctly stays out of the cabin one. SKOS carries no RDFS entailment, so the lift is stated as an explicit rule rather than inherited from `rdfs:subClassOf`. |

> These are written against the **published** `2.0.0-alpha.23` surface. Five engine limitations
> came up while building an earlier version of these demos, each filed with a minimal reproducer:
> [#54](https://github.com/cqels/CQELS4J/issues/54) (static patterns do not eliminate),
> [#55](https://github.com/cqels/CQELS4J/issues/55) (prefixed names in `FILTER`),
> [#56](https://github.com/cqels/CQELS4J/issues/56) (property paths registered despite a parse
> error), [#57](https://github.com/cqels/CQELS4J/issues/57) (reasoner skips atomic elements) and
> [#58](https://github.com/cqels/CQELS4J/issues/58) (rules cannot read the background graph). All
> four bugs are fixed. `#56`'s fix was a loud parse-time rejection; since `2.0.0-alpha.22` paths
> also run, but only inside the `STREAM` block of a query with no static graph pattern, so a path
> over the static concept graph is still refused. Only `#58` is still open as a limitation. Each
> demo's Javadoc names what it still works around rather than hiding it — `SkosConceptRollup`
> names two: `#58`, and paths over the static graph.
>
> The current command, `s2dm export rdf`, differs from that older shape in two ways that matter
> here: it never gives a field a `skos:definition`, so `S2dmConceptCatalog`'s definition join
> returns no rows for a field observation; and the `s2dm:ObjectType`/`s2dm:Field` typing moved
> out of `skos.ttl` into a separate `data_graph.ttl`, so a query guarding on it needs both files
> loaded. See [S2DM_MAPPING.md §5](../S2DM_MAPPING.md#5-what-the-export-does-not-carry).

### S2DM model from a real export

Unlike the section above, this demo loads RDF that s2dm itself wrote:
[`src/main/resources/s2dm/trailer/`](src/main/resources/s2dm/trailer/) holds `skos.ttl` and
`data_graph.ttl` from `s2dm export rdf` on s2dm's own trailer example, committed as the tool wrote
them and regenerated offline in Docker by
[`scripts/s2dm/export-trailer.sh`](../scripts/s2dm/export-trailer.sh). The same script writes
`supplement.ttl`, which is not s2dm output: field descriptions, default units and instance-tag
fields that the export drops, read from the same schema by this repository's
[`scripts/s2dm/supplement.py`](../scripts/s2dm/supplement.py), and `units.ttl`, the schema's unit
enum values linked to QUDT units with the conversions between them
([`scripts/s2dm/units.py`](../scripts/s2dm/units.py)).
[S2DM_MAPPING.md](../S2DM_MAPPING.md) explains what the export contains, what it leaves out, and
what the supplement and `units.ttl` add.

| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`TrailerHealthMonitor`](src/main/java/org/cqels/playground/s2dm/TrailerHealthMonitor.java) | Stream–static joins over the s2dm data graph (`s2dm:hasField`, `s2dm:hasOutputType`) and the supplement (`s2x:defaultUnit`, field `skos:definition`); unit conversion by a static join and `BIND` arithmetic; `OPTIONAL` with `FILTER(!BOUND)`; `FILTER` on IRIs; `[TRIPLES 1]` over atomic multi-statement elements; windowed `GROUP BY` joined to static data | Trailer wheel telemetry, each reading tagged with the schema's instance tags (trailer, axle, side, and position from the outside in). Each reading is placed in the model: a tire pressure reading comes back as `VehicleTrailerWheel.tire` → `TrailerWheelTire`, "Tire signals for wheel." Every boolean alarm (`isPressureLow`, `isBrakesWorn`, `isFluidLevelLow`) is caught by asking which fields return `s2dm:Boolean`, so the query names none of them; that holds because every boolean in this schema is a fault flag. A tire pressure sent as 32 PSI is converted to the schema's `KILOPASCAL` with QUDT's factor, 220.63 kPa, and becomes its axle's lowest pressure, which is tracked per trailer and axle in kPa. A pressure sent in percent has no conversion: it is flagged with the field's own description, "Tire pressure in kilo-Pascal.", and not counted. A misspelled field carrying `true` raises no alarm, because the model does not contain it; without the `s2dm:Boolean` guard it would. |

### Query dialects
| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`CypherGraphQuery`](src/main/java/org/cqels/playground/basics/CypherGraphQuery.java) | CypherQL `MATCH … RETURN` | Continuous property-graph matching (`MATCH (o:Observation) RETURN o`) over the telemetry stream. |

### Reasoning & validation (add-on modules)
| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`RdfsReasoning`](src/main/java/org/cqels/playground/reasoning/RdfsReasoning.java) | RDFS/OWL inference — `cqels-reasoning-rete` | An `ex:DepotVehicle rdfs:subClassOf vsso:Vehicle` schema lets a query for `vsso:Vehicle` match the EV via inference. |
| [`ShaclValidation`](src/main/java/org/cqels/playground/reasoning/ShaclValidation.java) | continuous [SHACL](https://www.w3.org/TR/shacl/) — `cqels-shacl` | Require every `sosa:Observation` to carry a result; `conforms` flips from `false` to `true` as the result arrives for the same observation. |
| [`AspReasoning`](src/main/java/org/cqels/playground/reasoning/AspReasoning.java) | Answer-Set Programming — `cqels-asp` | A logic rule derives `convoy(V1,V2)` for two distinct vehicles reporting telemetry together (join + inequality). |

> Since `2.0.0-alpha.7` the ASP module also ships an opt-in *warm parse-cache* solver backend
> (`WarmParseCacheAspSolverBackend`, parses the base program once and reuses it across continuous
> solves). It is not exposed by the `registerAspQuery` convenience overloads — those always use the
> default backend — but it **is** reachable from the engine facade: construct the query with the
> 5-arg `AspContinuousQuery` constructor and hand it to the generic `registerQuery`, which accepts
> it because `AspContinuousQuery implements ContinuousQuery`:
>
> ```java
> String foi = "http://www.w3.org/ns/sosa/hasFeatureOfInterest";
> // The fact mapper emits rdf/3, so write the rule over rdf(...), as AspReasoning does.
> String program = "convoy(V1, V2) :- rdf(O1, iri(\"" + foi + "\"), V1),\n"
>                + "                  rdf(O2, iri(\"" + foi + "\"), V2), V1 != V2.\n";
>
> try (CQELSEngine engine = CQELSEngine.builder().id("warm").withMemoryStore().build()) {
>     DataStream stream = engine.createStream("default");
>     AspContinuousQuery q = new AspContinuousQuery(
>             "WarmConvoy", program, AspStreamSolveConfig.builder().build(),
>             new AspFactMapper(), new WarmParseCacheAspSolverBackend());
>     engine.registerQuery(q, result -> System.out.println(result.getAtoms()));
>     engine.start();
>     stream.pushTriple("https://ex.org/o1", foi, "https://ex.org/vehicleA");
>     stream.pushTriple("https://ex.org/o2", foi, "https://ex.org/vehicleB");
>     Thread.sleep(1500);
> }
> ```
>
> No demo ships here yet — the reason is scope, not reachability. The block above was compiled and
> run verbatim against `2.0.0-alpha.23` (inside a `main`, with the obvious imports) and prints
> `convoy(...)` atoms: it registers through the facade and the solver derives. Note the rule shape — a program written over `obs(...)` registers and
> returns result objects but derives nothing, because the mapper only ever emits `rdf/3`.

### Reasoning showcase

Deeper reasoning shapes across the RETE (`cqels-reasoning-rete`) and ASP (`cqels-asp`) add-ons —
multi-hop entailment, bounded recursion, truth maintenance, and negation-as-failure defaults.
Each demo pairs the derivation with a case that must NOT derive, so the semantics are visible.

| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`TaxonomyEntailment`](src/main/java/org/cqels/playground/reasoning/TaxonomyEntailment.java) | Multi-hop RDFS entailment — rdfs11 subclass-chain transitivity + rdfs9 type lifting + rdfs7 sub-property propagation (`cqels-reasoning-rete`) | Two-level depot taxonomy + a property axiom: EV-3K8 registers only at the bottom class and reports only the specific property, yet queries against the TOP class and SUPER property still find it; a class with no axiom into the taxonomy stays invisible. |
| [`BoundedTransitiveClosure`](src/main/java/org/cqels/playground/reasoning/BoundedTransitiveClosure.java) | Recursive (transitive-closure) inference with a work bound — `enableRecursiveInference` + `maxRecursionDepth` and an observable truncation counter | A 4-level site containment chain streamed as direct `ex:partOf` edges: one transitive rule derives the long-range containments; a disconnected edge derives nothing. Dedup reaches the fixpoint naturally; the depth cap is a hard ceiling on cascade work. |
| [`RetractableInference`](src/main/java/org/cqels/playground/reasoning/RetractableInference.java) | Opt-in truth maintenance — `enableTruthMaintenance(true)` + `ReteNetwork.retract(...)` (`cqels-reasoning-rete`) | An over-95 °C coolant reading derives an overheat alert; retracting the glitched reading also withdraws the alert — working memory before/after shows assert-then-retract ≡ never-asserted. |
| [`MissionPreservationAsp`](src/main/java/org/cqels/playground/reasoning/MissionPreservationAsp.java) | ASP negation-as-failure default rule (`cqels-asp`): `mission_at_risk(V) :- needs_charge(V), not charging(V)` | Mission preservation: SoC below the vehicle's next-duty reserve derives `needs_charge`, but the mission is only at risk if the EV is **not** plugged in — the charging vehicle needs charge yet never goes at-risk. |
| [`PersistentViolationAsp`](src/main/java/org/cqels/playground/reasoning/PersistentViolationAsp.java) | ASP temporal persistence with two-level stratified negation-as-failure (`cqels-asp`) | Persistent depot-zone speeding: flagged only on the 3rd **consecutive** over-limit reading; an interleaved vehicle whose compliant reading breaks every chain is never flagged. |

### Geospatial (add-on module)
| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`GeoSpatialFilter`](src/main/java/org/cqels/playground/geo/GeoSpatialFilter.java) | OGC [GeoSPARQL](https://www.ogc.org/standard/geosparql/) `geof:sfWithin` — `cqels-geo` | Keep only readings whose WKT location falls inside the depot geofence — the vehicles currently in the depot zone. |

### Extension functions (add-on module)
| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`ChargerRangeFilter`](src/main/java/org/cqels/playground/basics/ChargerRangeFilter.java) | user-defined function by IRI (SPARQL 1.1 §17.6, alpha.11) — `cqels-functions-ext` | Call `urn:cqels:fn:haversine(...)` from the query to keep only vehicles within 5 km of the depot charge hub. The reference function self-registers via `ServiceLoader` — on the classpath, no Java glue. |

### Standard vocabularies & domains
| Class | CQELS feature | Scenario |
|-------|---------------|----------|
| [`SosaObservations`](src/main/java/org/cqels/playground/basics/SosaObservations.java) | W3C [SOSA/SSN](https://www.w3.org/TR/vocab-ssn/) + multi-pattern stream join | Average / count per (vehicle × observed VSS signal) — the `observedProperty` keeps speed and battery readings apart. |
| [`VehicleSignalsCdsp`](src/main/java/org/cqels/playground/cdsp/VehicleSignalsCdsp.java) | COVESA [VSS](https://covesa.global/) (CDSP) + `GROUP BY` + `HAVING` | The flagship query: per-vehicle top/average speed over a window, emitting only vehicles that were speeding. |
| [`RdfMessageIngestion`](src/main/java/org/cqels/playground/messages/RdfMessageIngestion.java) | W3C [RSP CG **RDF Messages**](https://w3c-cg.github.io/rsp/spec/messages) N-Quads envelope (`RdfMessageCodec`, alpha.9) | Decode a `VERSION "1.2-messages"` document into atomic observations and push each as one stream element, so a multi-pattern `[NOW]` query binds two predicates of the *same* observation. |
| [`MessageLogReplay`](src/main/java/org/cqels/playground/messages/MessageLogReplay.java) | RDF Messages **Turtle** log reader/writer ([`RdfMessageLog`](src/main/java/org/cqels/playground/messages/io/RdfMessageLog.java)); `[TRIPLES 1]` vs `[RANGE 30s]` | Replay [`cabin-temperatures.ttl`](src/main/resources/messages/cabin-temperatures.ttl): 6 messages, the same `_:r` label in every observation. Read one message at a time, 4 readings; read as one plain document, the labels collide into 1 blank node and the same query returns 16 rows. Results go back out as a message log that re-reads as 4 messages. See [RDF_MESSAGES_MAPPING.md](../RDF_MESSAGES_MAPPING.md). |
| [`MessageStreamOverSse`](src/main/java/org/cqels/playground/messages/MessageStreamOverSse.java) | RDF Messages over **Server-Sent Events** ([`SseMessageChannel`](src/main/java/org/cqels/playground/messages/io/SseMessageChannel.java)); NDJSON-LD, YAML-LD and RDF/XML logs in [`JsonLdMessageLog`](src/main/java/org/cqels/playground/messages/io/JsonLdMessageLog.java) and [`RdfXmlMessageLog`](src/main/java/org/cqels/playground/messages/io/RdfXmlMessageLog.java) | The same six messages served as `rdf-message` events with JSON-LD payloads, read as they arrive and pushed into the engine: 6 events, 4 readings, as in the replay. |
| [`NanopublicationMessages`](src/main/java/org/cqels/playground/messages/NanopublicationMessages.java) | RDF Messages that are **datasets**: `GRAPH` inside `STREAM` (alpha.23, #125) and a continuous **`CONSTRUCT`** emitting messages (alpha.23, #45), over a **TriG** log | Replay [`battery-nanopubs.trig`](src/main/resources/messages/battery-nanopubs.trig): four nanopublications, each one message of four named graphs. Without `GRAPH`, a low-battery query also flags bus 23 on an uncorrected figure from a provenance graph; following the head's graph names gives the asserted value only. A `CONSTRUCT` emits one battery-check message per low assertion (2), written as a Turtle message log that reads back the same. |

## Keeping the caveats honest

A couple of demos document engine behaviour they work around — background-graph reasoning
([#58](https://github.com/cqels/CQELS4J/issues/58)) and property paths over the static graph. Those notes rot
in a direction nothing else catches: when upstream **fixes** one, the workaround keeps working and
the build stays green while the prose quietly becomes false — which is exactly what happened to
four other notes this table used to carry (`#54`, `#55`, `#56`, `#57`), all since fixed.

[`CapabilityProbe`](src/main/java/org/cqels/playground/probe/CapabilityProbe.java) is not a demo — it
asserts both directions and fails if reality and the documentation have diverged, naming the files
to edit:

```bash
scripts/ci/capability-probe.sh
```

Its checks sit in [`probe/`](src/main/java/org/cqels/playground/probe/), one class per area (query
evaluation, static joins, aggregates, CEP, reasoning, RDF Messages); `CapabilityProbe` runs them.

It covers API-shape claims too, not just query behaviour: that the warm parse-cache ASP backend is
reachable through the facade's generic `registerQuery` (asserted by registering one and seeing it
solve), and that `registerAspQuery` still has no backend-accepting overload (checked reflectively).

It runs on every PR and nightly (`.github/workflows/version-truth.yml`), and `RELEASING.md` step 4
runs it on a version bump — the moment such claims most often stop being true.

## Adapting them

- Change the CQELS-QL string to try other windows (`[TRIPLES N]`), aggregates
  (`SUM`, `MIN`), or clauses (`HAVING`, `ORDER BY`, `LIMIT`).
- `engine.createStream(name)` returns a `DataStream` with several `push(...)`
  overloads (RDF `Statement`, `(subject, predicate, value)` with `String`/`double`/
  `long`/`IRI` objects, and explicit-timestamp variants).
- Bump `<cqels.version>` in [`pom.xml`](pom.xml) to track new releases.
