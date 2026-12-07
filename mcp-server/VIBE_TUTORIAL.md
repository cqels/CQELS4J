# Just ask: a morning at the depot with Claude and CQELS

You run a small electric fleet. Three vans, three drivers, a depot, a school zone and a
stretch of highway. You want to know when a battery runs low, who is driving where, when
someone drives badly, and whether today's missions will make it.

You won't write a query, a line of Java or a config file. You ask Claude in plain words,
and Claude drives a live CQELS stream engine for you through MCP. When you want to know
what happened under the hood, you ask that too.

This is the relaxed version. [TUTORIAL.md](TUTORIAL.md) is the reference: the exact tool
calls, queries and results for every step.

## 0. Let Claude set it up

You need JDK 17+, Maven and [Claude Code](https://claude.com/claude-code). Open Claude Code in
your CQELS4J checkout and say:

> Build the MCP server in mcp-server/, run its smoke test, and connect it to Claude Code as
> cqels-fleet.

Claude builds the jar, runs the smoke test (it ends with `SMOKE OK`) and registers the server.
Claude Code connects new servers when a session starts, so type `/mcp` and connect
`cqels-fleet`, or start a new session.

Claude asks before each tool call. To let it work without asking, say:

> Allow every cqels-fleet tool in this project's settings.

Using Claude Desktop instead? The [reference tutorial](TUTORIAL.md#claude-desktop) shows its
config.

## 1. Look around

> Give me a quick tour of the cqels-fleet world. Keep it short.

You'll meet:

| Van | Driver | Route | Battery it needs for the next duty |
|---|---|---|---|
| EV-7Q2 | Alice | Route-D | 35 % |
| EV-3K8 | Bob | Route-D | 50 % |
| EV-9TZ | Carol | Route-B | 20 % |

Plus two charging stations, three zones with speed limits (depot, school, highway) and a
traffic sensor. That is the whole world: 43 facts. Ask *"show me all of it"* if you're curious.

## 2. Who needs a charger?

The engine can watch a stream of readings and react to each one as it arrives. Tell it what
to watch first, then play the readings:

> Keep an eye on battery levels and shout if any vehicle drops below 20 %. Then play these
> readings, one second apart from 9:00 this morning: EV-7Q2 at 64 %, EV-3K8 at 18.5 %, EV-9TZ
> at 41 %, EV-7Q2 at 12 %, EV-3K8 at 27.5 %. Who needs a charger?

Two alerts fire: **EV-3K8 at 18.5 %** and **EV-7Q2 at 12 %**.

The watch reacts to each reading on its own; it doesn't track the latest level. So Claude will
likely add that EV-3K8 bounced back to 27.5 %, and that only **EV-7Q2** still needs a charger.

## 3. Who's driving?

Readings only say which van they came from. The world knows the rest:

> Now watch speeds too, and for every speed reading tell me who's driving and which route
> they're on. Play: EV-7Q2 at 52 km/h, EV-3K8 at 64, EV-9TZ at 48.

| Van | km/h | Driver | Route |
|---|---|---|---|
| EV-7Q2 | 52 | Alice | Route-D |
| EV-3K8 | 64 | Bob | Route-D |
| EV-9TZ | 48 | Carol | Route-B |

Each reading is joined to the stored facts the moment it arrives.

## 4. Where is everyone?

> Where is everyone? Check each vehicle's location against the zones in the world. EV-7Q2 is
> at POINT(2 2), EV-9TZ at POINT(20 20), EV-3K8 at POINT(45 1).

- **EV-7Q2** is in the depot *and* the school zone. The two zones share an outline, which is
  either a quirk of the sample world or a school right next to the depot.
- **EV-3K8** is on the highway.
- **EV-9TZ** is in no zone.

Positions are longitude then latitude, in degrees.

## 5. How fast, on average?

Some questions are about a stretch of time, not a single reading:

> On a fresh stream, keep a running average and peak speed per vehicle over the last 10
> seconds. Play: EV-7Q2 52 at 9:00:00, EV-3K8 64 at 9:00:01, EV-7Q2 58 at 9:00:03, EV-3K8 71
> at 9:00:04, EV-7Q2 61 at 9:00:06, EV-3K8 69 at 9:00:08.

The running figures update with every reading. The last ones:

- **EV-7Q2** averages 57 km/h, peak 61.
- **EV-3K8** averages 68 km/h, peak 71.

Want a tidy report instead, once per 10-second block?

> Also give me a report once per 10-second block, then send EV-7Q2 at 40 km/h at 9:00:11.

A block reports only once it's over, so nothing comes until the 9:00:11 reading closes the
9:00:00–9:00:10 block. Then you get one row per van, with the same figures as above. The running
figures have moved on by then: EV-7Q2's 52 km/h has aged out, so it now averages 53.

## 6. Spot road rage

The engine also finds *patterns*: this, then that, within a time limit.

> Watch for road rage: a sudden speed drop followed by a speed spike within 30 seconds. Then
> play a spike at 9:05:00, a drop at 9:05:01 and a spike at 9:05:02.

One match: **the drop at 9:05:01 followed by the spike at 9:05:02**. The first spike doesn't
count, because nothing dropped before it.

Order matters here. A pattern watch only sees what arrives after you set it up, so always ask
for the watch before you play the events.

## 7. Catch broken sensor data

> Make sure every observation on the telemetry stream carries a value, and tell me when one
> doesn't. Then send one observation with a value and one without.

Claude sets up a standing rule (a SHACL shape). The observation with a value passes. The one
without is flagged: **missing a result, needs at least one**.

## 8. Will today's missions make it?

Now a little logic:

> On a new stream called "mission", flag vehicles whose state of charge is below the battery
> they need for their next duty. A flagged vehicle's mission is at risk unless it is plugged
> in. Push the reserves for EV-7Q2 (35) and EV-3K8 (50), push that EV-3K8 is charging at the
> depot-north station, then play state-of-charge readings EV-7Q2 62, EV-3K8 42, EV-7Q2 28.

- **Needs charge:** EV-3K8 (42 < 50) and EV-7Q2 (28 < 35).
- **Mission at risk:** EV-7Q2 only. EV-3K8 needs charge, but it's already plugged in.

"Unless it is plugged in" is the interesting part: the engine concludes something from a fact
being *absent*. Claude writes this as a small answer-set (ASP) program. Two things it has to
get right, and you can remind it if it doesn't:

- The rules see only what's pushed on the stream, not the stored world. That's why the prompt
  pushes the reserves.
- The rules compare values as text, so "9" is *not* below "35". Claude works around it, for
  example by padding to three digits ("042" < "050") or by spelling out a small table of
  percentages. If a van with plenty of charge gets flagged, ask Claude to check how the rules
  compare numbers.

The results trickle in over a second or two. If only one van shows up, say *"check again"*.

## 9. Teach it a new word

> Remember that a DepotVehicle is a kind of vsso Vehicle, and that EV-5XR is a DepotVehicle.
> Turn on RDFS reasoning and list every vehicle.

Four vehicles: the three you know, plus **EV-5XR**. Nobody said EV-5XR is a vehicle; the
engine worked it out. Ask the same question with reasoning off and you get three.

## 10. Make it remember

Claude can use the engine as its own memory:

> Remember that EV-3K8 plugged in at Depot North at 9:10:02 this morning.

> Save a procedure called vehicle-profile that looks up a vehicle's driver, route and battery
> reserve.

> Run vehicle-profile for EV-9TZ.

The last one answers **Carol, Route-B, 20**. Later, *"what happened to EV-3K8 today?"* brings
the plug-in event back.

Everything is forgotten when the server restarts, unless you ask Claude to give the server a
place to keep it. Do that *before* you store anything:

> Re-register cqels-fleet with CQELS_FLEET_STORE_DIR set to ~/.cqels-fleet, keeping everything
> else the same.

Then reconnect it from `/mcp`.

## 11. Vibe-code a demo

Everything so far ran live in the engine. When you want something you can keep, rerun and
share, ask Claude to write it down as code:

> Turn this morning's battery watch, with the same five readings, into a new playground demo
> called LowBatteryMorning, next to HelloCqels. Run it and show me the output.

In the same chat, Claude knows which watch you mean. In a new one, describe it: *"alert below
20 %, readings one second apart from 9:00: …"*.

Claude reads [`HelloCqels`](../playground/src/main/java/org/cqels/playground/basics/HelloCqels.java),
writes the new demo in the same style and runs it with Maven. It prints each reading as it goes
in, and the same two alerts as step 2:

```
push: 2026-12-06T09:00:01Z  EV-3K8 SoC = 18.5 %
  LOW BATTERY -> EV-3K8 at 18.5 %
```

Your demo's wording will differ; Claude writes it fresh each time. To make sure it keeps working:

> Add its expected output so DemoOutputTest checks it, and run the tests.

Every demo has a file of expected output, and the test runs them all and compares (about a
minute).

The [playground README](../playground/README.md) lists all 40 demos. *"Run
ComplexEventPattern and explain what it printed"* is a good way to explore them.

## Play with it

You've seen the basics. Now change things and see what happens:

- *"Lower the battery alarm to 15 % and replay the same readings."*
- *"Make up 20 realistic readings for the morning rush and play them."*
- *"Ask the Cypher way: return every observation node on telemetry."*
- *"Which of my watches are still running? Stop the speed ones."*
- *"Show me the query you registered for road rage, and explain it line by line."*

## When something looks off

| You see | Say |
|---|---|
| An empty answer right after playing readings | *"Check again."* Results arrive a moment after the readings. |
| A number filter that never fires | *"Send the numbers as numbers, not text."* |
| A pattern that never matches | *"Set up the watch first, then play the events again."* |
| A per-block or long-window report stays empty | It reports when its window ends. *"Send one more reading after the block ends,"* or *"report each reading as it arrives."* |
| The same row many times | That's a running figure updating. *"Just give me the latest per vehicle."* |
| Claude can't see cqels-fleet | Type `/mcp` and connect it, or start a new session. |
| Tools hang after a rebuild | A rebuild rewrites the jar the server is running from. Reconnect from `/mcp`. |

## A few things Claude can't do here

The MCP server doesn't cover every playground demo:

- A stream query can't build new graphs (CONSTRUCT).
- The extra functions of the `ChargerRangeFilter` demo, such as haversine distance, aren't in the
  server. The standard GeoSPARQL distance (`geof:distance`) works.
- There are no RETE rules and no truth maintenance.
- Replaying a whole message log in Turtle, TriG, JSON-LD or SSE, as the `MessageLogReplay` and
  `MessageStreamOverSse` demos do, doesn't carry over. Claude sends readings one by one instead.

For those, ask Claude to run the Java demo instead (step 11). The
[reference tutorial](TUTORIAL.md#6-what-does-not-carry-over) has the details.
