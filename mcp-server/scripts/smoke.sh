#!/usr/bin/env bash
# Stdio smoke test for the embedded CQELS MCP server + the V2G fleet seed.
#
# Drives one JSON-RPC session through: initialize -> query (SPARQL over the SEEDED fleet
# world, sent as the FIRST tools/call in the SAME write as the initialized notification —
# zero delay — proving the seed is in place before the server accepts requests, not racing
# it) -> tools/list -> resources/list -> prompts/list -> recall_memory (pattern recall over
# the seed) -> store_memory -> create_stream -> register_stream_query (a [NOW] speeding
# monitor) -> push_stream_events (three typed speed readings as RDF-Messages nquads) ->
# recall_memory(queryId) drain -> forget_stream_query.
# Then closes stdin, as a client does when it is done, and asserts that the server exits by
# itself with status 0 and removes its temp store; then asserts expected substrings, and that
# stdout carried ONLY JSON-RPC frames.
#
# A server that exits early fails the test at once, and one that stops answering within
# SMOKE_TIMEOUT; both print the server's stderr and the transcript. scripts/smoke.test.sh tests that.
#
# Usage: scripts/smoke.sh   (builds target/cqels-mcp-server.jar if missing)
#        SMOKE_TRANSCRIPT=/path/to/file scripts/smoke.sh   keeps the raw JSON-RPC transcript
#        SMOKE_JAR=/path/to/jar scripts/smoke.sh           tests another jar
#        SMOKE_TIMEOUT=45 scripts/smoke.sh                 seconds the whole session may take
#        SMOKE_EXIT_WAIT=15 scripts/smoke.sh               seconds to exit after stdin closes

set -u
TRANSCRIPT_COPY=${SMOKE_TRANSCRIPT:-}
case $TRANSCRIPT_COPY in ''|/*) ;; *) TRANSCRIPT_COPY=$PWD/$TRANSCRIPT_COPY ;; esac
JAR=${SMOKE_JAR:-target/cqels-mcp-server.jar}
case $JAR in /*) ;; *) [ -n "${SMOKE_JAR:-}" ] && JAR=$PWD/$JAR ;; esac
cd "$(dirname "$0")/.." || exit 1

if [ -z "${SMOKE_JAR:-}" ] && [ ! -f "$JAR" ]; then
  echo "building $JAR ..."
  mvn -q package || exit 1
fi

WORK=$(mktemp -d) || exit 1
OUT=$WORK/stdout
ERR=$WORK/stderr
SRV=
# shellcheck disable=SC2329  # called by the EXIT trap
cleanup() {
  if [ -n "$SRV" ]; then
    kill "$SRV" 2>/dev/null
    # SIGTERM first, so the server can clean up; never leave it behind if that does not work
    for _ in 1 2 3 4 5 6 7 8 9 10; do kill -0 "$SRV" 2>/dev/null || break; sleep 0.5; done
    kill -9 "$SRV" 2>/dev/null
    wait "$SRV" 2>/dev/null
  fi
  [ -n "$TRANSCRIPT_COPY" ] && cp "$OUT" "$TRANSCRIPT_COPY" 2>/dev/null
  rm -rf "$WORK"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

EV=https://example.org/fleet/vehicle/EV-7Q2
VSS_SPEED=https://covesa.global/vss#Speed
XSD_INT=http://www.w3.org/2001/XMLSchema#integer

DEADLINE=$((SECONDS + ${SMOKE_TIMEOUT:-45}))

diagnose() {
  echo "--- transcript (stdout), last 20 lines"; tail -n 20 "$OUT" | cut -c1-500
  echo "--- server stderr, last 60 lines";       tail -n 60 "$ERR"
  echo "SMOKE FAILED"
}

# The server is a plain background job reading a FIFO. Its pid is then ours to check and to stop,
# and this script decides when its stdin closes (fd 3; opened read-write so that opening it does not
# wait for the server, and a dead server does not kill the script with SIGPIPE).
mkfifo "$WORK/stdin" && mkdir "$WORK/tmp" || exit 1
: > "$OUT"
exec 3<>"$WORK/stdin"
java -Djava.io.tmpdir="$WORK/tmp" -jar "$JAR" < "$WORK/stdin" > "$OUT" 2> "$ERR" 3>&- &
SRV=$!

send() { printf '%s\n' "$@" >&3; }

await() { # id — wait for the response, and fail at once if it can no longer come
  until grep -q "\"id\":$1[,}]" "$OUT"; do
    if ! kill -0 "$SRV" 2>/dev/null; then
      wait "$SRV"; local rc=$?
      SRV=
      echo "FAIL: the server exited (status $rc) before answering request $1"
      diagnose; exit 1
    fi
    if [ "$SECONDS" -ge "$DEADLINE" ]; then
      echo "FAIL: no answer to request $1 within the ${SMOKE_TIMEOUT:-45} s the session may take"
      diagnose; exit 1
    fi
    sleep 0.1
  done
}

send '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"smoke","version":"1.0"}}}'
await 1
# -- race-proof check: the seeded-world SPARQL is the FIRST tools/call, written in the SAME
#    printf as the initialized notification (no wait between them) — the launcher seeds the
#    RDF store BEFORE the server starts, so even a zero-delay first call must see the fleet --
send '{"jsonrpc":"2.0","method":"notifications/initialized"}' \
     '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"query","arguments":{"query":"SELECT ?v ?d WHERE { ?v <https://covesa.global/fleet#assignedDriver> ?d }","language":"sparql"}}}'
await 2
# -- discovery: the full published surface ---------------------------------------------------
send '{"jsonrpc":"2.0","id":3,"method":"tools/list"}';     await 3
send '{"jsonrpc":"2.0","id":4,"method":"resources/list"}'; await 4
send '{"jsonrpc":"2.0","id":5,"method":"prompts/list"}';   await 5
# -- the seed is also visible to recall_memory pattern recall (long-term memory graph) --------
send '{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"recall_memory","arguments":{"pattern":{"subject":"'"$EV"'"}}}}'
await 6
# -- store_memory: add a fact on top of the seed ----------------------------------------------
send '{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"store_memory","arguments":{"facts":[{"subject":"'"$EV"'","predicate":"https://covesa.global/fleet#status","object":"in-service"}]}}}'
await 7
send '{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"recall_memory","arguments":{"pattern":{"subject":"'"$EV"'","predicate":"https://covesa.global/fleet#status"}}}}'
await 8
# -- streaming: create -> register -> push -----------------------------------------------------
send '{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"create_stream","arguments":{"stream":"telemetry"}}}'
await 9
send '{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"register_stream_query","arguments":{"queryId":"speeding","query":"PREFIX vss: <https://covesa.global/vss#> SELECT ?vehicle ?kmh FROM STREAM telemetry [NOW] WHERE { STREAM telemetry { ?vehicle vss:Speed ?kmh } FILTER(?kmh > 120) }"}}}'
await 10
# three speed readings as one call — typed integers via the RDF-Messages nquads body ---------
send '{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"push_stream_events","arguments":{"stream":"telemetry","events":[{"nquads":"<'"$EV"'> <'"$VSS_SPEED"'> \"135\"^^<'"$XSD_INT"'> ."},{"nquads":"<https://example.org/fleet/vehicle/EV-3K8> <'"$VSS_SPEED"'> \"90\"^^<'"$XSD_INT"'> ."},{"nquads":"<https://example.org/fleet/vehicle/EV-9TZ> <'"$VSS_SPEED"'> \"128\"^^<'"$XSD_INT"'> ."}]}}}'
await 11
sleep 2   # the matches are buffered after the push has been answered
# -- drain the standing query's buffered matches, then stop it --------------------------------
send '{"jsonrpc":"2.0","id":12,"method":"tools/call","params":{"name":"recall_memory","arguments":{"queryId":"speeding"}}}'
await 12
send '{"jsonrpc":"2.0","id":13,"method":"tools/call","params":{"name":"forget_stream_query","arguments":{"queryId":"speeding"}}}'
await 13

# The client is done: it closes stdin, and the server must go away by itself.
has_store() { compgen -G "$WORK/tmp/cqels-fleet-store-*" > /dev/null; }
if has_store; then had_store=1; else had_store=0; fi
exec 3>&-
EXIT_WAIT=${SMOKE_EXIT_WAIT:-15}
for _ in $(seq 1 $((EXIT_WAIT * 10))); do kill -0 "$SRV" 2>/dev/null || break; sleep 0.1; done
if kill -0 "$SRV" 2>/dev/null; then
  exit_status="none: still running after $EXIT_WAIT s"
else
  wait "$SRV"; exit_status=$?
  SRV=
fi

fail=0
assert_contains() { # desc, needle [, line-filter]
  local desc=$1 needle=$2 filter=${3:-}
  if [ -n "$filter" ]; then
    if grep -F -- "$filter" "$OUT" | grep -qF -- "$needle"; then echo "ok:   $desc"; else echo "FAIL: $desc (missing: $needle)"; fail=1; fi
  else
    if grep -qF -- "$needle" "$OUT"; then echo "ok:   $desc"; else echo "FAIL: $desc (missing: $needle)"; fail=1; fi
  fi
}

assert_contains "initialize returned the server info"          "cqels-fleet-mcp"                '"id":1'
assert_contains "FIRST zero-delay call sees the seed (alice)"  "alice"                          '"id":2'
assert_contains "FIRST zero-delay call sees the seed (bob)"    "bob"                            '"id":2'
assert_contains "FIRST zero-delay call sees the seed (carol)"  "carol"                          '"id":2'
assert_contains "tools/list includes store_memory"             '"name":"store_memory"'          '"id":3'
assert_contains "tools/list includes register_stream_query"    '"name":"register_stream_query"' '"id":3'
assert_contains "tools/list includes watch_invariant"          '"name":"watch_invariant"'       '"id":3'
assert_contains "resources/list includes engine status"        "cqels://engine/status"          '"id":4'
assert_contains "prompts/list is non-empty"                    '"name"'                         '"id":5'
assert_contains "pattern recall sees the seeded vehicle"       "assignedDriver"                 '"id":6'
assert_contains "store_memory stored the new fact"             "Stored 1 facts"                 '"id":7'
assert_contains "pattern recall sees the stored fact"          "in-service"                     '"id":8'
assert_contains "create_stream created the stream"             "Created stream 'telemetry'"     '"id":9'
assert_contains "register_stream_query registered 'speeding'"  '\"queryId\":\"speeding\"'       '"id":10'
assert_contains "push_stream_events pushed the readings"       "3"                              '"id":11'
assert_contains "drain surfaced the 135 km/h speeder"          "135"                            '"id":12'
assert_contains "drain surfaced the 128 km/h speeder"          "128"                            '"id":12'
if grep -- '"id":12' "$OUT" | grep -qF 'EV-3K8'; then
  echo "FAIL: 90 km/h reading (EV-3K8) leaked past FILTER(?kmh > 120)"; fail=1
else
  echo "ok:   90 km/h reading filtered out"
fi
assert_contains "forget_stream_query stopped the query"        '\"status\":\"forgotten\"'       '"id":13'
# stdout purity: every stdout line must be a JSON-RPC frame — logs belong on stderr.
if grep -qv '^{' "$OUT"; then
  echo "FAIL: stdout carried non-JSON bytes (protocol corruption)"; fail=1
else
  echo "ok:   stdout carried only JSON-RPC frames"
fi

if [ "$exit_status" = 0 ]; then
  echo "ok:   the server exited by itself once stdin was closed"
else
  echo "FAIL: closing stdin should end the server with status 0 (got $exit_status)"; fail=1
fi
if [ "$had_store" -eq 1 ] && ! has_store; then
  echo "ok:   the per-launch temp store was removed"
else
  echo "FAIL: the per-launch temp store was not there during the session, or is still there"; fail=1
fi

if [ "$fail" -eq 0 ]; then echo "SMOKE OK"; else diagnose; fi
exit "$fail"
