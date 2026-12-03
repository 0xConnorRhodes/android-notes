#!/usr/bin/env bash
# notes fresh-install-sync: a fresh install (pm clear, empty vault)
# pointed at a scratch CouchDB holding 400 notes of ~3.4 KB each must
# complete its first bootstrap promptly, and afterwards the warm
# inbound legs must land in seconds: a brand-new server doc and an
# edit to an existing doc both reach the vault through the live feed.
#
# Pins the v134 benchmark rule (Connor, 2026-12-03): every leg of
# real-time sync must match or beat v134. On the v135 code a fresh
# install's bootstrap flushed the whole sync-state file once per note
# (O(n^2) writes of every note's ancestor text) and the engine's
# catch-up and longpoll sat blocked behind it, so the device's legs
# took ~60 s warm and ~190 s cold. Bootstrap now batches its state
# writes into one flush and the state file is written atomically.
set -uo pipefail
source "$(dirname "$0")/../lib.sh"

app_install notes

FRESH_DB="notes_e2e_fresh_$$"
FRESH_URL="$COUCH_BASE/$FRESH_DB"
N=400
BOOT_LIMIT=120
WARM_LIMIT=30
FILLER="Lorem ipsum dolor sit amet, consectetur adipiscing elit. Sed do eiusmod tempor incididunt ut labore et dolore magna aliqua. Ut enim ad minim veniam, quis nostrud exercitation ullamco laboris nisi ut aliquip ex ea commodo consequat. Duis aute irude dolor in reprehenderit."

cleanup() {
  device_config >/dev/null 2>&1 || true
  curl -sf -X DELETE "$FRESH_URL" >/dev/null 2>&1 || true
}
trap cleanup EXIT

curl -sf -X PUT "$FRESH_URL" >/dev/null || fail "cannot create scratch db $FRESH_DB"

# Seed N notes in bulk chunks (payloads built by python, posted by curl).
python3 - "$N" "$FILLER" <<'PYEOF' || fail "building seed payloads failed"
import json, sys
n, filler = int(sys.argv[1]), sys.argv[2]
body = (filler * 12)[:3400]
docs = [{
    "_id": f"fresh-{i:04d}",
    "path": f"fresh/note-{i:04d}.org",
    "title": f"Fresh {i}",
    "content": f"* Fresh {i}\n\n{body}\nmarker-{i}\n",
} for i in range(1, n + 1)]
for k in range(0, len(docs), 100):
    with open(f"/tmp/fresh-chunk-{k // 100}.json", "w") as fh:
        json.dump({"docs": docs[k:k + 100]}, fh)
PYEOF
for chunk in /tmp/fresh-chunk-*.json; do
  curl -sf -X POST "$FRESH_URL/_bulk_docs" -H 'Content-Type: application/json' \
    -d @"$chunk" >/dev/null || fail "bulk seeding failed at $chunk"
done
log "seeded $N notes into $FRESH_DB"

# Point the app at the fresh db with a clean slate.
adb shell pm clear "$PKG" >/dev/null || fail "pm clear failed"
json=$(printf '{"couch_url":"%s","couch_db":"%s","couch_user":"%s","couch_password":"%s","sync_hold":true}' \
  "$COUCH_BASE" "$FRESH_DB" "$COUCH_USER" "$COUCH_PASS")
b64=$(printf '%s' "$json" | base64 -w0)
adb shell "run-as $PKG sh -c 'mkdir -p files/datastore && echo $b64 | base64 -d > files/datastore/device_config.preferences_pb'" >/dev/null \
  || fail "writing the fresh-db device config failed"
VAULT="$(device_vault)"

adb shell am force-stop "$PKG"
T0=$(date +%s)
launch

boot_secs=""
deadline=$(( T0 + BOOT_LIMIT + 120 ))
while [ "$(date +%s)" -lt "$deadline" ]; do
  seq=$(adb shell cat "$VAULT/.sync_state.json" 2>/dev/null \
    | grep -o '"last_seq":"[^"]*"' | head -1 | cut -d'"' -f4)
  count=$(adb shell "ls '$VAULT/fresh' 2>/dev/null | wc -l" | tr -d ' ')
  if [ -n "${seq:-}" ] && [ "$seq" != "0" ] && [ "${count:-0}" -ge "$N" ]; then
    boot_secs=$(( $(date +%s) - T0 ))
    break
  fi
  sleep 2
done
if [ -z "$boot_secs" ]; then
  save_telemetry fresh-install-timeout
  fail "fresh-install bootstrap of $N notes did not complete within $((BOOT_LIMIT + 120))s"
fi
log "fresh-install bootstrap of $N notes completed in ${boot_secs}s (limit ${BOOT_LIMIT}s)"
[ "$boot_secs" -le "$BOOT_LIMIT" ] || fail "bootstrap too slow: ${boot_secs}s > ${BOOT_LIMIT}s"

# Warm leg 1: a brand-new server doc reaches the vault via the live feed.
LEG1_MARKER="leg1-fresh-$$"
printf '{"path":"fresh/leg1.org","title":"Leg1","content":"* Leg1\\n\\n%s\\n"}' "$LEG1_MARKER" \
  > /tmp/fresh-leg1.json
curl -sf -X POST "$FRESH_URL" -H 'Content-Type: application/json' -d @/tmp/fresh-leg1.json \
  >/dev/null || fail "leg 1 doc create failed"
T1=$(date +%s)
landed=""
while [ $(( $(date +%s) - T1 )) -lt "$WARM_LIMIT" ]; do
  if adb shell "grep -q '$LEG1_MARKER' '$VAULT/fresh/leg1.org' 2>/dev/null"; then landed=1; break; fi
  sleep 1
done
[ -n "$landed" ] || fail "warm leg 1 (new doc) did not land within ${WARM_LIMIT}s"
log "warm leg 1 (new doc) landed in $(( $(date +%s) - T1 ))s (limit ${WARM_LIMIT}s)"

# Warm leg 2: an edit to an existing doc reaches the vault file.
LEG2_MARKER="leg2-fresh-$$"
rev=$(curl -sf "$FRESH_URL/fresh-0042" \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["_rev"])') \
  || fail "reading fresh-0042 for leg 2 failed"
python3 - "$rev" "$LEG2_MARKER" "$FILLER" > /tmp/fresh-leg2.json <<'PYEOF' || fail "building leg 2 payload failed"
import json, sys
rev, marker, filler = sys.argv[1], sys.argv[2], sys.argv[3]
body = (filler * 12)[:3400]
print(json.dumps({
    "_id": "fresh-0042", "_rev": rev,
    "path": "fresh/note-0042.org", "title": "Fresh 42",
    "content": f"* Fresh 42\n\n{body}\n{marker}\n",
}))
PYEOF
curl -sf -X PUT "$FRESH_URL/fresh-0042" -H 'Content-Type: application/json' \
  -d @/tmp/fresh-leg2.json >/dev/null || fail "leg 2 doc update failed"
T2=$(date +%s)
landed=""
while [ $(( $(date +%s) - T2 )) -lt "$WARM_LIMIT" ]; do
  if adb shell "grep -q '$LEG2_MARKER' '$VAULT/fresh/note-0042.org' 2>/dev/null"; then landed=1; break; fi
  sleep 1
done
[ -n "$landed" ] || fail "warm leg 2 (edit) did not land within ${WARM_LIMIT}s"
log "warm leg 2 (edit) landed in $(( $(date +%s) - T2 ))s (limit ${WARM_LIMIT}s)"

save_telemetry fresh-install-sync
log "fresh-install-sync OK (bootstrap ${boot_secs}s, warm legs within ${WARM_LIMIT}s)"

# Leave the shared install established on the default scratch db again.
device_config
adb shell am force-stop "$PKG"
launch
for _ in $(seq 1 30); do
  seq=$(adb shell cat "$VAULT/.sync_state.json" 2>/dev/null \
    | grep -o '"last_seq":"[^"]*"' | head -1 | cut -d'"' -f4)
  if [ -n "${seq:-}" ] && [ "$seq" != "0" ]; then break; fi
  sleep 2
done
log "default scratch install re-established (watermark ${seq:-unknown})"
