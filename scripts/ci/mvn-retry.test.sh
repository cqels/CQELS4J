#!/usr/bin/env bash
# Self-test for scripts/ci/bin/mvn, with a stub in place of Maven: no network, no JVM.
set -u
cd "$(dirname "$0")" || exit 1
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
mkdir "$T/bin"
# The stub counts its calls and fails with $MSG for the first $FAILS of them.
cat > "$T/bin/mvn" <<'STUB'
#!/usr/bin/env bash
n=$(( $(cat "$T/n" 2>/dev/null || echo 0) + 1 )); echo "$n" > "$T/n"
[ "$n" -le "$FAILS" ] && { echo "[ERROR] $MSG"; exit 7; }
echo "args:$(printf ' <%s>' "$@")"
STUB
chmod +x "$T/bin/mvn"
export T
fail=0
check() { # name, FAILS, MSG, expected exit, expected calls
  rm -f "$T/n"
  FAILS=$2 MSG=$3 MVN_RETRY_DELAYS="0 0" PATH="$PWD/bin:$T/bin:$PATH" mvn -q 'a b' > "$T/out" 2>/dev/null
  local rc=$? n; n=$(cat "$T/n")
  if [ "$rc" = "$4" ] && [ "$n" = "$5" ] && { [ "$rc" != 0 ] || grep -qx 'args: <-q> <a b>' "$T/out"; }
  then echo "ok:   $1"; else echo "FAIL: $1 (exit $rc, $n calls; wanted exit $4, $5 calls)"; fail=1; fi
}
X='Could not transfer artifact g:a:pom:1 from/to cqels: status code: 503'
check "success runs once"                      0 "$X" 0 1
check "a refused download is tried again"      1 "$X" 0 2
check "a refused version list is tried again"  1 "No versions available for g:a:jar:[1,2) within specified range" 0 2
check "a refused plugin prefix is tried again" 1 "Could not find goal 'list' in plugin g:p:1.0" 0 2
check "the last attempt can still succeed"     2 "$X" 0 3
check "gives up, keeping Maven's exit code"    9 "$X" 7 3
check "a compile error is not retried"         9 "COMPILATION ERROR" 7 1
check "a missing artifact is not retried"      9 "Could not find artifact g:a:jar:1" 7 1
exit $fail
