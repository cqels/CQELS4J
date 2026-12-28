#!/usr/bin/env bash
# Container smoke test: builds the image from ../Dockerfile and checks what a container
# changes about the endpoint, which scripts/smoke.sh (the bare jar on loopback) cannot see.
# Every run command README.md § "Run in Docker" recommends is exercised here:
#
#   1. `docker run` with no options refuses to start (exit 2). The image binds 0.0.0.0, so
#      the launcher's non-loopback rule applies; the image must fail closed, not serve.
#   2. With a token: 401 without it, 200 with it, over the seeded fleet; the process is not
#      root; `docker stop` ends it with exit 143 (SIGTERM reached the JVM as PID 1 and its
#      shutdown hook ran) rather than 137 (killed after the grace period).
#   3. The loopback-only, no-token mode: answers through a port published on 127.0.0.1, and
#      still refuses a foreign Host header (the DNS-rebinding check survives the container).
#   4. A named volume at /data with CQELS_SPARQL_STORE_PATH=/data is writable by the
#      non-root user, and an update survives a stop and a fresh container.
#
# Usage: scripts/docker-smoke.sh   (needs docker and curl; IMAGE overrides the tag)

set -u
cd "$(dirname "$0")/.." || exit 1

IMAGE=${IMAGE:-cqels-sparql-endpoint:smoke}
TOKEN="smoke-$$-$RANDOM"
VOL="cqels-sparql-smoke-$$"
# Every container this run creates carries this label, and cleanup removes by label rather
# than by remembered ID. Remembering IDs leaks: a signal arriving after the daemon has
# created a container but before `docker run -d` has printed its ID runs the EXIT trap with
# that container unknown, leaving it running (and, in the durable-store step, holding the
# volume so it cannot be removed either). The label is on the container from creation.
LABEL="org.cqels.sparql-smoke=$$-$RANDOM"

cleanup() {
  local ids; ids=$(docker ps -aq --filter "label=$LABEL" 2>/dev/null)
  # shellcheck disable=SC2086  # one word per container ID
  [ -z "$ids" ] || docker rm -f $ids >/dev/null 2>&1
  docker volume rm -f "$VOL" >/dev/null 2>&1
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

echo "building $IMAGE ..."
# The build downloads the base images and every dependency afresh, so a repository refusing a
# request (429, 503) or dropping it fails it now and then. Those failures are tried again
# ("No versions available" is how Maven reports a refused version list); a compile error is
# not. The Dockerfile's cache mount keeps what did arrive. Maven's reason is printed on
# failure: `docker build -q` hid it.
BUILD_LOG=$(mktemp)
REFUSED='Could not transfer artifact|No versions available for|failed to do request'
REFUSED="$REFUSED|unexpected status .*: (429|50[0-9])( |$)"
for delay in 30 60 last; do
  docker build --progress=plain -t "$IMAGE" . >"$BUILD_LOG" 2>&1 && break
  if [ "$delay" = last ] || ! grep -qE "$REFUSED" "$BUILD_LOG"; then
    tail -40 "$BUILD_LOG"; rm -f "$BUILD_LOG"; echo "FAIL: docker build"; exit 1
  fi
  echo "a download failed; building again in $delay s"
  sleep "$delay"
done
rm -f "$BUILD_LOG"

fail=0
ok()  { echo "ok:   $1"; }
bad() { echo "FAIL: $1"; fail=1; }

# A transport failure must fail the check, not just leave a status behind: curl still prints
# %{http_code} when the body is cut short (exit 18) or the deadline hits mid-body (exit 28),
# and a truncated body can already contain the needle. So a non-zero curl exit replaces the
# status with "curl-exit-N", which no check accepts.
req() { # url, [curl args...] -> sets STATUS and BODY
  local tmp rc; tmp=$(mktemp)
  STATUS=$(curl -s -o "$tmp" -w '%{http_code}' --connect-timeout 10 --max-time 60 "$@"); rc=$?
  [ $rc -eq 0 ] || STATUS="curl-exit-$rc"
  BODY=$(cat "$tmp"); rm -f "$tmp"
}

# start [docker run options...] -> sets CID and URL (the published loopback port), or fails.
start() {
  CID=$(docker run -d --label "$LABEL" -p 127.0.0.1::8089 "$@" "$IMAGE") || { bad "docker run $*"; return 1; }
  for _ in $(seq 1 120); do
    docker logs "$CID" 2>/dev/null | grep -q '^listening on ' && break
    [ "$(docker inspect -f '{{.State.Running}}' "$CID")" = true ] || {
      bad "container exited before listening:"; docker logs "$CID" 2>&1 | tail -5; return 1; }
    sleep 1
  done
  docker logs "$CID" 2>/dev/null | grep -q '^listening on ' || { bad "no 'listening on' line within 120 s"; return 1; }
  local port; port=$(docker port "$CID" 8089/tcp | sed -n 's/^127\.0\.0\.1://p' | head -1)
  URL="http://127.0.0.1:$port/sparql"
}

# stop_graceful <desc>: docker stop, then require exit 143 (SIGTERM handled by the JVM).
stop_graceful() {
  docker stop -t 30 "$CID" >/dev/null
  local rc; rc=$(docker inspect -f '{{.State.ExitCode}}' "$CID")
  [ "$rc" = 143 ] && ok "$1: docker stop ends the JVM by SIGTERM (exit 143)" \
                  || bad "$1: docker stop exit code $rc, wanted 143 (137 = killed, shutdown hook skipped)"
}

ASK_FLEET='ASK { <https://example.org/fleet/vehicle/EV-7Q2> <https://covesa.global/fleet#assignedDriver> ?d }'

# 1. fail closed. Detached with a deadline, not `docker run --rm` in the foreground: if the
#    image ever regressed to serving, a foreground run would never return and the job would
#    hang until CI's timeout instead of failing here.
CID=$(docker run -d --label "$LABEL" "$IMAGE") || { echo "FAIL: docker run"; exit 1; }
for _ in $(seq 1 60); do
  [ "$(docker inspect -f '{{.State.Running}}' "$CID")" = true ] || break
  sleep 1
done
if [ "$(docker inspect -f '{{.State.Running}}' "$CID")" = true ]; then
  bad "no token and no opt-in: still running after 60 s, wanted a refusal"
else
  rc=$(docker inspect -f '{{.State.ExitCode}}' "$CID")
  if [ "$rc" = 2 ] && docker logs "$CID" 2>&1 | grep -q 'refusing to start'; then
    ok "no token and no opt-in: refuses to start (exit 2)"
  else
    bad "no token and no opt-in: exit $rc, wanted 2 with 'refusing to start'"
  fi
fi

# 2. token mode
if start -e CQELS_SPARQL_AUTH_TOKEN="$TOKEN" -e CQELS_SPARQL_SEED_FLEET=true; then
  req "$URL" -G --data-urlencode "query=$ASK_FLEET"
  [ "$STATUS" = 401 ] && ok "token mode: no token -> 401" || bad "token mode: no token -> $STATUS, wanted 401"
  req "$URL" -G -H "Authorization: Bearer $TOKEN" --data-urlencode "query=$ASK_FLEET"
  { [ "$STATUS" = 200 ] && printf '%s' "$BODY" | grep -qF '"boolean" : true'; } \
    && ok "token mode: ASK over the seeded fleet -> true" || bad "token mode: ASK -> $STATUS $BODY"
  # Require the exact uid the Dockerfile creates and the README names: a failed `docker exec`
  # leaves uid empty, which a mere "not 0" test would pass.
  if uid=$(docker exec "$CID" id -u) && [ "$uid" = 10001 ]; then
    ok "runs as uid 10001, not root"
  else
    bad "runs as uid '${uid:-?}', wanted 10001"
  fi
  stop_graceful "token mode"
fi

# 3. loopback-only, no token
if start -e CQELS_SPARQL_ALLOW_UNAUTHENTICATED_REMOTE=true -e CQELS_SPARQL_SEED_FLEET=true; then
  req "$URL" -G --data-urlencode "query=$ASK_FLEET"
  { [ "$STATUS" = 200 ] && printf '%s' "$BODY" | grep -qF '"boolean" : true'; } \
    && ok "loopback mode: ASK through 127.0.0.1 -> true" || bad "loopback mode: ASK -> $STATUS $BODY"
  req "$URL" -G -H 'Host: rebind.example' --data-urlencode "query=$ASK_FLEET"
  [ "$STATUS" = 403 ] && ok "loopback mode: foreign Host -> 403" || bad "loopback mode: foreign Host -> $STATUS, wanted 403"
fi

# 4. durable store on a named volume
docker volume create "$VOL" >/dev/null
DURABLE="-e CQELS_SPARQL_AUTH_TOKEN=$TOKEN -e CQELS_SPARQL_UPDATE_ENABLED=true -e CQELS_SPARQL_STORE_PATH=/data -v $VOL:/data"
# shellcheck disable=SC2086  # DURABLE is a word list on purpose; none of its words contain spaces
if start $DURABLE; then
  req "$URL" -H "Authorization: Bearer $TOKEN" --data-urlencode 'update=INSERT DATA { <urn:cqels:smoke> <urn:cqels:p> "persisted" }'
  [ "$STATUS" = 204 ] && ok "durable store: update as the non-root user, on the volume -> 204" \
                      || bad "durable store: update -> $STATUS, wanted 204: $BODY"
  stop_graceful "durable store"
  # shellcheck disable=SC2086
  if start $DURABLE; then
    req "$URL" -G -H "Authorization: Bearer $TOKEN" --data-urlencode 'query=ASK { <urn:cqels:smoke> <urn:cqels:p> "persisted" }'
    { [ "$STATUS" = 200 ] && printf '%s' "$BODY" | grep -qF '"boolean" : true'; } \
      && ok "durable store: the update survives a new container" || bad "durable store: after restart -> $STATUS $BODY"
  fi
fi

[ $fail -eq 0 ] && echo "docker-smoke: all checks passed" || { echo "docker-smoke: FAILED"; exit 1; }
