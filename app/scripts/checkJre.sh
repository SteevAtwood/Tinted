#!/bin/sh
# Proves a jlink runtime can run the daemon: starts it in a temp home, calls every endpoint the
# app uses, and stops it. Fails on the first error. Prints no secret: the key below is fake.
#
#   scripts/checkJre.sh runtime/jre ../core/core-daemon/target/core-daemon.jar
set -eu

JRE="${1:-runtime/jre}"
JAR="${2:-../core/core-daemon/target/core-daemon.jar}"
HOME_DIR="$(mktemp -d)"
DAEMON=""
# Every way out stops the daemon, or a failed check leaves one running on a home that is gone.
trap '[ -z "$DAEMON" ] || kill "$DAEMON" 2>/dev/null || true; rm -rf "$HOME_DIR"' EXIT

"$JRE/bin/java" -Duser.home="$HOME_DIR" -jar "$JAR" > "$HOME_DIR/daemon.log" 2>&1 &
DAEMON=$!
INFO="$HOME_DIR/Library/Application Support/Tinted/daemon.json"
i=0
while [ ! -f "$INFO" ] && [ "$i" -lt 100 ]; do
  i=$((i + 1))
  sleep 0.1
done
[ -f "$INFO" ] || { echo "daemon.json did not appear"; cat "$HOME_DIR/daemon.log"; exit 1; }

PORT=$(sed -n 's/.*"port":\([0-9]*\).*/\1/p' "$INFO")
TOKEN=$(sed -n 's/.*"token":"\([^"]*\)".*/\1/p' "$INFO")
BASE="http://127.0.0.1:$PORT"
AUTH="Authorization: Bearer $TOKEN"
call() {
  curl -sS -o "$HOME_DIR/body" -w '%{http_code}' -H "$AUTH" "$@"
}
expect() {
  [ "$1" = "$2" ] || { echo "$3: got $1, wanted $2"; cat "$HOME_DIR/body"; echo; kill "$DAEMON"; exit 1; }
}

expect "$(call "$BASE/v1/health")" 200 health
expect "$(call -X POST -d '{"text":"key=AKIATINTEDFAKE234567","source":"CLIPBOARD"}' "$BASE/v1/check")" 200 check
grep -q '"action":"REDACT"' "$HOME_DIR/body" || { echo "check found nothing"; kill "$DAEMON"; exit 1; }
FP=$(sed -n 's/.*"fingerprint":"\([0-9a-f]*\)".*/\1/p' "$HOME_DIR/body")
expect "$(call -X POST -d '{"text":"key=AKIATINTEDFAKE234567","source":"CLIPBOARD"}' "$BASE/v1/redact")" 200 redact
grep -q '\[\[TINT:' "$HOME_DIR/body" || { echo "redact wrote no placeholder"; kill "$DAEMON"; exit 1; }
expect "$(call -X POST -d "{\"fingerprint\":\"$FP\"}" "$BASE/v1/allowlist")" 200 allowlist
expect "$(call "$BASE/v1/rules")" 200 rules
expect "$(call "$BASE/v1/status")" 200 status
expect "$(call --max-time 2 "$BASE/v1/events" || true)" 200 events
expect "$(call -X POST "$BASE/v1/shutdown")" 202 shutdown
wait "$DAEMON"
[ -s "$HOME_DIR/Library/Logs/Tinted/audit.jsonl" ] || { echo "no audit line written"; exit 1; }
echo "the runtime at $JRE runs the daemon: every endpoint answered"
