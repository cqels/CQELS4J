#!/usr/bin/env bash
# Tests how smoke.sh FAILS: at once, with the server's own error, leaving no process behind.
# A stub `java` stands in for the server, so this needs no build; the last case gives the real
# java a file that is not a jar.
#
# Usage: scripts/smoke.test.sh

set -u
cd "$(dirname "$0")/.." || exit 1
WORK=$(mktemp -d) || exit 1
trap 'rm -rf "$WORK"' EXIT
ok()  { echo "ok:   $1"; }
bad() { echo "FAIL: $1"; sed 's/^/      | /' "$2"; }

mkdir "$WORK/bin"
cat > "$WORK/bin/java" <<'STUB'
#!/usr/bin/env bash
echo $$ > "$STUB_PID"
frame() { printf '{"jsonrpc":"2.0","id":%s,"result":{"serverInfo":{"name":"cqels-fleet-mcp"}}}\n' "$1"; }
case $STUB_MODE in
  dies-at-once)  echo "stub: cannot open the store" >&2; exit 7 ;;
  dies-midway)   read -r _; frame 1; read -r _; echo "stub: out of luck" >&2; exit 9 ;;
  never-answers) echo "stub: up, and silent" >&2; exec sleep 300 ;;
  wrong-answers) while read -r line; do
                   id=$(sed -n 's/.*"id":\([0-9]*\).*/\1/p' <<<"$line"); [ -n "$id" ] && frame "$id"
                 done
                 echo "stub: stdin closed" >&2 ;;
  ignores-eof)   trap '' TERM
                 while read -r line; do
                   id=$(sed -n 's/.*"id":\([0-9]*\).*/\1/p' <<<"$line"); [ -n "$id" ] && frame "$id"
                 done
                 while :; do sleep 1; done ;;
esac
STUB
chmod +x "$WORK/bin/java"
touch "$WORK/stub.jar"

# mode, longest it may take (s), smoke timeout (s), then every text the output must hold
check() {
  local mode=$1 limit=$2 timeout=$3 began=$SECONDS out=$WORK/$1.out pid=$WORK/$1.pid rc took text missing=
  shift 3
  : > "$pid"
  STUB_MODE=$mode STUB_PID=$pid PATH="$WORK/bin:$PATH" SMOKE_JAR=$WORK/stub.jar \
    SMOKE_TIMEOUT=$timeout SMOKE_EXIT_WAIT=2 scripts/smoke.sh > "$out" 2>&1
  rc=$?; took=$((SECONDS - began))
  for text in "$@" "SMOKE FAILED"; do grep -qF -- "$text" "$out" || missing="$missing [$text]"; done
  if   [ "$rc" -ne 1 ];          then bad "$mode: exit status $rc, wanted 1" "$out"
  elif [ -n "$missing" ];        then bad "$mode: the output lacks$missing" "$out"
  elif [ "$took" -gt "$limit" ]; then bad "$mode: took $took s, wanted at most $limit" "$out"
  elif running "$pid";           then bad "$mode: the server is still running" "$out"
  else ok "$mode: failed in $took s with the server's stderr, nothing left running"
  fi
}

running() { # pid file; a stub that never started is a broken test, not a stopped server
  [ -s "$1" ] || { echo "(the stub never started)"; return 0; }
  kill -0 "$(cat "$1")" 2>/dev/null
}

interrupted() {
  local out=$WORK/int.out pid=$WORK/int.pid smoke rc
  : > "$pid"
  STUB_MODE=never-answers STUB_PID=$pid PATH="$WORK/bin:$PATH" SMOKE_JAR=$WORK/stub.jar \
    scripts/smoke.sh > "$out" 2>&1 &
  smoke=$!
  for _ in $(seq 1 50); do [ -s "$pid" ] && break; sleep 0.1; done
  kill -TERM "$smoke"; wait "$smoke"; rc=$?
  if   [ "$rc" -ne 143 ]; then bad "interrupted: exit status $rc, wanted 143" "$out"
  elif running "$pid";    then bad "interrupted: the server is still running" "$out"
  else ok "interrupted: nothing left running"
  fi
}

not_a_jar() { # the real java
  local out=$WORK/jar.out began=$SECONDS rc
  command -v java >/dev/null 2>&1 || { echo "skip: no java for the case of a file that is not a jar"; return; }
  SMOKE_JAR=$WORK/stub.jar scripts/smoke.sh > "$out" 2>&1; rc=$?
  if [ "$rc" -eq 1 ] && grep -qi "jarfile" "$out" && [ $((SECONDS - began)) -le 10 ]; then
    ok "a file that is not a jar: failed in $((SECONDS - began)) s with java's own message"
  else
    bad "a file that is not a jar: exit status $rc after $((SECONDS - began)) s" "$out"
  fi
}

# Mostly waiting, so all at once; each has its own files.
check dies-at-once   5 90 "exited (status 7) before answering request 1" "stub: cannot open the store" > "$WORK/r1" &
check dies-midway    5 90 "exited (status 9) before answering request 2" "stub: out of luck" '"id":1'  > "$WORK/r2" &
check never-answers 10  2 "no answer to request 1 within the 2 s" "stub: up, and silent"               > "$WORK/r3" &
check wrong-answers 15 90 "FAIL: FIRST zero-delay call sees the seed (alice)" "stub: stdin closed"     > "$WORK/r4" &
check ignores-eof   25 90 "got none: still running after 2 s"                                          > "$WORK/r5" &
interrupted > "$WORK/r6" &
not_a_jar   > "$WORK/r7" &
wait
cat "$WORK"/r[1-7]

if [ "$(cat "$WORK"/r[1-7] | grep -cE '^(ok|skip):')" -eq 7 ]; then
  echo "smoke.test: all checks passed"
else
  echo "smoke.test: FAILED"; exit 1
fi
