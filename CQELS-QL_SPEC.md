# CQELS-QL Language Specification

**Applies to:** CQELS `2.0.0-alpha.24` · **Based on:** SPARQL 1.1, extended with RSP-QL / C-SPARQL / LARS streaming constructs.

CQELS-QL (*Continuous Query Evaluation over Linked Streams — Query Language*) is **SPARQL 1.1 plus
streaming**. If you know SPARQL, you already know most of it: `SELECT`, `FILTER`, `BIND`, `OPTIONAL`,
`UNION`, aggregates and `GROUP BY` / `HAVING` behave as in SPARQL 1.1. (`ORDER BY` / `LIMIT` are
supported with a streaming caveat, `MINUS` is not yet executed — registration rejects it with a
hint to use `FILTER NOT EXISTS` — property paths run on one route only, and a few SPARQL 1.1
built-ins are not yet evaluated; see [§9](#9-standard-sparql-features-supported-as-is) for the full
list.)

This document focuses on **what CQELS-QL adds on top of SPARQL** — the constructs you won't find in a
plain triple store. The standard SPARQL surface is summarized briefly in
[§9](#9-standard-sparql-features-supported-as-is); everything before it is the streaming extension.

> Runnable, verified counterparts to most constructs below live in [`playground/`](playground/).

---

## What CQELS-QL adds over SPARQL — at a glance

| Extension | Construct | Section |
|-----------|-----------|---------|
| Continuous registration | `REGISTER QUERY <name> AS …` | [§1](#1-continuous-query-registration) |
| Stream sources | `FROM STREAM <name> [<window>]` | [§2](#2-stream-sources) |
| Backward windows | `[NOW]`, `[RANGE Ns]`, `[RANGE Ns STEP Ms]`, `[SLIDE Ns STEP Ms]`, `[TRIPLES N]` | [§3](#3-window-specifications) |
| Directional (LARS) windows | `[PAST Ns]`, `[FUTURE Ns]`, `[RANGE Ns FUTURE Ms]`, `… EMIT …`, `… LATENESS …` | [§3.2](#32-directional-lars-windows) |
| Stream graph patterns | `STREAM <name> { … }`, implicit binding | [§4](#4-stream-graph-patterns) |
| Named windows (RSP-QL) | `FROM NAMED WINDOW :w ON <s> […]` + `WINDOW :w { … }` | [§5](#5-named-windows-rsp-ql) |
| Stream–static composition | `FROM [STATIC] <iri> [WITH DEPTH n] [CACHE d]` (lookup join) | [§6](#6-streamstatic-composition) |
| Complex Event Processing | `FILTER(SEQ(?a ; ?b ; …))` with quantifiers & negation | [§7](#7-complex-event-processing-cep) |
| Stream output operators | `SELECT Istream(?a ?b)` (IStream; RStream / DStream have no syntax) | [§8](#8-stream-output-operators-rsp-ql) |
| Extension functions (§17.6) | `PREFIX cqfn: <urn:cqels:fn:> … FILTER(cqfn:haversine(…) <= 5.0)` | [§9](#9-standard-sparql-features-supported-as-is) |
| GeoSPARQL functions | `FILTER(geof:distance(?a, ?b, uom:metre) <= 25)`, `geof:sfWithin(?g, "POLYGON(…)"^^geo:wktLiteral)` | [§9](#geosparql-cqels-geo) |

CQELS-QL also has a property-graph dialect, **CypherQL** ([§10](#10-cypherql-property-graph-dialect)).

---

## Query structure

```
[PREFIX declarations]
REGISTER QUERY <name> AS
SELECT <projection>
FROM STREAM <name> [<window>]                       -- stream source (classic mode)
FROM NAMED WINDOW :w ON <stream> [<window>]          -- named window (RSP-QL mode; mutually exclusive)
FROM [STATIC] <graph-iri> [WITH DEPTH n] [CACHE d]   -- background knowledge (optional)
WHERE {
  STREAM <name> { <triple patterns> }                -- classic mode
  WINDOW :w   { <triple patterns> }                  -- named-window mode
  <static triple patterns>                           -- matched against the background graph
  [OPTIONAL { … }] [{ … } UNION { … }] [MINUS { … }]   -- MINUS parses but is rejected at registration (use FILTER NOT EXISTS)
  [FILTER(<expr>)] [FILTER NOT EXISTS { … }] [BIND(<expr> AS ?v)]
  [FILTER(SEQ(?a ; ?b ; …))]                         -- CEP sequence (see §7)
}
[GROUP BY <vars>] [HAVING(<expr>)] [ORDER BY <conds>] [LIMIT <n>]
```

**Result shape.** A registered query emits a continuous result stream. CQELS-QL `SELECT` and CypherQL
queries deliver each solution as a row of variable bindings (variable → value); since
`2.0.0-alpha.23` a CQELS-QL `CONSTRUCT`, registered with `registerConstructQuery`, delivers each
solution's filled template as one `GraphStreamElement` (an RDF Message) carrying the arrival's event
time. As in SPARQL, a template triple with an unbound variable is left out, and a solution whose
template comes out empty emits no message: measured on `2.0.0-alpha.24`, a template over a variable
the `WHERE` never binds emitted nothing while the same query as `SELECT` returned its two rows; CEP queries deliver a matched event sequence. Results are delivered to a listener as the engine evaluates the stream (see
[`GETTING_STARTED.md`](GETTING_STARTED.md)).

---

## 1. Continuous query registration

Unlike a one-shot SPARQL query, a CQELS-QL query is **registered** and runs continuously until
unregistered:

```sparql
PREFIX ex: <http://example.org/>
REGISTER QUERY HighTemperature AS
SELECT ?sensor ?temp
FROM STREAM Sensors [NOW]
WHERE { STREAM Sensors { ?sensor ex:temperature ?temp . } FILTER(?temp > 30) }
```

The name identifies the query for lifecycle management (it can be unregistered later).

---

## 2. Stream sources

`FROM STREAM` declares a named RDF stream and the window applied to it:

```sparql
FROM STREAM SensorData [NOW]
FROM STREAM Events     [RANGE 10s]
FROM STREAM Events     [RANGE 1h STEP 5m]
FROM STREAM Trades     [SLIDE 30s STEP 10s]
FROM STREAM DataStream [TRIPLES 100]
```

A stream carries timestamped RDF statements. The window decides which statements are *visible* to the
WHERE clause at each evaluation.

---

## 3. Window specifications

A window appears in square brackets after a stream name. **Time units:** `ms` (milliseconds, since
`2.0.0-alpha.22`), `s` (seconds), `m` (minutes), `h` (hours), `d` (days).

### 3.1 Backward windows

| Window | Syntax | Meaning |
|--------|--------|---------|
| Instantaneous | `[NOW]` | Only the current element; no buffering. Evaluated once per arriving element (one `push`, which may carry several statements). Since `2.0.0-alpha.21` it emits every solution the element yields; earlier alphas emitted only the first. |
| Time window | `[RANGE 10s]` | The last N seconds of elements, by event time. An aggregate over it reports either epoch-aligned **tumbling** buckets or a **rolling** window on every arrival, depending on the query's shape — see the measured cases under §9 *Aggregates*. |
| Sliding time | `[RANGE 10s STEP 5s]` | N-second window advancing every M seconds (overlapping). Since `2.0.0-alpha.23` an aggregate over it reports one row per `STEP`-aligned window when that window closes, as `EMIT ON_CLOSE` does; `EMIT ON_UPDATE` keeps the per-arrival report of earlier alphas. A query without an aggregate is evaluated on each arrival whatever the `STEP`. Measured on `2.0.0-alpha.24` with `COUNT(*)` over elements at 100, 1500, 3500 and 9000 ms under `[SLIDE 3s STEP 1s]`: 1 when 1500 arrives, 2 and 2 when 3500 arrives, and 2, 1, 1 when 9000 arrives; with `EMIT ON_UPDATE`, 1, 2, 2, 1. |
| Sliding time (alt) | `[SLIDE 30s STEP 10s]` | Equivalent sliding-window spelling. |
| Count-based | `[TRIPLES 100]` | The most recent N elements (pushes), regardless of time — despite the name, an element of several statements counts once. |

### 3.2 Directional (LARS) windows

CQELS-QL implements **LARS-style directional windows** that look *forward* from an evaluation anchor, not
just backward — useful for "did Y happen within N seconds *after* X" reasoning. These are a distinctive
CQELS extension.

| Syntax | Meaning |
|--------|---------|
| `[PAST Ns]` | Backward extent of N seconds (explicit form of `[RANGE Ns]`). |
| `[FUTURE Ns]` | Forward extent of N seconds after the anchor. |
| `[RANGE Ns FUTURE Ms]` | Combined backward N + forward M extent around the anchor. |
| `[PAST Ns FUTURE Ms]` | Same, with explicit backward keyword. |
| `[TRIPLES PAST n FUTURE m]` | Count-based directional extents. **Parses but is not yet executable** — registration fails loud; use the time-based directional forms. |

Directional windows accept an optional **emission policy** and **lateness budget** (the lateness
budget is not directional-only — see below):

```sparql
FROM STREAM VehicleSignals [FUTURE 20s STEP 1s EMIT ON_CLOSE LATENESS 2s]
```

| Clause | Values | Meaning |
|--------|--------|---------|
| `STEP Ms` | duration | Advance the anchor every M (overlapping evaluations). |
| `EMIT <policy>` | `ON_UPDATE` \| `ON_CLOSE` \| `EARLY_AND_FINAL` | When results are emitted: on each update, only when the window closes, or both an early estimate and a final result. |
| `LATENESS d` | duration | Watermark out-of-orderness budget — hold window closure back so events up to `d` late still land in their window. |

**Semantics.** A forward-looking window can only be *complete* once enough time has passed, so directional
windows produce **exact, delayed** results at window close: with the default or `ON_CLOSE` policy, one
result per anchor, or one row per group per anchor under `GROUP BY` (`ON_UPDATE` emits on each update
instead, and `EARLY_AND_FINAL` adds early rows before the final ones; both are refused on shapes that
have no incremental path, such as an aggregate over two stream patterns). `LATENESS` trades latency for tolerance of out-of-order arrivals.
The `EMIT` policy governs emission for **windowed aggregation** queries; complex-event (`SEQ`) matching
over a directional window instead emits, at each anchor's window close, every match found in that
window, so one anchor can give several matches (see [§7](#7-complex-event-processing-cep)).

> **`LATENESS` on backward windows.** `LATENESS d` is also accepted on the backward `[RANGE …]` and
> `[SLIDE …]` forms; under `[TRIPLES n]` or `[NOW]` it is a syntax error. It is honoured on:
>
> - a single-stream aggregate of one `COUNT`/`SUM`/`AVG`/`MIN`/`MAX` over one stream triple pattern
>   (optional `GROUP BY`) under `[RANGE …]` or `[SLIDE … STEP …]` without `EMIT ON_UPDATE`, whose
>   route holds its own watermark back by `d` — e.g. `FROM STREAM Sensors [RANGE 10s LATENESS 2s]`;
> - since `2.0.0-alpha.22`, a multi-stream join over `[RANGE]` or `[SLIDE]` windows;
> - since `2.0.0-alpha.23`, every other single-stream `[RANGE]` or `[SLIDE]` query that does not use
>   `FILTER(SEQ(...))`: a plain windowed `SELECT`, a join of several stream patterns, a static graph
>   pattern, an aggregate under `EMIT ON_UPDATE` or one the incremental route does not fold. These
>   run behind an event-time reorder stage. Before `2.0.0-alpha.23` each was refused at registration.
>
> Write `m` for the largest event time the stream has shown. Under `LATENESS d` an element at or
> below `m − d − 1` is dropped and counted by `lateDropCount`. The reorder stage passes the others to
> the query in event-time order, once event time has moved `d + 1` ms past them (a later element or
> `advanceTo`), so their rows arrive that much later. `LATENESS 0s` holds nothing back: measured on
> `2.0.0-alpha.24`, `[RANGE 2s LATENESS 0s]` emitted an element's row as soon as it was pushed,
> where `LATENESS 1ms` waited for `advanceTo(2)`. Measured on `2.0.0-alpha.24` under
> `[RANGE 2s LATENESS 1s]`: a plain `SELECT` emitted the row of an element at 0 only at
> `advanceTo(1001)`; elements pushed at 1500 and then 1200 were emitted as 1200, 1500 when an element
> at 3000 arrived; an element at 1000 pushed after that was dropped. Since `2.0.0-alpha.23` the
> incremental aggregate drops by the same rule even while the element's window is still open: `SUM`
> under `[RANGE 2s LATENESS 1s]` over 10 @0, 30 @1500, 5 @100 and 40 @4500 reports 40 and 40,
> dropping 5 @100; before `2.0.0-alpha.23` it reported 45 and 40.
>
> `LATENESS` still **fails loud** at registration on a query that uses `FILTER(SEQ(...))` over a
> non-directional window, measured on `2.0.0-alpha.24` through both `registerCqelsQuery` and
> `registerCepQuery`.
>
> **`EMIT` on backward windows.** Since `2.0.0-alpha.22`, `EMIT ON_CLOSE` or `EMIT ON_UPDATE` on a
> `[RANGE]`, `[SLIDE]` or `[TRIPLES]` window can state the emission model of an aggregate over one
> stream. Measured on `2.0.0-alpha.24` with one `COUNT` over one stream pattern:
> `[RANGE 3s EMIT ON_UPDATE]` reports on every arrival, and `[RANGE 3s EMIT ON_CLOSE]` once per
> closed bucket (see §9 *Aggregates*). `EMIT ON_CLOSE` also reports once per closed window on a
> two-pattern `STREAM` block and beside a static graph pattern, measured under `[RANGE 3s]`,
> `[TRIPLES 3]` and `[SLIDE 3s STEP 1s]`, where it accepts `HAVING` and a second aggregate. Over
> **one** stream triple pattern, one `COUNT` / `SUM` / `AVG` / `MIN` / `MAX` with optional
> `GROUP BY`, `FILTER` and `BIND` runs on the incremental aggregate route. Since `2.0.0-alpha.23`
> `HAVING` filters each closed window's groups there, and a second aggregate is evaluated once per
> closed window on the windowed join; before, both were refused. Measured on `2.0.0-alpha.24` over
> 1 @100, 2 @1500, 3 @3500 and 4 @7000: `SUM(?v)` with `HAVING (SUM(?v) > 2)` reports 3 and 3 under
> `[RANGE 3s EMIT ON_CLOSE]` and 6 under `[TRIPLES 3 EMIT ON_CLOSE]`; `COUNT(*)` with `SUM(?v)`
> reports 2/3 and 1/3, and 3/6. An aggregate on a backward window that states no `EMIT` logs one
> warning naming the model its window keyword chose. `EMIT` on a non-aggregate or multi-stream
> query is refused at registration, as are `EMIT EARLY_AND_FINAL` on a backward window and `EMIT`
> under `[NOW]`.
>
> **Default.** Without `LATENESS`, allowed lateness is 0, and what happens to an element older than
> one already seen depends on the route. Measured on `2.0.0-alpha.24` with `COUNT(*)` over
> elements at 2800, 2900 and then 2850 ms: the on-close aggregates — `[RANGE 3s]`,
> `[RANGE 3s EMIT ON_CLOSE]` and, since `2.0.0-alpha.23`, `[SLIDE 3s STEP 1s]` — drop the late
> element **silently** and report 2 (the `SLIDE` form once for each of the three windows that hold
> the elements). The per-arrival forms (`[RANGE 3s EMIT ON_UPDATE]`,
> `[SLIDE 3s STEP 1s EMIT ON_UPDATE]`) count it and report 3. Before `2.0.0-alpha.23` a
> `[SLIDE 3s STEP 1s]` aggregate without `EMIT` was per-arrival and reported 3.
> Non-aggregate queries over one stream keep a late element as well: measured under `[RANGE 3s]`,
> a plain `SELECT` and a two-pattern join within one stream both emit the late element's row. A
> join across **two streams** drops a late element. Measured under `[RANGE 3s]`, with stream A
> at 1000 and 4000 ms and stream B at 2600 and 4100 ms, an A element at 2500 ms was dropped.
> With `[RANGE 3s LATENESS 2s]` on both streams, the same element joins. `[NOW]` and `[TRIPLES n]`
> use no watermark, so lateness does not apply. If late data matters, say so in the window spec.
>
> **Counting dropped elements.** Since `2.0.0-alpha.22`, `CQELSEngine.lateDropCount(queryId)`
> returns an `OptionalLong` with the number of elements the query dropped as late. Measured on
> `2.0.0-alpha.24`, it reports 1 for the on-close aggregates above (`[RANGE 3s]` and
> `[SLIDE 3s STEP 1s]`) and the two-stream join, 1 for the reorder stage's drop in the `LATENESS`
> example, and 0 for the routes that keep the element.
>
> **Closing a window when the stream goes quiet.** An event-time window closes when the stream's
> event time passes its end, which normally happens only when a newer element arrives.
> Since `2.0.0-alpha.22`, `DataStream.advanceTo(long eventTime)` moves the stream's event time forward
> without pushing an element. Measured on `2.0.0-alpha.24` with `SUM` under `[RANGE 2s]` over elements at T0, T0+1000
> and T0+2000, then nothing: only the first window's `sum=11` is reported. `advanceTo(T0 + 4000)`
> then reports the second window's `sum=100`. An element pushed afterwards with an older event
> time counts as late: one pushed at T0+3000 was dropped, and `lateDropCount` rose to 1. Pushing
> an empty element (`push(List.of(), t)`) or an unrelated triple also closes the window, as on
> earlier alphas, but adds an element to the stream. The method returns a `boolean`. Measured, it
> returned `true` on the first call, including one whose time was earlier than the last element,
> and `false` when repeated with the same time, so do not read `true` as "a window closed".

---

## 4. Stream graph patterns

Inside `WHERE`, a `STREAM <name> { … }` block matches triple patterns against statements in that stream's
window. Patterns sharing a subject use SPARQL's `;` notation:

```sparql
WHERE {
  STREAM MessageStream {
    ?message ex:hasCreator ?person ;
             ex:hasTag     ?tag .
  }
}
```

**Implicit stream binding.** When there is exactly one `FROM STREAM`, no static/named graphs, and no
explicit `STREAM`/`WINDOW` blocks, bare triple patterns bind to that stream automatically:

```sparql
FROM STREAM VehicleSignals [RANGE 5s]
WHERE {
  ?r vss:Speed   ?speed .
  ?r vss:Vehicle ?vehicle .
}
```

Use explicit `STREAM { … }` blocks when static graphs are present, for self-joins, or for multi-stream
queries.

**Named graphs of a stream's quads.** Since `2.0.0-alpha.23`, `GRAPH ?g { … }`, `GRAPH <iri> { … }`
or `GRAPH ex:g { … }` inside a `STREAM` block matches the statements a stream element carries in that
named graph ([#125](https://github.com/cqels/CQELS4J/issues/125)). A graph variable ranges over the
named graphs only, never the default graph, and joins like any other variable; a pattern outside
`GRAPH` still matches a statement in any graph. Measured on `2.0.0-alpha.24` with one element holding
`s1 ex:p 1` in graph `ex:g1`, `s2 ex:p 2` in `ex:g2` and `s3 ex:p 3` in the default graph:
`STREAM S { GRAPH ?g { ?s ex:p ?o } }` returns the `ex:g1` and `ex:g2` rows under `[NOW]`,
`[RANGE 5s]`, `[TRIPLES 5]` and `[SLIDE 5s STEP 1s]`; `GRAPH <http://example.org/g1>` returns only
`s1`; the pattern without `GRAPH` returns all three. It runs only in the `STREAM` blocks of a
single-stream query over a `NOW`, `RANGE`, `SLIDE` or `TRIPLES` window with no static graph pattern
and no property path. A static graph pattern beside it, a second stream, and a `[FUTURE …]` window
were each refused at registration. Before `2.0.0-alpha.23` `GRAPH` inside `STREAM` was a syntax error.

---

## 5. Named windows (RSP-QL)

Named windows decouple the **window name** from the **stream name**, so you can open several windows of
different sizes over the *same* stream — something `FROM STREAM` alone cannot express:

```sparql
FROM NAMED WINDOW :short ON SensorData [RANGE 10s]
FROM NAMED WINDOW :long  ON SensorData [RANGE 60s]
WHERE {
  WINDOW :short { ?r ex:value ?recent . }
  WINDOW :long  { ?r ex:value ?baseline . }
}
```

`FROM STREAM` mode and `FROM NAMED WINDOW` mode **cannot be mixed** in one query.

> **Status:** in the current `2.0.0-alpha` line the named-window *syntax* parses, but named-window
> *execution* is not yet implemented — registering such a query raises a clear "not yet implemented"
> error. Use `FROM STREAM` windows (§2–§3) for executable queries today.

---

## 6. Stream–static composition

The defining idea of *Linked* Streams: join a stream against background knowledge. Triple patterns
**outside** any `STREAM`/`WINDOW` block are resolved against a static graph, producing a **lookup join** —
each stream element triggers an enrichment lookup:

```sparql
FROM STREAM Requests [NOW]
FROM <http://example.org/graph> WITH DEPTH 2 CACHE 5m
WHERE {
  STREAM Requests { ?req ex:personIri ?person . }
  ?person ex:firstName ?firstName ;       -- resolved against the static graph
          ex:city      ?city .
}
```

| Clause | Meaning |
|--------|---------|
| `FROM [STATIC] <iri>` | Background graph (the `STATIC` keyword is optional). |
| `WITH DEPTH n` | Read the static statements up to *n* hops from the stream key on each lookup (below). |
| `CACHE d` | Cache lookup results for duration *d*. |
| `FROM NAMED <iri>` | Named background graph. |

**`FROM <iri>` scopes the lookup.** Since `2.0.0-alpha.22`, a query that declares `FROM` reads
only its `FROM` graphs, on every route: with `FROM <http://example.org/graph>`, a static pattern
does not match a triple stored only in another named graph, or in the default graph. Before
`2.0.0-alpha.22` a query over one stream ignored the IRI and read the whole store. A query with no
`FROM` still reads every graph in the store. One declaring only `FROM NAMED <g>` matches nothing
with a plain static pattern: write the pattern inside `GRAPH <g> { … }`, or declare `FROM <g>`.

**`WITH DEPTH n` is honoured since `2.0.0-alpha.24`.** Before, it was parsed and ignored, and every
lookup read two hops. It bounds what a lookup reads ahead, not how far a pattern reaches: a chain of
four static patterns answers the same under `WITH DEPTH 1`, `2` and `3` and with no depth (measured
on `2.0.0-alpha.24`), and a large depth reads more on every arrival. A depth changes rows for two
kinds of pattern. Patterns that share variables only with one another are served by the read-ahead
alone: beside a lookup over `STREAM S { ?r ex:who ?p } ?p ex:name ?n`, `?x ?q1 ?y . ?y ?q2 ?z` gave
6 rows with no depth and with `WITH DEPTH 2`, and 4 with `WITH DEPTH 1`. And a pattern on another
subject whose object is a constant the fallback read cannot use (a literal such as `"open"` or `42`,
an IRI whose scheme is not `http`, `https` or `urn`, or an unresolved prefixed name) keeps a
two-hop view with no depth; beyond a written depth it goes to the fallback, where the work guard can
drop the arrival (or fail the query on the windowed and temporal routes). With
`-Dcqels.join.crossProductCap=3`, `p ex:knows f1` and eleven `ex:status` values on `f1`,
`?p ex:knows ?f . ?f ex:status "open"` under `[NOW]` answered `f1` with no depth, with
`WITH DEPTH 1` or `2` and with `CACHE 5m`, and nothing with `WITH DEPTH 0`: each arrival was
dropped over the work bound of 6 candidate triples. Drop `WITH DEPTH`, or write two or more, to keep
the deeper view.

Because the lookup re-reads the static store per element, updates to background facts are reflected on the
next matching element.

**A failed read ends the query.** Since `2.0.0-alpha.24` a static read that fails ends the query
with the store's exception, delivered to the listener's `onError`; before, the query answered with
what it had read so far (upstream #1591). Measured on `2.0.0-alpha.24` with a store whose reads
were made to fail for one arrival, under `[NOW]` and under `[RANGE 5s]`: the first arrival
answered, the failing one reached `onError` with `RepositoryException: Unable to get statements
from Sail`, and a later arrival, with the store readable again, gave no row. The query stays
registered, ended, until you call `unregisterQuery`: registering it again under the same
`REGISTER QUERY` name is refused (`Query already registered`), and an unnamed query registers again
under a new id while the ended one keeps its slot. Unregister it first, then register it again once
the store is readable. The new registration first replays the elements the stream still holds
(`cqels.engine.streamReplayLimit`, `cqels.engine.streamReplayMaxBytes`), so rows already delivered
for them come again, and the arrivals the ended query missed are answered: measured under `[NOW]`
and `[RANGE 5s]`, after `unregisterQuery` the new query emitted the rows of the four earlier
arrivals at once (the first already delivered by the ended query, the other three missed by it),
then the fifth arrival's row live.

**No continuous `SERVICE` yet.** Static patterns are looked up in the engine's own repository only.
Since `2.0.0-alpha.24` the grammar has `FROM SERVICE <endpoint> CACHE d` (without `CACHE` it is a
syntax error) and `SERVICE <endpoint> { … }` in `WHERE`, but nothing evaluates them: a query with
either is refused at registration. Before, both were syntax errors. For federated one-shot SPARQL
over the same background graph, see the SPARQL endpoint's *Federation* section (`sparql-endpoint/README.md`).

**Elimination semantics.** A static pattern is a *required* join, exactly as in SPARQL 1.1: if the
lookup finds no match, the row is eliminated. This is what lets a static pattern act as a **guard** —
"only vehicles in this fleet", "only signals the model declares" — and not merely as enrichment.
**Since `2.0.0-alpha.20` the engine enforces this**: a static pattern that fails to match eliminates
the row rather than leaving it unbound (`OPTIONAL`-like). A fully-constant static pattern was, and
still is, evaluated correctly either way.

> **Reverse-edge static guards: unsound before `2.0.0-alpha.21`; the shapes below are sound since**
> ([#67](https://github.com/cqels/CQELS4J/issues/67)). Before `2.0.0-alpha.21`, a static guard that
> reached the join key by a *reverse* edge — `ex:coll ex:member ?f`, with `?f` bound by the stream
> as the *object* — failed in two opposite ways depending on the query's shape. It could
> **fabricate** rows: pushing a triple that matched no stream pattern at all still emitted a binding
> pulled from the store. And it could **eliminate** rows that fully matched. Under `[NOW]`, any
> satisfied static pattern — forward or reverse — also let a row through while a required stream
> pattern had no match. The earlier workaround was to guard on an outgoing edge instead.
>
> Since `2.0.0-alpha.21` none of that reproduces. A sweep of 162 cases returned the SPARQL 1.1
> answer in every one — six windows (`[NOW]`, `[TRIPLES 1]`, `[TRIPLES 5]`, `[RANGE 3s]`, `[SLIDE 3s
> STEP 1s]`, `[PAST 3s]`); one and two stream patterns; reverse, forward and no guard; matching,
> non-member, unrelated and partial pushes; six static-pattern shapes under `[NOW]`; and a
> variable-predicate query in four projections. Run against the previous release, the same sweep
> returns the wrong answer in 24 of them, which is what makes it evidence rather than a tautology.
> Shapes outside it have not been tested.
>
> Two static-pattern shapes outside that sweep stayed wrong on alpha.21 and are fixed
> since `2.0.0-alpha.22`. On the composed windowed route — a multi-pattern `STREAM` block under
> `[TRIPLES n]` or `[RANGE d]` — a stream solution whose join key binds a **literal** dropped its
> row. And a `FILTER` over a `BIND` target ran before the `BIND`
> ([#83](https://github.com/cqels/CQELS4J/issues/83)).
>
> One point from that history is independent of the bug and still holds. On real s2dm output the two
> guards are **not** interchangeable: the exporter makes every enum value a `skos:member` of
> `FieldConcepts` while typing it `s2dm:EnumValue`, so `?field a s2dm:Field` selects a strict
> **subset** of the collection. That is why
> [`S2dmConceptCatalog`](playground/src/main/java/org/cqels/playground/s2dm/S2dmConceptCatalog.java)
> still guards on the type — it asks for things the model classifies as fields, not for everything
> in the collection.

---

## 7. Complex Event Processing (CEP)

CQELS-QL expresses temporal **event sequences** declaratively, inside the WHERE block, with
`FILTER(SEQ(...))`. The engine compiles the sequence into an automaton over the stream window.

```sparql
PREFIX vss: <https://covesa.global/vss#>
REGISTER QUERY LossOfControl AS
SELECT ?v
FROM STREAM VehicleSignals [RANGE 20s]
WHERE {
  ?e1 vss:hasAlert vss:HighSpeedAlert .
  ?e2 vss:hasAlert vss:AggressiveDrivingAlert .
  ?e3 vss:hasAlert vss:HardBrakingAlert .
  FILTER(SEQ(?e1 ; ?e2 ; ?e3))
  BIND(?e1 AS ?v)
}
```

Reads as: *within a 20-second window, a high-speed alert, then an aggressive-driving alert, then a
hard-braking alert — in that order.*

**`SEQ` syntax.** Arguments are separated by **`;`** (not `,`) and there must be **two or more**. Each
argument has one of two shapes:

```
<eventVar> <quantifier>?
NOT <eventVar>
```

- **`<eventVar>`** (e.g. `?e1`) must appear as the **subject** of at least one triple pattern in the WHERE
  block — that pattern defines what the event matches. Since `2.0.0-alpha.22` a variable that is
  never a subject — mentioned nowhere else, or only as an object — is refused at registration
  ([#74](https://github.com/cqels/CQELS4J/issues/74)). Earlier alphas registered it, and it then
  matched **any** element on the stream.
- **`NOT`** turns the step into a negated gap — "this must *not* occur between the previous and next
  events" (a gap constraint, not adjacency). A `NOT` step takes no quantifier: since
  `2.0.0-alpha.21` a quantified negation such as `NOT ?e+` is refused at registration. It may
  follow an optional argument: `SEQ(?a ; ?b? ; NOT ?c ; ?d)` is accepted (measured on
  `2.0.0-alpha.24`, and the same on alpha.22), and over `a c d` it gives no match: with `?b`
  skipped, the gap runs from `a`.
- A **trailing** `NOT` — `SEQ(?a ; NOT ?b)`, or one followed only by optional arguments such as
  `SEQ(?a ; NOT ?b ; ?c?)` — needs a time window to close it. Under `[RANGE …]` it is accepted;
  since `2.0.0-alpha.21` it is refused at registration under `[NOW]` or `[TRIPLES n]`. Under
  `[RANGE d]`, `SEQ(?a ; NOT ?b)` emits `[a]` once an event past `a` + *d* arrives
  with no `?b` before it (`advanceTo` alone did not emit it, measured on `2.0.0-alpha.24`); earlier alphas emitted it only if the stream ended first.
- Since `2.0.0-alpha.24` a CEP query is refused at registration when its `WHERE` holds something the
  CEP route does not evaluate. That includes `OPTIONAL`, `UNION`, `FILTER NOT EXISTS`, a static
  pattern, a triple pattern whose subject is no `SEQ` argument, a `STREAM t` block with no
  `FROM STREAM t`, a `FILTER` that reads no `SEQ` argument's variables or reads a `BIND` variable, a
  condition beside `SEQ` in the same `FILTER` (give it its own), a second `SEQ`, and `NOT` on the
  first argument. The same holds under directional windows. Before, each was ignored: the query
  registered and matched as if it were not there. Remove the clause to keep those matches.
- Each event variable may appear **once** in a `SEQ`; since `2.0.0-alpha.21` a repeated one is
  refused at registration.

**Quantifiers:**

| Quantifier | Meaning |
|------------|---------|
| `?e+` | one or more |
| `?e*` | zero or more |
| `?e?` | zero or one |
| `?e{3}` | exactly three |
| `?e{2,5}` | between 2 and 5 (inclusive) |

Since `2.0.0-alpha.21` a range whose minimum exceeds its maximum, such as `?e{3,1}`, is refused at
registration.

**Matches.** Since `2.0.0-alpha.21` each match is a complex event emitted **exactly once**, and a
quantified argument consumes every relevant event: `SEQ(?a ; ?b+ ; ?c)` over `a b b c` emits
`[a b b c]` once. Earlier alphas also emitted shorter matches and repeated longer ones — for that
input, `[a b b c]` twice and `[a b c]` once.

An **optional** argument is a true alternative since `2.0.0-alpha.21`. `SEQ(?a ; ?b?)` emits `[a]`
as soon as `a` arrives; earlier alphas emitted nothing. `SEQ(?a ; ?b? ; ?c)` over `a c c` emits one
match, `[a c]` with the first `c` — as `SEQ(?a ; ?c)` does — where earlier alphas emitted one per
`c`; over `a b c` it emits both `[a b c]` and `[a c]`, where earlier alphas emitted only the first.

**Event matching.** If an event variable is the subject of a *single* triple pattern, it fires when one
statement matches. If it is the subject of *several* patterns, it fires only when a single stream element
satisfies all of them consistently (reified-event shape). Since `2.0.0-alpha.24` a single-pattern
event fires on an element pushed as a collection (`push(List.of(statement), t)`), of one statement or
several, as it does on one pushed as a statement (`push(statement, t)`). Before, it did not fire on a
collection ([#87](https://github.com/cqels/CQELS4J/issues/87)), so a query over multi-statement
elements can now report more matches, and a `NOT` step can now cancel one.

Since `2.0.0-alpha.23` an event pattern treats a literal, number or boolean object as a constant,
not a variable. An IRI and a quoted literal compare by RDF term equality: an IRI does not match a
literal holding its text, a default-prefix name (`:A`) or a literal containing a colon matches its
own term, and `"5"^^xsd:integer` matches only that term. A bare number or boolean compares by
lexical form instead: measured on `2.0.0-alpha.24`, `5` matches `"5"`, `"5"^^xsd:int` and
`"5"^^xsd:integer` but not `"05"^^xsd:integer`, and `true` matches `"true"` and `"TRUE"`. Measured
on `2.0.0-alpha.24`: `?e ex:level 5` no longer matches `ex:level 7`, and `?e ex:kind :A` now matches
`ex:kind ex:A` under `PREFIX : <http://example.org/>`; before `2.0.0-alpha.23` the first matched
and the second did not.

**Cross-event constraints.** Ordinary `FILTER`s referencing one event's variables become per-event
predicates; `FILTER`s referencing variables from *several* events (e.g. `FILTER(STR(?v1) = STR(?v2))` to
require the same vehicle) become guards evaluated once all involved events have matched. Since
`2.0.0-alpha.21` a guard that reads a quantified argument's variables sees that argument's
**first** event; earlier alphas could let a run's later events spill into the next argument's
variables.

**Window scope.** The stream window bounds the sequence: `[RANGE Ns]` gives the match an N-second timeout.
With `[NOW]` or `[TRIPLES n]` there is no time bound — only stream termination closes a partial match.
Since `2.0.0-alpha.21` a match is bounded in size instead: a partial match that would hold more than
10 000 events is dropped, and a pattern is limited to 256 arguments with names of at most 256
characters (system properties `cqels.cep.maxEventsPerMatch`, `cqels.cep.maxPatternArguments` and
`cqels.cep.maxArgumentNameLength`; `0` disables each).
Running CEP over a **directional** window (`[FUTURE …]`, `[PAST … FUTURE …]`) switches to exact,
window-close evaluation. When an anchor's window closes, the pattern runs over that window's events and
every match is emitted, each as an `AnchoredPatternMatch` carrying the anchor and the window. The rules
above (an optional argument's alternatives, a trailing `NOT`'s cancellation) are applied to the window's
events in timestamp order, so one anchor can give several matches: `SEQ(?a ; ?b)` over `a a b` gives two,
one for each `a`. Because the order is by timestamp, an event that arrives late but within `LATENESS`
still matches in its place: pushing `b@300` before `a@100` gives `[a b]` under `[FUTURE 1s LATENESS 1s]`,
where `[RANGE 1s]`, which matches events as they arrive, gives nothing. With a `STEP` shorter than the window, an event lies in several
windows, and a match found in each of them is reported once per anchor (an explicit `EMIT` policy is not
currently supported on directional CEP).

**What a CEP query returns.** `registerCepQuery` hands its listener the match itself, a
`PatternMatch`, whatever the `SELECT` list says (`getNamedEvents()`, `getRunByName()`). Since
`2.0.0-alpha.23`, `CepProjection.of(query).row(match)` gives the row the query selects: each `SEQ`
argument binds its variables from the first event it consumed, a `BIND` is evaluated over them, and
the `SELECT` list picks the row. Measured on `2.0.0-alpha.24`,
`SELECT ?e1 ?x ?y … { ?e1 ex:val ?x . ?e2 ex:val2 ?y . FILTER(SEQ(?e1 ; ?e2)) }` gives
`{e1, x, y}` with no `BIND`, and `SELECT ?v WHERE { ?e1 … FILTER(SEQ(?e1 ; ?e2)) BIND(?e1 AS ?v) }`
gives `{v}`. `CepProjection.of` refuses an aggregate, `GROUP BY`, `HAVING`, `DISTINCT`, `ORDER BY`
and `LIMIT`, which the CEP route does not evaluate. Over MCP, `register_stream_query` with
`cep: true` returns the same `SELECT` variables plus `@match` with the match's `start` and `end`,
and refuses the same clauses. Register a CEP query with `registerCepQuery`: measured on
`2.0.0-alpha.24` (and the same on alpha.22), `registerCqelsQuery` does not evaluate `SEQ` as a
sequence — it emits rows before the sequence completes, and repeats them on later arrivals.

---

## 8. Stream output operators (RSP-QL)

How window contents are turned back into an output stream follows the RSP-QL operators:

| Operator | Emits | In CQELS-QL (measured on `2.0.0-alpha.24`) |
|----------|-------|---------------------------------------------|
| **RStream** | the complete window contents on each update (stateful) | No keyword: `SELECT Rstream(…)` is refused at parse. A windowed join of several patterns over **one** stream already re-reports the whole window on each arrival. A join across several streams does not: it emits only the pairs the arrival creates. |
| **IStream** | only newly added elements per update | `SELECT Istream(?a ?b)` since `2.0.0-alpha.22`, `Istream(DISTINCT …)` since `2.0.0-alpha.23`, on the routes below |
| **DStream** | only removed elements per update | Not available: `SELECT Dstream(…)` is refused at parse. |

**`Istream(…)`.** Wrap the projection: `SELECT Istream(?speed ?angle)`. The keyword is
case-insensitive, commas between the variables are optional, and the parentheses are required:
`SELECT ISTREAM ?speed ?angle` is refused with "Istream needs parentheses". Measured with
`STREAM Signals { ?car ex:speed ?speed . ?car ex:angle ?angle }` under `[RANGE 5s]`, `angle=10`
at 0 and then `speed` 50, 60 and 70 one second apart:

- `SELECT ?speed ?angle` emits 1, then 2, then 3 rows, re-reporting the window each time.
- `SELECT Istream(?speed ?angle)` emits only the new row each time.

It behaves the same under `[TRIPLES 10]` and `[SLIDE 5s STEP 1s]`, with a `FILTER`, and beside a
static graph pattern. The delta is over the window's solutions:

- A row that leaves the window and comes back is new again. Under `[RANGE 2s]`, the same pair
  pushed at 0 / 1000 and again at 4000 / 4500 is reported twice.
- Projecting fewer variables does not merge solutions. `Istream(?angle)` reports `angle=10` once
  per arrival that adds a solution.

`Istream(…)` runs on a windowed join of several patterns over **one** stream, or a single pattern
with a variable predicate, with or without static graph patterns. Since `2.0.0-alpha.23` it also
runs:

- on the same joins under `[NOW]`, where it compares each arrival's evaluation with the previous
  arrival's. Measured with one car per element and speeds 10, 10, 20, 30, 10 and 40 at 0, 500,
  1000, 1500, 3600 and 3700 ms: `Istream(?v ?a)` under `[NOW]` reports 10, 20, 30, 10, 40, where
  the plain projection reports all six;
- with `ORDER BY` / `LIMIT` under a declared `[RANGE]`, `[SLIDE]` or `[TRIPLES n]` window, on a join
  or on a single fixed-predicate pattern, reporting the rows new to each evaluation's top-K.
  Measured with `ORDER BY DESC(?v) LIMIT 1` under `[RANGE 2s]` over 30 @0, 10 @1000 and 20 @3500:
  30, then 20;
- with `DISTINCT` inside the wrapper. `Istream(DISTINCT ?v ?a)` reports a row when it is in the
  current evaluation's distinct rows and not in the previous one's. Measured under `[RANGE 2s]` on
  the input above: 10, 20, 30, 40, where `Istream(?v ?a)` reports 10, 10, 20, 30, 40. On the
  speed/angle example with a second car (angle 10, speed 50) it reports 50, 60 and 70 once each
  ([#102](https://github.com/cqels/CQELS4J/issues/102)).

Over an aggregate it runs only where the incremental route folds one `COUNT` / `SUM` / `AVG` /
`MIN` / `MAX` over one stream triple pattern once per closed window (`[RANGE d]`, `EMIT ON_CLOSE`,
and since `2.0.0-alpha.23` the default `[SLIDE d STEP s]`), with or without `GROUP BY` and
`HAVING`; a window's row is reported only when it differs from the previous window's. Measured on
`2.0.0-alpha.24` under `[RANGE 3s]` over elements at 100, 1500, 3500 and 7000 ms,
`SELECT Istream(?c (COUNT(*) AS ?n)) … GROUP BY ?c HAVING(COUNT(*) > 0)` reports `n=2`, then
`n=1`. Other shapes are refused at registration, with a message naming
the construct:

- a single stream pattern with a **fixed predicate** and no `ORDER BY` / `LIMIT`, under `[RANGE]`,
  `[TRIPLES]` or `[NOW]`. The refusal explains that such a pattern runs per arrival, and its plain
  projection already is the window's Istream. A single pattern with a **variable** predicate is
  accepted: measured, `STREAM A { ?c ?p ?s }` under `[RANGE 3s]` with `Istream(?s)` emits one new
  row per arrival, where the plain projection emits one and then two.
- a join across several streams, and a directional window;
- any other aggregate — over a join, or under `EMIT ON_UPDATE` — with or without `GROUP BY` or
  `HAVING`; `FILTER(SEQ(...))`; and `ORDER BY` / `LIMIT` under `[NOW]`;
- `SELECT DISTINCT Istream(…)`, refused when parsed with the hint
  `DISTINCT goes inside: Istream(DISTINCT ...)`.

---

## 9. Standard SPARQL features (supported as-is)

These behave per **[SPARQL 1.1](https://www.w3.org/TR/sparql11-query/)**; only the streaming-relevant notes
are called out.

- **`SELECT` / `SELECT DISTINCT`**, projection, and `(expr AS ?v)` expressions. Since
  `2.0.0-alpha.21` an expression that **wraps an aggregate**, such as `(COUNT(*) * 10 AS ?c)`, is
  refused at registration; earlier alphas silently returned the bare aggregate (`?c = 2`, not `20`).
  Since `2.0.0-alpha.22` the arithmetic can go over the aggregate's alias instead: measured,
  `(COUNT(*) AS ?n) (?n * 10 AS ?scaled)` under `[TRIPLES 3]` reports 10, 20, 30. An expression
  over plain variables, such as `(STR(?x) AS ?out)`, is accepted only in a query with an aggregate:
  measured on `2.0.0-alpha.24`, `SELECT ?c (STR(?c) AS ?out) (COUNT(*) AS ?n) … GROUP BY ?c` reports
  `out` beside `n`. Without an aggregate — `GROUP BY` alone is not enough — it is refused at
  registration with a message naming the rewrite, `BIND(STR(?x) AS ?out)` in `WHERE`
  ([#131](https://github.com/cqels/CQELS4J/issues/131)). On a single-pattern stream query, `DISTINCT` is scoped to the
  window. Under `[NOW]` that means one arrival: since `2.0.0-alpha.21` the same projection from two
  arrivals is reported twice. With `ORDER BY … LIMIT`, alpha.21 could also repeat a projection
  within one arrival, once for each row that improved the sort (upstream #904). Measured on
  `2.0.0-alpha.24`, `SELECT DISTINCT ?o … [NOW] … ORDER BY DESC(?x) LIMIT 1` over one element
  carrying `(o1 ex:v 1) (o1 ex:v 2) (o1 ex:v 3)` emits `o1` once, as it did on alpha.20.
  Measured on `2.0.0-alpha.24`, `SELECT DISTINCT ?v` under `[RANGE 2s]` over 10 @0, 10 @500,
  20 @1000, 30 @1500, 10 @3600 and 40 @3700 ms reports 10, 20, 30, 10, 40 on a single
  fixed-predicate pattern. Since `2.0.0-alpha.23` the windowed hash join and the windowed join
  beside a static pattern de-duplicate within each evaluation instead of over the query's life:
  over `STREAM S { ?o ?p ?v }` the same input reports `[10] [10] [10,20] [10,20,30] [10] [10,40]`,
  one bracket per arrival. Before `2.0.0-alpha.23` they reported 10, 20, 30, 40, once each for the
  query's life. `Istream(DISTINCT …)` (§8) reports a row when it enters the window's distinct rows,
  so a row that leaves the window and comes back is reported again: measured on `2.0.0-alpha.24`,
  `Istream(DISTINCT ?v)` under `[RANGE 2s]` over 10 @0, 20 @3000 and 10 @6000 reports 10, 20, 10.
  To report each row once over the query's life, de-duplicate in the listener.
- **`CONSTRUCT`**, since `2.0.0-alpha.23` ([#45](https://github.com/cqels/CQELS4J/issues/45)):
  register it with `CQELSEngine.registerConstructQuery`, which hands the listener one
  `GraphStreamElement` per solution whose filled template is not empty (see *Result shape* above);
  `registerCqelsQuery` refuses it. Measured on `2.0.0-alpha.24`,
  `CONSTRUCT { ?o ex:double ?y } … [NOW] … BIND(?v * 2 AS ?y)` emits `(a ex:double 2)` and then
  `(b ex:double 10)`, and `CONSTRUCT Istream { … }` emits only new solutions. It runs on a
  single-stream query over `[NOW]`, `[RANGE]`, `[SLIDE]` or `[TRIPLES]`, with `FILTER` and `BIND`
  in the `WHERE` beside the `STREAM` block (inside it they are a syntax error, as for `SELECT`),
  and with property paths inside the `STREAM` block under `[RANGE]`, `[SLIDE]` or `[TRIPLES]`
  only (under `[NOW]` a path is refused); a static graph pattern, a second stream and `SEQ` are
  refused at registration, and the `CONSTRUCT WHERE { … }` short form is a syntax error. A
  listener that pushes each element into another stream chains it: a `SELECT` over that stream
  reads the constructed triples.
- **Aggregates:** `COUNT(*)` / `COUNT(?v)`, `SUM`, `AVG`, `MIN`, `MAX`, `GROUP_CONCAT(?v; SEPARATOR=", ")`,
  and since `2.0.0-alpha.22` per-aggregate `DISTINCT` (`COUNT(DISTINCT ?v)`).
  *Note:* `GROUP BY` selects **per-group** results rather than global ones; it is **not** required
  for an aggregate to apply. Measured on `2.0.0-alpha.24`, a global (no `GROUP BY`) `COUNT(*)`
  accumulates correctly over every window that accumulates — `[RANGE]`, `[TRIPLES]`, `[SLIDE]`.
  Since `2.0.0-alpha.23` an aggregate also sees a solution that binds none of its arguments:
  `SELECT (COUNT(?missing) AS ?n) (COUNT(*) AS ?c)` reports `{n=0, c=2}` for the closed
  `[RANGE 3s]` window, and `{n=0, c=1}`, `{n=0, c=2}`, `{n=0, c=3}` under `[TRIPLES 3]`; and `AVG`
  of a group in which no row binds the argument is 0. Before `2.0.0-alpha.23` the first reported
  no row and the second `null`. Since `2.0.0-alpha.23` an aggregate without `GROUP BY` over a
  `WHERE` with no stream pattern is refused at registration. One exception remains, an upstream
  known issue since `2.0.0-alpha.22`, measured unchanged on `2.0.0-alpha.24` under `[RANGE 3s]`
  and `[TRIPLES 3]`:
  - **A `GROUP BY` key compares a literal by its label, ignoring its language tag or datatype**,
    so `"cat"@en` and `"cat"@fr` fall into one group, reported under the first key seen
    (`{l="cat"@en, n=2}`). Upstream reports the same for
    `"PT1S"^^xsd:duration` and `"PT1S"^^xsd:dayTimeDuration`. When the tag matters, add
    `BIND(LANG(?l) AS ?lang)` and `GROUP BY ?l ?lang`: measured, that keeps the two apart.
    (`GROUP BY LANG(?l)` is a syntax error.)
  One shape is rejected: `[NOW]` with a global aggregate **fails at registration**, with a message
  naming the windows to use instead (`[NOW]` is zero-length, so there is nothing to accumulate).
  `[NOW]` with `GROUP BY` registers, and since `2.0.0-alpha.21` folds once per arrival: each arrival
  reports its own groups, so a `COUNT` over single-statement elements reads `1` every time. Earlier
  alphas reported nothing on a live stream.

  Beyond that, **which elements an aggregate covers — and when it reports — depend on the query's
  shape**, and the difference is not only one of cadence. Two populations exist: an epoch-aligned
  **tumbling bucket**, reported once the bucket closes, and a **rolling window** relative to the
  arriving element, reported on every arrival.

  The table below is a list of **measured cases**, not a rule, and shapes outside it have not been
  tested. All measured on `2.0.0-alpha.24` with one stream pattern and `[RANGE 3s]`, using elements
  timestamped 2800, 2900 and 3100 ms, with no `EMIT` clause:

  | Query shape | Result |
  |---|---|
  | one simple aggregate (`COUNT`, `SUM`, `AVG`, `MIN`, `MAX`), or `COUNT(DISTINCT ?v)` | **tumbling** — the closed bucket `[0, 3000)`; for `COUNT` that is `{n=2}` |
  | …plus `FILTER`, `BIND`, `HAVING` or `OPTIONAL` | tumbling |
  | …plus `GROUP BY` | tumbling — one row per group in the closed bucket |
  | two aggregates, or `GROUP_CONCAT` | tumbling (`{n=2, s=3}`; `"1,2"`) |
  | …plus a static join | **rolling** — running `{n=1}`, `{n=2}`, `{n=3}` |
  | two stream patterns | rolling |

  Since `2.0.0-alpha.23` a single-pattern aggregate under a bare `[RANGE d]` reports one row per
  closed window whatever else it holds; before, `HAVING`, `OPTIONAL`, a second aggregate or
  `GROUP_CONCAT` made it rolling. Since `2.0.0-alpha.22` a query can state the model instead of
  inheriting it from its shape: `[RANGE 3s EMIT ON_UPDATE]` turns the first row of the table into
  running `{n=1}`, `{n=2}`, `{n=3}`, and `[RANGE 3s EMIT ON_CLOSE]` keeps it at `{n=2}` (see
  [§3.2](#32-directional-lars-windows) for where `EMIT` is accepted). Since `2.0.0-alpha.23`
  `SELECT DISTINCT` over the simple-aggregate form registers and reports `{n=2}`; earlier alphas
  refused it. `[TRIPLES n]` reports per arrival in every shape tested. Since `2.0.0-alpha.23`,
  `[SLIDE W STEP S]` and `[RANGE W STEP S]` without `EMIT` report one row per `STEP`-aligned
  window when it closes, in every shape tested (one or two aggregates, a static join, two stream
  patterns): under `[SLIDE 3s STEP 1s]`, `{n=2}` for `[0, 3000)` when 3100 arrives, and `{n=3}`,
  `{n=3}`, `{n=1}` for the windows starting at 1000, 2000 and 3000 at completion. Before, they
  reported per arrival; `EMIT ON_UPDATE` restores that.

  A tumbling bucket is closed by an element whose **event time** falls past the boundary — it need
  not match the query's own pattern — or by `DataStream.complete()`. Elapsed wall-clock time alone
  closes nothing, which is the trap: a test that pushes a handful of elements and then sleeps inside
  the window sees nothing at all from the tumbling form, and that silence is not a defect.


- **`FILTER(expr)`** — operators `= != < > <= >= && || !` `+ - * /`, plus built-ins; full SPARQL
  effective-boolean-value semantics. Verified working on `2.0.0-alpha.24`: `BOUND`, `IF`, `STR`,
  `CONCAT`, `ABS`, `SUBSTR`, `IRI`, `year(...)`, `sameTerm`, and a prefixed name used as a constant
  (resolved against the query's own `PREFIX` declarations, the same as in a triple pattern). Since
  `2.0.0-alpha.22` also `REPLACE`, `COALESCE`, `REGEX` and `STRDT`, and a string literal's escapes
  (`"a\nb"` has `STRLEN` 3).
  **`=` and `!=` ignore a language tag** ([#117](https://github.com/cqels/CQELS4J/issues/117)). Measured on `2.0.0-alpha.24` (and the same on alpha.21 and alpha.22),
  `"cat"@en = "cat"@fr` holds and `!=` does not, whether both values come from the stream or one is
  a constant; `"cat"@en = "cat"` holds too. In SPARQL 1.1 these are distinct terms. `sameTerm`
  tells them apart, as does adding `LANG(?x) = "fr"` to the comparison.
  **Not every SPARQL 1.1 built-in is evaluated**, and an unevaluated one fails the same silent way an
  unregistered function IRI does — no registration error, `FILTER` simply never matches and `BIND`
  leaves the variable unbound. Known gaps on `2.0.0-alpha.24`:

  | Construct | SPARQL 1.1 | Status | Use instead |
  |-----------|-----------|--------|-------------|
  | `xsd:dateTime` subtraction | XPath-derived, outside the SPARQL 1.1 operator table | **not evaluated** — the variable is left unbound | express the interval as a **window** ([§3](#3-window-specifications)) |
  | `xsd:duration` in `ORDER BY`, `MIN` or `MAX` | XPath-derived, outside the SPARQL 1.1 operator table | **compared as text** — `MAX` over `PT9S` and `PT10S` returns `PT9S` | compare in a `FILTER`, which compares durations by value, or order in the result listener |

  Neither row is a conformance gap — SPARQL 1.1's operator table defines neither `-` over two
  `xsd:dateTime` values nor ordering over `xsd:duration` — but they are worth stating, because
  porting rule engines that do (RDFox, for one) will reach for them. Since `2.0.0-alpha.22` a
  `FILTER` compares durations by value (`PT10S > PT9S` and `PT60S = PT1M` both hold;
  [#82](https://github.com/cqels/CQELS4J/issues/82)), so the second row is the dangerous one: the
  same pair of durations orders one way in a `FILTER` and the other way in `MAX`.
- **`BIND(expr AS ?v)`** — computed variables. Since `2.0.0-alpha.22` the group's `FILTER` sees a
  `BIND` target on every route, as SPARQL 1.1 requires
  ([#83](https://github.com/cqels/CQELS4J/issues/83)). Measured on `2.0.0-alpha.24` beside a
  static graph pattern, `BIND(?x * 2 AS ?y) FILTER(?y > 5)` answers, and `FILTER(!BOUND(?y))`
  correctly drops the row. The same holds beside `FILTER NOT EXISTS`, and with `OPTIONAL` and
  `GROUP BY` under `[TRIPLES 2]`. Before `2.0.0-alpha.22`, on a query with a static graph pattern,
  the `FILTER` ran before the `BIND` in most shapes and saw the target unbound.

  Also since `2.0.0-alpha.22`, a top-level `BIND` whose target is already bound where the `BIND`
  is written, such as `BIND(1 AS ?x)` after a pattern binding `?x`, is refused at registration
  (SPARQL 1.1 §18.2.2.6). Earlier alphas kept one of the two values, depending on the route.
- **Extension functions (SPARQL 1.1 §17.6)** — since `2.0.0-alpha.11`, a `FILTER` / `BIND` /
  `SELECT`-expression call to an **explicit function IRI** — `<urn:cqels:fn:haversine>(…)` or a
  declared-prefix form such as `cqfn:haversine(…)` with `PREFIX cqfn: <urn:cqels:fn:>` — resolves
  against RDF4J's `ServiceLoader`-fed `FunctionRegistry`. Any jar on the classpath shipping a
  `META-INF/services/org.eclipse.rdf4j.query.algebra.evaluation.function.Function` entry adds
  functions with **zero registration code** — e.g. the `org.cqels:cqels-functions-ext` pack
  (`urn:cqels:fn:levenshtein`, `urn:cqels:fn:haversine`; see the runnable
  [`ChargerRangeFilter`](playground/) example). Bare keyword names (`year(…)`, `ABS(…)`, …) never
  consult the registry — the built-in namespace is frozen — and built-ins plus `geof:` still
  resolve first. A call to an *unregistered* IRI (or with an unbound argument) remains a **silent
  SPARQL type error**: `FILTER` drops the row, `BIND` leaves the variable unbound.
- **`OPTIONAL { … }`** — left outer join (unmatched optional variables are unbound). Since
  `2.0.0-alpha.21` a `STREAM` block inside `OPTIONAL` is refused at registration; earlier alphas
  registered it and null-filled every row. To correlate two streams, use a top-level multi-stream
  join.

  Since `2.0.0-alpha.22` the group's `FILTER` runs after its `OPTIONAL` on every route
  ([#85](https://github.com/cqels/CQELS4J/issues/85)). Measured on `2.0.0-alpha.24`, the negation
  idiom `OPTIONAL { ?o ex:label ?l } FILTER(!BOUND(?l))` admits only the rows with no label, and
  `FILTER(BOUND(?l))` only the rows with one. That holds on a stream-only query, and on a
  `GROUP BY` query with a static graph pattern under `[TRIPLES 2]`. On alpha.20 and alpha.21 both
  shapes ran the `FILTER` first, so it saw the variable unbound.
- **`{ … } UNION { … }`** — alternative patterns merged before `FILTER`. Since `2.0.0-alpha.23` a
  `UNION` whose static patterns sit only in its arms answers whether or not `SELECT` names the
  variable joining it to the stream. Measured on `2.0.0-alpha.24` under `[NOW]`, `[TRIPLES 3]` and
  `[RANGE 3s]`,
  `SELECT ?r ?city … { STREAM S { ?r ex:person ?p } { ?p ex:city ?city } UNION { ?p ex:town ?city } }`
  answers each request with its city; before `2.0.0-alpha.23` it answered nothing unless `?p` was
  projected. Since `2.0.0-alpha.23` a single-stream `WHERE` with no stream pattern and only `UNION`
  arms whose subjects nothing binds is refused at registration ("A UNION arm here can never
  match …"); write `STREAM S { ?s ?p ?o } FILTER(?p = ex:a || ?p = ex:b)` instead. A `UNION` arm
  beside a stream pattern whose subject is not yet bound has the problem described under
  `FILTER NOT EXISTS` below ([#86](https://github.com/cqels/CQELS4J/issues/86)).
- **Property paths (`/`, `^`, `+`, `*`, `?`, `|`)** — **executed on one route since
  `2.0.0-alpha.22`**: the triple patterns of the one `STREAM` block of a single-stream query over a
  `[RANGE]`, `[SLIDE]` or `[TRIPLES]` window, with no static graph pattern. Measured on
  `2.0.0-alpha.24` under each of those windows, `STREAM S { ?x ex:broader+ ex:root }` over
  `leaf → mid → root` answers `mid` and `leaf`, and `ex:broader/ex:broader` answers `leaf`. Every
  other placement is **refused at registration**, with a message naming the path and the route:
  under `[NOW]`, beside a static graph pattern, and in a static pattern, `GRAPH`, `OPTIONAL`,
  `UNION` or `FILTER (NOT) EXISTS` block. A path's evaluation runs under a work budget
  (`cqels.path.workBudget`) and never answers partially; since `2.0.0-alpha.23` an evaluation past
  it is skipped and counted (`skippedEvaluationCount`) and the query keeps running, where earlier
  alphas ended the query (per the release notes; not re-measured here). Since `2.0.0-alpha.23` a
  path is also accepted in a continuous `CONSTRUCT`'s `STREAM` block. So the common case of traversing a
  hierarchy held in the **static** graph is still not expressible as a path: write the hops
  explicitly (`?a skos:broader ?mid . ?mid skos:broader ?b .`) for a fixed depth, or use a
  recursive rule (see the [`BoundedTransitiveClosure`](playground/) example) for unbounded closure.
  (Before `2.0.0-alpha.20` a path registered despite a parse error and was silently mis-evaluated;
  alpha.20 and alpha.21 refused every path.)
- **`FILTER NOT EXISTS { … }`** and, since `2.0.0-alpha.22`, **`FILTER EXISTS { … }`** —
  anti-join and semi-join over the static graph. Since `2.0.0-alpha.22` the body may also hold a
  `FILTER`, including one that reads outer variables
  ([#92](https://github.com/cqels/CQELS4J/issues/92)): measured, `FILTER NOT EXISTS { ?o ex:lim ?m
  FILTER(?x > ?m) }` keeps the row with `?x` 3 and drops the one with `?x` 9 against a limit of 5.
  On alpha.21 an inner `FILTER` was refused at registration. On a query with **no**
  static graph pattern, a block that correlates on a variable the row does not carry — measured, a
  `BIND` target that `SELECT` does not name, as in `BIND(?o AS ?k) FILTER NOT EXISTS { ?k ex:kind
  ex:K }` — is refused too, since `2.0.0-alpha.21`: name the variable in `SELECT`, or add a static
  pattern. A variable of the `STREAM` block is carried whether or not it is projected (measured on
  `2.0.0-alpha.24`).

  **A triple in the block whose subject is a variable not yet bound there never matches**
  ([#86](https://github.com/cqels/CQELS4J/issues/86)), and the same holds in `OPTIONAL`.
  "Bound" means by the outer row, or by the object of an earlier triple in the block, in written
  order. Measured on `2.0.0-alpha.24` (and the same on alpha.21 and alpha.22), with the store
  holding `br1 ex:stageInstance si1 ; ex:objective ex:breach` and `si1 ex:violation br1`, and
  elements naming `si1` then `si2` under `[NOW]`:
  `FILTER NOT EXISTS { ?b ex:stageInstance ?si ; ex:objective ex:breach }` keeps both rows,
  `FILTER EXISTS` with the same body keeps neither, and an `OPTIONAL` written that way never binds
  `?b`. Written from the bound `?si` — `FILTER NOT EXISTS { ?si ex:violation ?b . ?b ex:objective
  ex:breach }` — it keeps only `si2`, and the `EXISTS` form only `si1`. Registration gives no
  warning. Where the data has no edge in that direction, check in the result listener. (`MINUS` is not yet
  executed; since `2.0.0-alpha.13` registering a query containing `MINUS` **fails loud** with a hint
  to rewrite it as `FILTER NOT EXISTS` — earlier alphas parsed it but silently skipped it.)
- **`GROUP BY ?a, ?b`** · **`HAVING(expr)`** — per-group aggregation (**not** required for an
  aggregate to apply — see the aggregates note above) + post-aggregation filter; `HAVING` may use
  the SELECT alias (`HAVING(?cnt > 1)`) or the aggregate call (`HAVING(COUNT(*) > 1)`); since
  `2.0.0-alpha.21` the two answer the same. Before it, the call form silently matched nothing.
- **`ORDER BY ?v [ASC|DESC]`** (default `ASC`) · **`LIMIT n`** — on a continuous query, semantics
  are decided by the **execution route**, not by whether the query text declares a window: a
  declared window alone does not make a query "windowed" in the sense that matters here.
  - A route with a real evaluation boundary — a window close, or each element's batch on a
    windowed hash join — applies `ORDER BY` / `LIMIT` **inside each evaluation batch**, in
    solution-modifier order (aggregation → `HAVING` → `ORDER BY` → `LIMIT`).
  - A **single fixed-predicate stream pattern**, non-aggregate, with `ORDER BY` or `LIMIT` under
    `[RANGE]`, `[TRIPLES]` or `[SLIDE]`, registers since `2.0.0-alpha.22` and ranks **per
    evaluation**; earlier alphas refused it. It runs on the windowed hash join, which changes its
    emission model as well as its ranking: every arrival re-evaluates the whole window, so a bare
    `ORDER BY` re-emits each row for as long as it stays in the window. Measured with three
    arrivals under `[RANGE 5s]` or `[TRIPLES 3]`, a bare `ORDER BY DESC(?x)` emits 1 + 2 + 3 = 6
    rows, where the same query without the modifier emits 3.
  - Under `[NOW]`, `ORDER BY … LIMIT k` is a continuous top-`k` over everything seen.
  - A **windowed stream–static, non-aggregate** query whose stream side needs the windowed join
    ranks **per evaluation** since `2.0.0-alpha.21`, like the other batch routes: each arrival
    emits the current window's ranked rows, and a row that leaves the window stops competing. A bare
    `ORDER BY` or a bare `LIMIT` registers on this route too. Before `2.0.0-alpha.21` it ran a
    continuous top-`k` accumulated across the whole stream, and refused a bare modifier.
  - A bare `ORDER BY` or a bare `LIMIT` (not paired with the other) over a route with no
    evaluation boundary is rejected at registration — sorting or truncating an unbounded stream
    is not well-defined without one.
  - `[NOW]` combined with a **global** (no `GROUP BY`) aggregate is **rejected at registration**
    since `2.0.0-alpha.20`; earlier alphas silently leaked the raw argument binding instead.

**Evaluation order:** stream patterns → static lookup join → `OPTIONAL`, `UNION` and `BIND`, **in
the order written** → `FILTER` and `FILTER NOT EXISTS` → `GROUP BY` + aggregates → `HAVING` →
`ORDER BY` → `LIMIT`. Written order matters: measured, with `ex:label "a"` and `ex:fallback "b"`
stored, `OPTIONAL { ?o ex:label ?l }` before `{ ?o ex:label ?l } UNION { ?o ex:fallback ?l }`
answers `a` only, and the reverse order answers `a` and `b`.
Since `2.0.0-alpha.22` that order holds on every route; on earlier alphas a `FILTER`
could run before a `BIND` ([#83](https://github.com/cqels/CQELS4J/issues/83)) or an `OPTIONAL`
([#85](https://github.com/cqels/CQELS4J/issues/85)) on some routes.

### GeoSPARQL (`cqels-geo`)

With `org.cqels:cqels-geo` on the classpath, the [GeoSPARQL](https://www.ogc.org/standard/geosparql/)
functions are available in `FILTER` and `BIND`. In a `SELECT` expression they need an aggregate
query, like any non-aggregate `SELECT` expression. The prefixes used below are:

```sparql
PREFIX geo:  <http://www.opengis.net/ont/geosparql#>
PREFIX geof: <http://www.opengis.net/def/function/geosparql/>
PREFIX uom:  <http://www.opengis.net/def/uom/OGC/1.0/>
```

**Functions.** Measured on `2.0.0-alpha.24`, each of these returns a value over a polygon and a
point:

| Group | Functions | Returns |
|-------|-----------|---------|
| Simple Features | `sfEquals`, `sfDisjoint`, `sfIntersects`, `sfTouches`, `sfCrosses`, `sfWithin`, `sfContains`, `sfOverlaps` | boolean |
| Egenhofer | `ehEquals`, `ehDisjoint`, `ehMeet`, `ehOverlap`, `ehCovers`, `ehCoveredBy`, `ehInside`, `ehContains` | boolean |
| RCC8 | `rcc8eq`, `rcc8dc`, `rcc8ec`, `rcc8po`, `rcc8tppi`, `rcc8tpp`, `rcc8ntpp`, `rcc8ntppi` | boolean |
| DE-9IM | `relate(?a, ?b, "T*****FF*")` | boolean |
| Distance | `distance(?a, ?b, unit)` | number |
| Geometry | `buffer(?g, r, unit)`, `convexHull`, `intersection`, `union`, `difference`, `symDifference`, `envelope`, `boundary` | WKT geometry |
| CRS | `getSRID(?g)` | the literal's CRS (`http://www.opengis.net/def/crs/OGC/1.3/CRS84` when it has no CRS prefix) |

A geometry result can be passed straight to another function, as in
`geof:sfWithin(?p, geof:buffer(?pt, 25, uom:metre))`.

Since `2.0.0-alpha.22`:

- `distance` is no longer limited to two points
  ([#95](https://github.com/cqels/CQELS4J/issues/95)). Measured, it returns a value for
  point-to-polygon, polygon-to-polygon and line-to-point pairs.
- `ehEquals` is true for equal polygons ([#96](https://github.com/cqels/CQELS4J/issues/96)).

**Units.** `distance` and `buffer` take `uom:metre`, `uom:degree` or `uom:radian`. Distances are
measured on the sphere, not in planar degrees. Measured from `POINT(13.355 52.617)` to a polygon
whose nearest edge lies at longitude 13.352, `distance` reports:

- 202.53 with `uom:metre`;
- 0.001821 with `uom:degree` (a planar distance would be 0.003);
- 3.179e-5 with `uom:radian`.

`buffer` in metres is metric in both directions: since `2.0.0-alpha.22`, a 10 m buffer at
latitude 52.6 is about 20 m × 20 m ([#94](https://github.com/cqels/CQELS4J/issues/94)). Other
units leave the result unbound; measured with `uom:kilometre`, `uom:m`, `uom:km` and QUDT's
`unit:M`. A call with no unit is unbound too.

For geometries other than two points, treat `distance` as approximate, and expect it to be
unbound near the poles and across the antimeridian. Measured on `2.0.0-alpha.24`:

- From `POINT(0 0)` to `MULTIPOINT((50 0), (0 49))` it reports 50°, although the nearer point is
  49° away.
- It is unbound from a line at latitude 86° to a point on it, and from a line crossing
  longitude ±180° to a point on it.
- A 10 m `buffer` at latitude 86° is unbound.

**Literal forms.**

- A `geo:wktLiteral` with no CRS prefix is CRS84, written `POINT(lon lat)`.
- Since `2.0.0-alpha.22` a CRS IRI prefix is read
  ([#93](https://github.com/cqels/CQELS4J/issues/93)):
  - `<http://www.opengis.net/def/crs/OGC/1.3/CRS84> POINT(lon lat)`.
  - `<http://www.opengis.net/def/crs/EPSG/0/4326> POINT(lat lon)`. EPSG:4326 takes **latitude
    first**, as that CRS defines. Written longitude first, the measured point lands about
    5,575 km away and `sfWithin` is false.
  - EWKT `SRID=4326;POINT(lon lat)` is read longitude first.
  - An unknown CRS IRI is a type error.
- A geometry can be written inline: `FILTER(geof:sfWithin(?pt, "POLYGON((…))"^^geo:wktLiteral))`.
  Since `2.0.0-alpha.22` it can also be built with `STRDT("POLYGON((…))", geo:wktLiteral)`.
- `geo:geoJSONLiteral`, `geo:gmlLiteral` and plain strings are not read as geometries.

**Silently unbound.** As with any function (see *Extension functions* above), a call that does
not evaluate is a type error: a `FILTER` drops the row and a `BIND` leaves the variable unbound.
Measured on `2.0.0-alpha.24`, that covers:

- the GeoSPARQL 1.1 additions: `area`, `length`, `centroid`, `isEmpty`, `isSimple`,
  `dimension`, `minX` / `maxY`, `numGeometries`, `asGeoJSON` and `transform`;
- an unknown `geof:` name;
- the unit cases above.

**Spatial index.** Since `2.0.0-alpha.22`, a stream-to-static join filtered by
`geof:distance(?streamGeom, ?staticGeom, uom:metre) <= r`, with `r` a **constant**, can probe a
spatial index over the static geometries instead of scanning them
([#97](https://github.com/cqels/CQELS4J/issues/97)). Whether it does depends on the route the
query takes, not on the filter alone. With 10,000 static geometries, measured on
`2.0.0-alpha.24` (and the same classification on alpha.22):

- **These used the index:**
  - a multi-pattern `STREAM` block under `[NOW]`;
  - a single stream pattern (`STREAM A { ?id ex:pos ?pt }`) under `[RANGE 5s]`, `[TRIPLES 5]`
    or `[SLIDE 5s STEP 1s]`.
- **These scanned:**
  - the same multi-pattern block under `[RANGE 5s]`;
  - the threshold taken from a variable (`BIND(25 AS ?r)`, then `<= ?r`);
  - the indexed `[NOW]` query with an `OPTIONAL` added;
  - a static pattern with a variable predicate;
  - the single-pattern `[NOW]` query with `COUNT(*)` and `GROUP BY ?id`;
  - the nested `sfWithin(…, geof:buffer(…))` form.

Measured on `2.0.0-alpha.24` on a grid of 10,000 static points 0.0002° × 0.0001° apart, with 20
stream points under `[NOW]`, median time per element (on a shared machine; read the ratios, not
the milliseconds):

| Filter | Median per element |
|--------|--------------------|
| `geof:distance(?pt, ?pp, uom:metre) <= 25` | 1.3 ms |
| `geof:sfWithin(?pp, geof:buffer(?pt, 25, uom:metre))` | 208 ms |
| a non-geo baseline `FILTER(STR(?pp) = "none")` | 18 ms |

The scanned distance shapes took 17 to 31 ms under `[NOW]`, close to the baseline, and 103 ms under
`[RANGE 5s]`, which evaluates every element in the window again; the buffer form took about twelve
times the baseline. The alpha.23 engine gave 1.4, 200 and 13 ms in the same run.

On that fixture both geo filters return the same 240 matches, but the two forms are not exactly
equivalent: a buffer is a polygon that approximates the circle. Measured, a point 24.95 m away
is within the distance threshold but outside the 25 m buffer. Prefer the distance form, and check that
your query shape is one of those indexed above.

---

## 10. CypherQL (property-graph dialect)

The same engine accepts continuous **Cypher** queries for property-graph pattern matching over the same
streams (registered separately from CQELS-QL):

```cypher
FROM STREAM ProfileRequests [NOW]
MATCH (req:Request)-[:FOR]->(p:Person)-[:LOCATED_IN]->(c:City)
RETURN p.firstName, p.lastName, c.name
```

CypherQL reuses the streaming model with graph-traversal patterns instead of triple patterns. The
clauses come in the order shown: `FROM STREAM` first, then `MATCH`, then `RETURN`; a query that
starts with `MATCH` is a syntax error.

CypherQL accepts `[NOW]`, `[TRIPLES n]`, `[RANGE d]` and `[SLIDE d STEP s]`; the directional
`[PAST …]` / `[FUTURE …]` forms are a syntax error. Since `2.0.0-alpha.22`, `[RANGE]` and `[SLIDE]`
answer on a live stream once an element's event time passes the window's end. On alpha.20 and
alpha.21 they reported nothing until the source completed. Measured on `2.0.0-alpha.24` with
`MATCH (o:Observation) RETURN o` over elements at event times 500, 1000 and 2500 ms: under
`[RANGE 2s]` and `[SLIDE 2s STEP 1s]` nothing is reported until the element at 2500 arrives, and
then `o1` and `o2`. `[TRIPLES 2]` reports `o1` and `o2` as the second element arrives. As with
CQELS-QL, elapsed wall-clock time alone closes nothing. A variable-length relationship such as
`(a)-[:broader*1..3]->(b)` is also evaluated since `2.0.0-alpha.22`, once per window batch:
over `leaf → mid → root`, pushed as two elements under `[TRIPLES 2]`, it answers the three
pairs. `RETURN DISTINCT` needs a projected variable or property; under `[NOW]`, the same `o.type`
from two arrivals is reported twice.

Since `2.0.0-alpha.24` a CypherQL `MATCH` that puts a `STREAM s { … }` group beside a static pattern
(`FROM STATIC "g"`) joins every stream match with every static match that agrees on the shared
variables. Measured with `MATCH STREAM ticks { (t)-[:tick]->(x) }, (x)-[:cluster]->(c)`: one row,
where alpha.23 gave none because it looked up only the subject of the element's first statement.
CypherQL also has `WITH` since `2.0.0-alpha.24`, as in `WITH t, count(x) AS n WHERE n > 0`; alpha.23
gave a syntax error.

Since `2.0.0-alpha.23` CypherQL also has `OPTIONAL MATCH`, `IS NULL` / `IS NOT NULL`, and
comparisons between two values of a row, and its comparisons follow openCypher. Measured on
`2.0.0-alpha.24`, against alpha.22:

- `OPTIONAL MATCH (a)-[:FRIEND]->(f)` keeps a person with no friend, `f` absent; alpha.22 gave a
  syntax error. `WHERE f IS NULL` selects that row.
- `WHERE a.age > b.age` compares the two values; alpha.22 returned no rows.
- A comparison with `null` is unknown, so `WHERE x.v <> null` keeps no row; alpha.22 kept all four.
- A bare word on the right of a comparison is a variable, not text, so an undeclared one is
  refused.
- A query must end after its last clause: trailing `SKIP` is a syntax error, where alpha.22
  ignored it.
- A duration unit (`s`, `m`, `h`, `d`, `ms`) is a name everywhere but after a window's number, so
  a stream named `s` works; alpha.22 gave a syntax error.

Upstream now documents the dialect in `cqels-core/CYPHERQL_SPEC.md`.

---

## 11. Grammar (EBNF summary)

```ebnf
query           ::= prefixDecl* registerQuery
registerQuery   ::= 'REGISTER' 'QUERY' Name 'AS' (selectQuery | constructQuery)
selectQuery     ::= 'SELECT' selectList fromClause+ 'WHERE' whereClause
                    groupByClause? havingClause? orderByClause? limitClause?
constructQuery  ::= 'CONSTRUCT' 'ISTREAM'? '{' triplePattern* '}' fromClause+ 'WHERE' whereClause
                    -- since 2.0.0-alpha.23; one stream, registerConstructQuery only (§9)

selectList      ::= 'DISTINCT'? selectElement (','? selectElement)*
                  | 'ISTREAM' '(' 'DISTINCT'? selectElement (','? selectElement)* ')'   -- §8; case-insensitive
selectElement   ::= Var | '(' expression 'AS' Var ')'

fromClause      ::= fromStream | fromStatic | fromNamedWindow | fromNamed | fromService
fromStream      ::= 'FROM' 'STREAM' Name '[' windowSpec ']'
fromStatic      ::= 'FROM' 'STATIC'? IRIREF ('WITH' 'DEPTH' INT)? ('CACHE' duration)?
fromNamedWindow ::= 'FROM' 'NAMED' 'WINDOW' PrefixedName 'ON' Name '[' windowSpec ']'
fromNamed       ::= 'FROM' 'NAMED' IRIREF ('WITH' 'DEPTH' INT)? ('CACHE' duration)?
fromService     ::= 'FROM' 'SERVICE' IRIREF 'CACHE' duration   -- since 2.0.0-alpha.24; refused at registration (§6)

windowSpec      ::= 'NOW'
                  | 'RANGE'  duration ('FUTURE' duration)? ('STEP' duration)? emit? lateness?
                  | 'PAST'   duration ('FUTURE' duration)? ('STEP' duration)? emit? lateness?
                  | 'FUTURE' duration ('STEP' duration)? emit? lateness?
                  | 'SLIDE'  duration 'STEP' duration emit? lateness?
                  | 'TRIPLES' INT emit?
                  | 'TRIPLES' 'PAST' INT ('FUTURE' INT)? emit?
                  | 'TRIPLES' 'FUTURE' INT emit?
emit            ::= 'EMIT' ('ON_UPDATE' | 'ON_CLOSE' | 'EARLY_AND_FINAL')
lateness        ::= 'LATENESS' duration
duration        ::= INT ('ms' | 's' | 'm' | 'h' | 'd')

whereClause     ::= '{' patternGroup+ '}'
patternGroup    ::= streamPattern | windowPattern | triplePattern+
                  | filterConstraint | bindPattern | optionalPattern | unionPattern | minusPattern
streamPattern   ::= 'STREAM' Name '{' (triplePattern | streamGraph)+ '}'
streamGraph     ::= 'GRAPH' (Var | IRIREF | PrefixedName) '{' triplePattern+ '}'   -- since 2.0.0-alpha.23 (§4)
triplePattern   ::= term (predicate | path) term   -- a path (/ ^ + * ? |) runs on one route only (§9)
windowPattern   ::= 'WINDOW' PrefixedName '{' triplePattern+ '}'
filterConstraint::= 'FILTER' '(' expression ')'
                  | 'FILTER' 'NOT'? 'EXISTS' '{' (triplePattern | filterConstraint)+ '}'   -- §9
bindPattern     ::= 'BIND' '(' expression 'AS' Var ')'

seqExpression   ::= 'SEQ' '(' seqArg (';' seqArg)+ ')'        -- inside FILTER(...)
seqArg          ::= 'NOT'? Var seqQuantifier? ('AS' alias)?   -- NOT takes no quantifier (§7); AS renames the argument
seqQuantifier   ::= '+' | '*' | '?' | '{' INT '}' | '{' INT ',' INT '}'

aggregate       ::= 'COUNT' '(' ('*' | 'DISTINCT'? Var) ')' | ('SUM'|'AVG'|'MIN'|'MAX') '(' 'DISTINCT'? Var ')'
                  | 'GROUP_CONCAT' '(' 'DISTINCT'? Var (';' 'SEPARATOR' '=' STRING)? ')'
```

`minusPattern` parses and is refused at registration (§9). Since `2.0.0-alpha.23` a variable may be
named after a keyword (`?from`, `?graph`, `?select`), except `?true`, `?false` and `?as`.

---

## 12. Worked examples

**Windowed aggregation (per-group stats):**
```sparql
PREFIX ex: <http://example.org/>
REGISTER QUERY PerSensorStats AS
SELECT ?sensor (AVG(?t) AS ?avg) (MAX(?t) AS ?peak) (COUNT(*) AS ?n)
FROM STREAM Readings [RANGE 3s]
WHERE { STREAM Readings { ?sensor ex:temperature ?t . } }
GROUP BY ?sensor
```

Since `2.0.0-alpha.23` it reports one row per sensor per closed 3-second bucket; on earlier alphas
its several aggregates made it report on every arrival (§9 *Aggregates*).

**Stream–static lookup join:**
```sparql
PREFIX ex: <http://example.org/>
REGISTER QUERY EnrichRequests AS
SELECT ?person ?firstName ?city
FROM STREAM Requests [NOW]
FROM <http://example.org/graph> WITH DEPTH 1 CACHE 5m
WHERE {
  STREAM Requests { ?req ex:personIri ?person . }
  ?person ex:firstName ?firstName ; ex:city ?city .
}
```

**Named windows (short vs long baseline on one stream)** — *syntax only; not yet executable, see [§5](#5-named-windows-rsp-ql):*
```sparql
PREFIX vss: <https://covesa.global/vss#>
REGISTER QUERY SpeedVsBaseline AS
SELECT ?vehicle ?recent ?baseline
FROM NAMED WINDOW :short ON VehicleSignals [RANGE 5s]
FROM NAMED WINDOW :long  ON VehicleSignals [RANGE 60s]
WHERE {
  WINDOW :short { ?vehicle vss:Speed ?recent . }
  WINDOW :long  { ?vehicle vss:Speed ?baseline . }
}
```

**CEP sequence:**
```sparql
PREFIX ex: <http://example.org/>
REGISTER QUERY OverheatThenStall AS
SELECT ?e1
FROM STREAM MachineSignals [RANGE 30s]
WHERE {
  ?e1 ex:hasAlert ex:OverheatAlert .
  ?e2 ex:hasAlert ex:StallAlert .
  FILTER(SEQ(?e1 ; ?e2))
}
```

More are in [`playground/`](playground/) — those are all runnable and verified against this release
(the named-window snippet above is the exception: it parses but is not yet executable, see [§5](#5-named-windows-rsp-ql)).

---

## 13. Standards and references

CQELS-QL builds on and aligns with:

- **[SPARQL 1.1](https://www.w3.org/TR/sparql11-query/)** — graph query semantics.
- **[RSP-QL / W3C RSP Community Group](https://www.w3.org/community/rsp/)** — RDF stream processing model
  (windows, R/I/D stream operators, named windows).
- **[RDF-star / SPARQL-star](https://www.w3.org/2021/12/rdf-star.html)** — quoted triples (alignment target).
- **[openCypher](https://opencypher.org/)** — the CypherQL dialect.
- **[W3C SOSA/SSN](https://www.w3.org/TR/vocab-ssn/)** and **[COVESA VSS](https://covesa.global/)** —
  common stream vocabularies used in the examples.

Foundational research:

- Le-Phuoc et al., *A Native and Adaptive Approach for Unified Processing of Linked Streams and Linked
  Data* (CQELS, ISWC 2011).
- Barbieri et al., *C-SPARQL: a Continuous Query Language for RDF Data Streams* (2010).
- Dell'Aglio et al., *RSP-QL Semantics* (2014).
- Beck et al., *LARS: A Logic-based Framework for Analytic Reasoning over Streams* (directional windows).

---

*This specification tracks the `2.0.0-alpha` series and will evolve with the engine. Feedback and
contributions welcome via [issues](https://github.com/cqels/CQELS4J/issues).*
