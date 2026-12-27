# Tutorial: drive the playground from Claude through MCP

> Prefer to just chat? [VIBE_TUTORIAL.md](VIBE_TUTORIAL.md) covers the same ground in
> plain-language prompts, without the queries and tool calls.

The [`playground/`](../playground/) demos are Java programs. Each one starts a CQELS engine,
registers a query, pushes a few readings from the EV-fleet world and prints what comes out.
This module's MCP server gives Claude the same engine with the same fleet world already loaded.
So you can run the same use cases by asking Claude, change them as you go, and watch the
results come back, without writing Java.

This tutorial sets the server up in Claude Code or Claude Desktop, then walks through ten use
cases. Each one gives:

- the playground demo it mirrors;
- a prompt to type;
- the tool calls Claude makes;
- the result.

Every result below was measured against `cqels-mcp-server.jar` built from this repository at
`2.0.0-alpha.24`. Claude may name things differently from the calls shown here; the shape of the
calls and the results are what matter.

## 1. Set up

You need JDK 17+ and Maven 3.8+, plus Claude Code or Claude Desktop.

Build the jar and run the smoke test, which drives one scripted session and checks the answers:

```bash
cd mcp-server
mvn -q package
scripts/smoke.sh
```

The smoke test ends with `SMOKE OK`.

### Claude Code

From `mcp-server/`, register the jar under the name `cqels-fleet`:

```bash
claude mcp add cqels-fleet -- java -jar "$PWD/target/cqels-mcp-server.jar"
```

The default scope is `local`, which keeps the entry for you in this project only. `-s user`
makes it available in every project; `-s project` writes it to a `.mcp.json` file that you can
commit for your team.

Check it:

```bash
claude mcp list
```

It prints `cqels-fleet: … - ✔ Connected`. In a session, `/mcp` lists it with its tools. Claude
sees the tools as `mcp__cqels-fleet__query`, `mcp__cqels-fleet__push_stream_events` and so on,
and asks before each call. To stop the prompts for this server, add `"mcp__cqels-fleet"` to
`permissions.allow` in `.claude/settings.json`.

A session loads MCP servers when it starts, so a session that was already open does not see a
server added later. Start a new session, or reconnect the server from `/mcp`.

Each launch starts from a fresh copy of the seeded world and deletes it when the server stops. To
keep what you store from one session to the next, register the server with
`CQELS_FLEET_STORE_DIR` now (§4) rather than later.

### Claude Desktop

Add the server to `claude_desktop_config.json` (on macOS in
`~/Library/Application Support/Claude/`, on Windows in `%APPDATA%\Claude\`), with the absolute
path to the jar:

```json
{
  "mcpServers": {
    "cqels-fleet": {
      "command": "java",
      "args": ["-jar", "/absolute/path/to/CQELS4J/mcp-server/target/cqels-mcp-server.jar"]
    }
  }
}
```

Restart Claude Desktop. If it reports that the server failed to start, give `command` the
absolute path of a JDK 17+ `java` as well. On macOS, `/usr/libexec/java_home -v 17` prints the
JDK's home; `java` is in its `bin/`.

### First prompt

> Which vehicles are in the cqels-fleet world, with their drivers and service routes?

Claude runs a SPARQL `query` over the seeded graph:

```sparql
PREFIX fleet: <https://covesa.global/fleet#>
PREFIX svc:   <https://covesa.global/service#>
SELECT ?vehicle ?driver ?route WHERE {
  ?vehicle fleet:assignedDriver ?d . ?d fleet:name ?driver .
  OPTIONAL { ?vehicle svc:route ?route }
} ORDER BY ?vehicle
```

| vehicle | driver | route |
|---|---|---|
| `…/vehicle/EV-3K8` | Bob | Route-D |
| `…/vehicle/EV-7Q2` | Alice | Route-D |
| `…/vehicle/EV-9TZ` | Carol | Route-B |

The seed is 43 triples, the same static world the demos load from
[`Fleet.java`](../playground/src/main/java/org/cqels/playground/Fleet.java):

- three vehicles, each with a driver, a depot, a route and a next-duty battery reserve (35, 50 and
  20 %);
- two charging stations;
- three geofenced zones with speed limits: depot, school and highway;
- a traffic sensor;
- the units of the speed and battery signals.

Ask *"Show me every triple in the seed"* to see all of it.

## 2. How a demo becomes tool calls

A demo and an MCP session take the same four steps:

| Step | In a playground demo | Over MCP |
|---|---|---|
| Open a stream | `engine.createStream("Telemetry")` | `create_stream` |
| Register the query | `engine.registerCqelsQuery(query, listener)` | `register_stream_query` (returns a `queryId`) |
| Push readings | `Fleet.pushObservation(...)` | `push_stream_events` |
| See the results | the listener prints each row | `recall_memory` with the `queryId` drains the buffered rows |

Claude knows these steps from the server's own instructions, so a prompt only has to say what to
watch and what to send. Three habits give the same answers as the demos:

- **Register before you push.** A query registered later still replays the stream's recent
  history, but a CEP query does not, so a CEP query registered after its events matches nothing.
- **Give every reading an event time**, for example *"one second apart from 09:00:00Z"*. Windows
  and sequences follow event time; without one, the server uses its own clock. The examples
  below all happened on 2026-12-06 in UTC, so a time like 09:05:01 means 2026-12-06T09:05:01Z.
  Tell Claude the date too, or it picks one, and timestamps in the results then differ from the
  ones shown here.
- **Keep draining until the results stop coming.** A push returns as soon as the server accepts
  it, and the results follow over the next moments. Each drain returns only the rows that have
  arrived since the previous one, so a drain sent straight after a push can return `[]`, or only
  part of the answer. Rule programs (§3.8) take longest. Collect the rows of every drain, and
  drain again until a drain a second or two later brings nothing new. Claude usually does this;
  if it stops early, ask it to drain again.
- **Send numbers as typed literals.** A number pushed through the `facts` form is a string, and
  `FILTER(?soc < 20)` silently drops it. Claude usually sends a typed value through the `nquads`
  form, `"18.5"^^xsd:decimal`; if a numeric filter returns nothing, ask it to.

Each observation below is one RDF Message, which the window never splits:

```
<https://example.org/fleet/obs/2> <http://www.w3.org/ns/sosa/observedProperty> <https://covesa.global/vss#Powertrain.TractionBattery.StateOfCharge.Current> .
<https://example.org/fleet/obs/2> <http://www.w3.org/ns/sosa/hasFeatureOfInterest> <https://example.org/fleet/vehicle/EV-3K8> .
<https://example.org/fleet/obs/2> <http://www.w3.org/ns/sosa/hasSimpleResult> "18.5"^^<http://www.w3.org/2001/XMLSchema#decimal> .
```

All queries below use these prefixes:

```sparql
PREFIX sosa:  <http://www.w3.org/ns/sosa/>
PREFIX vss:   <https://covesa.global/vss#>
PREFIX fleet: <https://covesa.global/fleet#>
PREFIX svc:   <https://covesa.global/service#>
PREFIX ex:    <https://example.org/fleet/>
PREFIX vsso:  <https://github.com/w3c/vsso-core#>
```

## 3. The use cases

### 3.1 Low-battery alert

Mirrors [`HelloCqels`](../playground/src/main/java/org/cqels/playground/basics/HelloCqels.java).

> Create a telemetry stream and watch it for battery state-of-charge below 20 %. Then send these
> SoC readings one second apart from 09:00:00Z: EV-7Q2 64, EV-3K8 18.5, EV-9TZ 41, EV-7Q2 12,
> EV-3K8 27.5. Which vehicles alerted?

Claude calls `create_stream`, then `register_stream_query` with:

```sparql
SELECT ?vehicle ?soc FROM STREAM telemetry [NOW]
WHERE {
  STREAM telemetry {
    ?obs sosa:observedProperty vss:Powertrain.TractionBattery.StateOfCharge.Current .
    ?obs sosa:hasFeatureOfInterest ?vehicle .
    ?obs sosa:hasSimpleResult ?soc
  }
  FILTER(?soc < 20)
}
```

Then it calls `push_stream_events` with the five readings, and `recall_memory` to drain:

```json
[
  {"soc": 18.5, "vehicle": "https://example.org/fleet/vehicle/EV-3K8"},
  {"soc": 12.0, "vehicle": "https://example.org/fleet/vehicle/EV-7Q2"}
]
```

These are the same two alerts the demo prints.

### 3.2 Enrich each reading with its driver and route

Mirrors [`StreamStaticJoin`](../playground/src/main/java/org/cqels/playground/basics/StreamStaticJoin.java).
Patterns outside the `STREAM` block read the seeded graph.

> Watch telemetry speed readings and join each one to the vehicle's driver name and route. Send
> speeds 52 for EV-7Q2, 64 for EV-3K8 and 48 for EV-9TZ.

```sparql
SELECT ?vehicle ?kmh ?driver ?route FROM STREAM telemetry [NOW]
WHERE {
  STREAM telemetry {
    ?obs sosa:observedProperty vss:Speed .
    ?obs sosa:hasFeatureOfInterest ?vehicle .
    ?obs sosa:hasSimpleResult ?kmh
  }
  ?vehicle fleet:assignedDriver ?d . ?d fleet:name ?driver .
  ?vehicle svc:route ?route
}
```

| vehicle | kmh | driver | route |
|---|---|---|---|
| EV-7Q2 | 52.0 | Alice | Route-D |
| EV-3K8 | 64.0 | Bob | Route-D |
| EV-9TZ | 48.0 | Carol | Route-B |

### 3.3 Per-vehicle speed over a window

Mirrors [`WindowedAggregation`](../playground/src/main/java/org/cqels/playground/windows/WindowedAggregation.java)
(rolling) and [`SlidingWindowTrends`](../playground/src/main/java/org/cqels/playground/windows/SlidingWindowTrends.java)
(once per window). This step shows the difference between the two.

> On a new stream "speeds", register two queries for per-vehicle average speed, peak speed and
> reading count: one over a rolling 10-second window, one over tumbling 10-second windows. Then
> send EV-7Q2 52 at 09:00:00, EV-3K8 64 at :01, EV-7Q2 58 at :03, EV-3K8 71 at :04, EV-7Q2 61 at
> :06, EV-3K8 69 at :08, and drain both.

Both queries have the same body and differ only in the window:

```sparql
SELECT ?vehicle (AVG(?v) AS ?avgKmh) (MAX(?v) AS ?peakKmh) (COUNT(*) AS ?n)
FROM STREAM speeds [RANGE 10s]          # the tumbling one: [SLIDE 10s STEP 10s]
WHERE {
  STREAM speeds {
    ?obs sosa:observedProperty vss:Speed .
    ?obs sosa:hasFeatureOfInterest ?vehicle .
    ?obs sosa:hasSimpleResult ?v
  }
} GROUP BY ?vehicle
```

**The rolling window** re-reports every vehicle's current row on each arrival: 11 rows for 6
readings. The last two are the answer:

```json
{"avgKmh": 57.0, "peakKmh": 61.0, "n": 3, "vehicle": "…/EV-7Q2"},
{"avgKmh": 68.0, "peakKmh": 71.0, "n": 3, "vehicle": "…/EV-3K8"}
```

**The tumbling window** has nothing to report yet: `[]`. It reports once per window, when event
time passes the window's end.

> Send EV-7Q2 40 at 09:00:11 and drain the tumbling query again.

```json
[
  {"avgKmh": 57.0, "peakKmh": 61.0, "n": 3, "vehicle": "…/EV-7Q2"},
  {"avgKmh": 68.0, "peakKmh": 71.0, "n": 3, "vehicle": "…/EV-3K8"}
]
```

One row per vehicle for the window that started at 09:00:00. The rolling query, drained after
the same push, has moved on, and EV-7Q2's window now holds 58, 61 and 40 (`avgKmh` 53.0). The
playground README's "Reading the output" note explains why some query shapes repeat rows.

### 3.4 Road rage: a CEP sequence

Mirrors [`ComplexEventPattern`](../playground/src/main/java/org/cqels/playground/cep/ComplexEventPattern.java).

> Register a CEP query on a stream "events": a SpeedDropEvent followed by a SpeedSpikeEvent
> within 30 seconds. Then push a spike at 2026-12-06T09:05:00Z, a drop at 09:05:01 and a spike at
> 09:05:02.

Claude registers with `cep: true` **before** pushing:

```sparql
SELECT ?e1 ?e2 FROM STREAM events [RANGE 30s]
WHERE {
  ?e1 fleet:event fleet:SpeedDropEvent .
  ?e2 fleet:event fleet:SpeedSpikeEvent .
  FILTER(SEQ(?e1 ; ?e2))
}
```

Each event is one triple, such as `ex:event/2 fleet:event fleet:SpeedDropEvent`, pushed with
`objectType: "uri"`. One match comes back. The first spike has no drop before it, so it is not
part of a match:

```json
[{"e1": "…/event/2", "e2": "…/event/3", "@match": {"start": 1796547901000, "end": 1796547902000}}]
```

`@match` gives the match's first and last event times in epoch milliseconds. Ask for
`matchDetail` to get every event in the match.

### 3.5 Cypher over the stream

Mirrors [`CypherGraphQuery`](../playground/src/main/java/org/cqels/playground/basics/CypherGraphQuery.java).

> Register a Cypher query on telemetry that returns every Observation node, then send two speed
> observations typed as sosa:Observation.

```
FROM STREAM telemetry [NOW] MATCH (o:Observation) RETURN o
```

Claude registers it with `language: "cypher"`. `rdf:type` becomes the node label, and each
property comes back as a column:

```json
{"o": "…/obs/50", "o.type": "http://www.w3.org/ns/sosa/Observation", "o.observedProperty": "…vss#Speed",
 "o.hasFeatureOfInterest": "…/EV-7Q2", "o.hasSimpleResult": 55.0}
```

### 3.6 Geofencing

Mirrors [`GeoSpatialFilter`](../playground/src/main/java/org/cqels/playground/geo/GeoSpatialFilter.java),
but tests against all three zones in the seed instead of one fence pushed with the readings.

> Watch telemetry location readings and report which seeded zone each vehicle is in. Send EV-7Q2
> at POINT(2 2), EV-9TZ at POINT(20 20) and EV-3K8 at POINT(45 1).

```sparql
PREFIX geof: <http://www.opengis.net/def/function/geosparql/>
SELECT ?vehicle ?zone FROM STREAM telemetry [NOW]
WHERE {
  STREAM telemetry {
    ?obs sosa:observedProperty vss:CurrentLocation .
    ?obs sosa:hasFeatureOfInterest ?vehicle .
    ?obs sosa:hasSimpleResult ?loc
  }
  ?zone ex:area ?area .
  FILTER(geof:sfWithin(?loc, ?area))
}
```

The locations are `geo:wktLiteral` values. WKT is "longitude latitude" in degrees.

| vehicle | zone |
|---|---|
| EV-7Q2 | `zone#depot` |
| EV-7Q2 | `zone#school` (it shares the depot's polygon) |
| EV-3K8 | `zone#highway` |

EV-9TZ, at POINT(20 20), is in no zone.

### 3.7 A standing SHACL invariant

Mirrors [`ShaclValidation`](../playground/src/main/java/org/cqels/playground/reasoning/ShaclValidation.java).

> Watch the telemetry stream with a SHACL invariant: every sosa:Observation must have a
> hasSimpleResult. Then push one observation with a result and one without.

Claude calls `watch_invariant` with the demo's shapes:

```turtle
@prefix sh:   <http://www.w3.org/ns/shacl#> .
@prefix sosa: <http://www.w3.org/ns/sosa/> .
@prefix ex:   <https://example.org/fleet/> .
ex:ObservationShape a sh:NodeShape ; sh:targetClass sosa:Observation ; sh:property ex:resultShape .
ex:resultShape a sh:PropertyShape ; sh:path sosa:hasSimpleResult ; sh:minCount 1 .
```

The returned `queryId` is prefixed `wi-`. Only the second observation breaks the invariant:

```json
{"source": "watch_invariant", "conforms": false,
 "violations": [{"shape": "iri(\"…/ObservationShape\")", "focusNode": "iri(\"…/obs/2\")",
                 "constraint": "min_count", "detail": "iri(\"…/resultShape\")"}]}
```

Pass `reportConforming: true` to also get a row for each observation that conforms.

### 3.8 Mission preservation with ASP

Mirrors [`MissionPreservationAsp`](../playground/src/main/java/org/cqels/playground/reasoning/MissionPreservationAsp.java).
A vehicle whose charge falls below its next-duty reserve needs charge, but its mission is at
risk only if it is **not** plugged in. This is negation as failure.

> On a stream "mission", register this ASP program twice, once reporting needs_charge and once
> mission_at_risk, each with one argument "vehicle". Then push: EV-7Q2's reserve "035",
> EV-3K8's reserve "050", EV-3K8 chargingAt the depot-north station, and SoC observations
> EV-7Q2 "062", EV-3K8 "042", EV-7Q2 "028".

```prolog
soc(O, V, S) :- rdf(O, iri("http://www.w3.org/ns/sosa/hasFeatureOfInterest"), V),
                rdf(O, iri("http://www.w3.org/ns/sosa/hasSimpleResult"), S),
                rdf(O, iri("http://www.w3.org/ns/sosa/observedProperty"),
                       iri("https://covesa.global/vss#Powertrain.TractionBattery.StateOfCharge.Current")).
reserve(V, N) :- rdf(V, iri("https://covesa.global/service#nextDutyReserve"), N).
charging(V) :- rdf(V, iri("https://covesa.global/charging#chargingAt"), St).
needs_charge(V) :- soc(O, V, S), reserve(V, N), S < N.
mission_at_risk(V) :- needs_charge(V), not charging(V).
```

Claude calls `register_rules` twice. Each `queryId` is prefixed `rl-`.

Two details come from the demo:

- **The rules read only the stream.** The reserves and the charging fact are pushed, because
  rules cannot match the seeded graph (#58).
- **The percentages are zero-padded strings.** The ASP solver compares the two literals as terms,
  and padding to three digits makes that string order match numeric order.

| Query | Rows |
|---|---|
| `rl-needs-charge` | EV-3K8 (42 < 50), then EV-7Q2 (28 < 35) |
| `rl-at-risk` | EV-7Q2 only: EV-3K8 needs charge, but it is charging |

These are the same derivations the demo prints. Each push starts a solve, and the rows arrive
over a second or two, one drain at a time. A first drain can be empty or hold EV-3K8 alone, so
drain until both rows are in (§2).

### 3.9 RDFS reasoning

Mirrors [`RdfsReasoning`](../playground/src/main/java/org/cqels/playground/reasoning/RdfsReasoning.java).

> Store the schema fact "ex:DepotVehicle is a subclass of vsso:Vehicle" in the schema graph and
> "EV-5XR is a DepotVehicle" as a fact. Turn on RDFS reasoning and list everything that is a
> vsso:Vehicle.

Claude makes these calls:

1. `store_memory` with `graph: "cqels://memory/schema"` for the axiom.
2. `store_memory` for the new vehicle.
3. `register_reasoning` with `profile: "RDFS_FULL"`.
4. `recall_memory` with `entail: true` and the pattern
   `{"predicate": "http://www.w3.org/1999/02/22-rdf-syntax-ns#type", "object": "https://github.com/w3c/vsso-core#Vehicle"}`.

The structured tool arguments take full IRIs. A prefixed name such as `vsso:Vehicle` there is
taken literally, not expanded, so it does not match the seeded vehicles. Prefixes work only
inside query text that declares them.

The recall returns four vehicles: the three seeded ones and EV-5XR, which is a vehicle only by
inference.

A plain SPARQL `query` still returns three, because it reads only asserted triples. The one-shot
`reason` tool returns the inferred statements only: 528 here, mostly RDFS axioms, with EV-5XR's
vehicle membership among them. Pass `includeAsserted: true` to get the asserted ones as well. To
ask about one pattern, use `register_reasoning` and recall with `entail: true`, as above.

### 3.10 Memory, episodes and procedures

These tools have no playground demo; they are the agent-memory side of the server.

| Prompt | Tool | Result |
|---|---|---|
| *"What do you know about routes?"* | `recall_memory` with `text: "Route"` | The three `svc:route` facts, found by text search over the seed. |
| *"Remember that EV-3K8 plugged in at Depot North at 2026-12-06T09:10:02Z."* | `record_event` | `Recorded event at 2026-12-06T09:10:02Z`. `recall_episodes` with `entity` set to EV-3K8 returns it. |
| *"Save a procedure 'vehicle-profile' that returns a vehicle's driver, route and reserve, with the vehicle id as a parameter."* | `save_procedure`, kind `sparql`, body with `{{vehicle}}` | `Saved procedure 'vehicle-profile' (sparql)`. |
| *"Run vehicle-profile for EV-9TZ."* | `run_procedure` with `params: {"vehicle": "EV-9TZ"}` | `{"driver": "Carol", "route": "Route-B", "reserve": "20"}` |

What a run does depends on the procedure's kind:

- **`sparql`** reads a snapshot of the stored graph, as above.
- **`cqelsql` and `cypher`** register a temporary continuous query. It collects the stream's
  recent history and what arrives next, then unregisters itself. It stops at five seconds, at its
  row limit, or once it has rows and half a second passes without a new one, whichever comes
  first. So a run can miss events pushed a second later. To catch every later event, register
  the query with `register_stream_query` instead.
- **`cep`** registers a standing CEP query under the id `proc:<name>`.

## 4. Control the session

| To… | Ask Claude to… | What it uses |
|---|---|---|
| see the registered queries | *"list the registered queries"* | the `cqels://queries` resource, e.g. `{"queries":[{"queryId":"enriched-speed","buffered":0},…]}` |
| see the streams | *"list the streams"* | the `cqels://streams` resource |
| check the engine | *"show the engine status"* | `cqels://engine/status`: version, query count and cap, transport, persistence |
| check a query before registering it | *"validate this query"* | `validate_stream_query` |
| be told when rows arrive | *"register it with notify on"* | `notify: true`; the server sends a resource update for `cqels://queries/{queryId}/results`, and draining still works |
| stop a query | *"forget the low-battery query"* | `forget_stream_query` |
| remove a stream | *"remove the speeds stream"* | `remove_stream`, which fails while a query, invariant or rule program still reads it |

**Start over.** Without `CQELS_FLEET_STORE_DIR`, each launch seeds a fresh store in a temporary
directory, so restarting the server gives you the original 43-triple world. In Claude Code,
reconnect `cqels-fleet` from `/mcp`; in Claude Desktop, restart the app. With
`CQELS_FLEET_STORE_DIR` set, a restart keeps what you stored. To start over then, point it at a
new, empty directory, or delete the directory's contents while the server is stopped.

**Keep what you stored.** Set `CQELS_FLEET_STORE_DIR` and facts and saved procedures survive
restarts. Set it **before** you start storing. The temporary store is deleted when the server
stops, so switching a session over to `CQELS_FLEET_STORE_DIR` later starts from the seed again,
without what you stored or saved before. Back up a store from an earlier version before
`2.0.0-alpha.24` opens it.

In Claude Code, replace the registration from §1. `claude mcp add` refuses a name that already
exists, so remove it first. From `mcp-server/`:

```bash
claude mcp remove cqels-fleet
```

```bash
claude mcp add cqels-fleet -e CQELS_FLEET_STORE_DIR="$HOME/.cqels-fleet" -- java -jar "$PWD/target/cqels-mcp-server.jar"
```

Then reconnect it from `/mcp`. In Claude Desktop, add `"env": {"CQELS_FLEET_STORE_DIR":
"/absolute/path/to/store"}` to the server's entry and restart the app.

Registered stream queries and their window state do not survive a restart; register them again.

## 5. Run the Java demos themselves

Claude Code can also run the demos, with no MCP involved. This is the quickest way to compare a
demo with the MCP version of it:

> Run the HelloCqels demo in playground/ and show me its output.

Claude runs the demo with Maven, from `playground/`:

```bash
mvn -q compile exec:java -Dexec.mainClass=org.cqels.playground.basics.HelloCqels
```

The [playground README](../playground/README.md#build--run) lists every demo's command. The
expected output of each demo is in
[`playground/src/test/resources/expected-output/`](../playground/src/test/resources/expected-output/),
and `DemoOutputTest` checks it.

## 6. What does not carry over

Some demos use Java APIs that the MCP tools do not expose:

- **Continuous `CONSTRUCT`** (`NanopublicationMessages`). `register_stream_query` refuses it:
  "A CONSTRUCT query returns RDF graphs, not rows".
- **Extension functions** (`ChargerRangeFilter`). The jar does not include
  `cqels-functions-ext`, so `BIND(<urn:cqels:fn:haversine>(…) AS ?km)` leaves `?km` unbound,
  with no error.
- **RETE rules and truth maintenance** (`SkosConceptRollup`, `BoundedTransitiveClosure`,
  `RetractableInference`). Over MCP, reasoning is `reason` / `register_reasoning` with the RDFS
  and OWL profiles, and `register_rules` / `solve` with ASP.
- **Message logs in other formats** (`MessageLogReplay`, `MessageStreamOverSse`).
  `push_stream_events` takes N-Quads RDF Messages or `facts`, not Turtle, TriG, JSON-LD or SSE.

## 7. Troubleshooting

| Symptom | Cause and fix |
|---|---|
| A numeric `FILTER` returns nothing | The number was pushed as a string. Push it as a typed literal through `nquads` (§2). |
| A CEP query returns `[]` | It was registered after the events; a CEP query gets no replay. Register first, then push. |
| A `[SLIDE … STEP …]` query returns `[]` | No window has closed yet. Push a reading whose event time is past the window's end (§3.3). |
| The same row appears many times | The query is rolling, and re-reports on each arrival. Read the last rows, or use a tumbling window (§3.3). |
| A registration is refused | The message names the shape it refuses and how to rewrite it. Ask Claude to rewrite the query rather than retry it. |
| The server stops answering after a rebuild, with no error in its log | The rebuild rewrote the jar it was running from. See the note below, then reconnect. |
| Claude does not see the server | The session started before the server was added. Start a new session, or reconnect from `/mcp`. |

**Rebuilding under a running server.** A running server keeps reading classes from its jar.
A rebuild that compiles anything first writes `target/cqels-mcp-server.jar` in place, and only
then replaces it with the full jar. `cp new.jar installed.jar` also overwrites in place. Either
way, a server running from that file can stop answering without logging an error, and Claude
waits until its tool timeout. Reconnect the server after every rebuild.

Renaming a new jar over the old one is not safe either. The running server can read resource
files from the new jar while still using the old classes. To keep a server running across a
rebuild, install each build under its own file name, such as `cqels-mcp-server-2026-12-07.jar`.
Register the new name, then reconnect when you are ready. The running server's file is never
touched.

For example, from `mcp-server/` after a build:

```bash
mkdir -p ~/.local/share/cqels-mcp && cp target/cqels-mcp-server.jar ~/.local/share/cqels-mcp/cqels-mcp-server-2026-12-07.jar
```

```bash
claude mcp remove cqels-fleet
```

```bash
claude mcp add cqels-fleet -- java -jar ~/.local/share/cqels-mcp/cqels-mcp-server-2026-12-07.jar
```

`claude mcp remove` drops the whole entry, including its environment and scope. If you
registered the server with `CQELS_FLEET_STORE_DIR` (§4) or with `-s user` / `-s project`, check
the entry first with `claude mcp get cqels-fleet`. Pass the same options again, or the new entry
quietly falls back to a temporary store:

```bash
claude mcp add cqels-fleet -e CQELS_FLEET_STORE_DIR="$HOME/.cqels-fleet" -- java -jar ~/.local/share/cqels-mcp/cqels-mcp-server-2026-12-07.jar
```

For the full tool list, the remote (HTTP) setup and other MCP clients, see
[README.md](README.md). For the query language, ask Claude to read the server's
`cqels://docs/cqelsql` and `cqels://docs/cep` resources, or see
[CQELS-QL_SPEC.md](../CQELS-QL_SPEC.md).
