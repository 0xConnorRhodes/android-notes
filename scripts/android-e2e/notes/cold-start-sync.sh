#!/usr/bin/env bash
# notes cold-start-sync — a cold-started app runs its first inbound sync
# promptly: an edit that landed on the server while the app was stopped
# is on the phone within seconds of relaunch.
#
# This is leg 4 of the 2026-12-03 real-device sync test as a repeatable
# scenario. On the Pixel 8a that day, v135 took 190.6s for this leg:
# the edit reached CouchDB 1.5s after the file write and the app was
# relaunched 1s later, but no sync_bootstrap fired for ~186s, so the
# relaunched app opened the note from its stale local copy. Two startup
# defects fed that shape: SyncWorker returned Result.retry() when a
# WorkManager wake beat NotesApp's async engine creation (the catch-up
# waited for the next 15-minute period), and a failed engine creation
# was never retried for the life of the process.
#
#   1. Establish the install: seed a scratch vault, launch, let the
#      bootstrap settle (watermark seeded, notes tracked).
#   2. Force-stop the app. Land an edit on the server.
#   3. Relaunch, timed: the edited content must reach the phone's disk
#      within LIMIT seconds (the measured latency is printed and kept
#      in the run's artifacts), then be what the note shows on screen.
#   4. Telemetry evidence: the telemetry database's changes across the
#      relaunch window (app_open, the note's remote reload) are saved
#      into the run's artifacts, the same attribution the real-device
#      test used.
#
# Runs against the SCRATCH `notes-e2e` CouchDB database with
# zz-prefixed paths; production `notes` is never touched. (Telemetry
# always posts to the shared the_diagnostics_record database; the
# scenario only reads its changes tail, filtered to this run's note.)
# The e2e_no_sync marker is deliberately NOT created: this scenario is
# ABOUT sync. The steps are plain adb + CouchDB, so the same
# measurement can be repeated on a real device.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

set -E
trap 'rc=$?; echo "e2e: ERR at line=$LINENO cmd=$BASH_COMMAND rc=$rc" >&2' ERR

PKG="${E2E_PKG:-com.connor.notes}"
FORGE_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
COUCH_BASE="https://db.example.com/notes-e2e"
TELEMETRY_BASE="https://db.example.com/the_diagnostics_record"
export COUCH_PASS
COUCH_PASS=$(sops -d --extract '["couchdb"]["adminPassword"]' "$FORGE_ROOT/secrets.yaml" 2>/dev/null) \
    || { echo "e2e: FAIL — cannot decrypt couchdb/adminPassword" >&2; exit 1; }

DIR=zzcsync
TARGET="$DIR/target.org"
LIMIT=30   # seconds from relaunch to the edit on disk; expect ~2-5

V1='#+title: csync target
* Target
CACHED-STATE
'
V2='#+title: csync target
* Target
COLD-START-LANDED
'
filler() { printf '#+title: csf%02d\n* filler %02d\nFILLER-%02d\n' "$1" "$1" "$1"; }

# ---- CouchDB helpers (python urllib; Cloudflare bans the default
# python UA, so send an app-like one) ------------------------------------

couch_at() { # BASE METHOD PATH [JSON_BODY] -> stdout body, rc via $? (2 = 404)
    local base="$1" method="$2" path="$3" body="${4:-}"
    python3 - "$base" "$COUCH_PASS" "$method" "$path" "$body" <<'PY'
import base64, sys, urllib.request, urllib.error
base, password, method, path, body = sys.argv[1:6]
auth = "Basic " + base64.b64encode(f"connor:{password}".encode()).decode()
req = urllib.request.Request(base + path, method=method,
                             headers={"Authorization": auth,
                                      "Content-Type": "application/json",
                                      "User-Agent": "notes-e2e-cold-start-sync/1"},
                             data=(body.encode() if body else None))
try:
    with urllib.request.urlopen(req, timeout=30) as r:
        print(r.read().decode())
except urllib.error.HTTPError as e:
    if e.code == 404:
        sys.exit(2)
    print(e.read().decode(), file=sys.stderr)
    sys.exit(1)
PY
}

couch() { couch_at "$COUCH_BASE" "$@"; }

json_escape() { python3 -c 'import json,sys; print(json.dumps(sys.argv[1]))' "$1"; }
sha() { python3 -c 'import hashlib,sys; print(hashlib.sha256(sys.argv[1].encode()).hexdigest())' "$1"; }

note_body() { # DOC_ID PATH CONTENT REV -> JSON document body
    local revjson=""
    [ -n "$4" ] && revjson="\"_rev\":\"$4\","
    printf '{"_id":"%s",%s"type":"note","path":"%s","content":%s,"content_hash":"%s","deleted":false,"updated_at":"2026-01-01T00:00:00Z","edited_by":"e2e-cold-start-sync"}' \
        "$1" "$revjson" "$2" "$(json_escape "$3")" "$(sha "$3")"
}

seed_note() { # DOC_ID PATH CONTENT
    couch PUT "/$1" "$(note_body "$1" "$2" "$3" "")" >/dev/null
}

server_set() { # DOC_ID PATH CONTENT — replace the server's copy (new revision)
    local rev
    rev=$(couch GET "/$1" | python3 -c 'import json,sys; print(json.load(sys.stdin)["_rev"])')
    couch PUT "/$1" "$(note_body "$1" "$2" "$3" "$rev")" >/dev/null
}

reset_couch() {
    couch DELETE "" >/dev/null 2>&1 || true
    couch PUT "" >/dev/null
    couch PUT "/_design/notes" '{"views":{"by_path":{"map":"function(doc) { if (doc.type === \"note\") emit(doc.path, {_id: doc._id}); }"}}}' >/dev/null
}

telemetry_seq() { # -> the telemetry db's current update_seq
    couch_at "$TELEMETRY_BASE" GET "" | python3 -c 'import json,sys; print(json.load(sys.stdin)["update_seq"])'
}

telemetry_since() { # SEQ OUTFILE — event docs since SEQ mentioning our note or an app_open
    couch_at "$TELEMETRY_BASE" GET "/_changes?since=$1&include_docs=true" 2>/dev/null | \
    python3 - "$TARGET" > "$2" <<'PY' || true
import json, sys
target = sys.argv[1]
try:
    feed = json.load(sys.stdin)
except Exception:
    sys.exit(0)
for row in feed.get("results", []):
    doc = row.get("doc") or {}
    t = doc.get("type", "")
    payload = json.dumps(doc)
    if t == "app_open" or target in payload:
        print(doc.get("ts", "?"), t, payload[:300])
PY
}

# ---- on-device helpers ---------------------------------------------------

note_on_disk() { # REL_PATH -> content, or "__FILE_MISSING__"
    adb_e shell "run-as $PKG sh -c 'cat files/notes/$1 2>/dev/null || echo __FILE_MISSING__'" | tr -d '\r'
}

sync_state() { # FIELD -> value
    adb_e shell "run-as $PKG sh -c 'cat files/notes/.sync_state.json 2>/dev/null'" | tr -d '\r' | \
        python3 -c '
import json, sys
field = sys.argv[1]
try:
    d = json.load(sys.stdin)
except Exception:
    print("__NO_STATE__"); sys.exit()
if field.startswith("has:"):
    print("yes" if field[4:] in d.get("files", {}) else "no")
else:
    print(d.get(field, "__MISSING__"))' "$1"
}

wait_until() { # SECONDS CMD [ARGS...] — poll until the command exits 0
    local deadline=$((SECONDS + $1)); shift
    while [ "$SECONDS" -lt "$deadline" ]; do
        if "$@" >/dev/null 2>&1; then return 0; fi
        sleep 1
    done
    echo "e2e: FAIL — timed out waiting for: $*" >&2
    exit 1
}

state_has() { [ "$(sync_state "has:$1")" = "yes" ]; }

disk_has() { # REL_PATH NEEDLE — rc 0/1, retryable
    case "$(note_on_disk "$1")" in *"$2"*) return 0 ;; *) return 1 ;; esac
}

content_has() { # HAYSTACK NEEDLE LABEL
    case "$1" in
        *"$2"*) : ;;
        *) echo "e2e: FAIL — $3 missing: $2
--- got ---
$1" >&2; exit 1 ;;
    esac
}

dismiss_keyguard() {
    if adb_e shell dumpsys window 2>/dev/null | grep -q 'isKeyguardShowing=true'; then
        adb_e shell wm dismiss-keyguard >/dev/null 2>&1 || true
        sleep 1
    fi
}

# ---- the measurement ------------------------------------------------------

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true

# 1. Establish the install: bootstrap a small scratch vault and let it settle.
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
reset_couch
seed_note zzcsync-target "$TARGET" "$V1"
for i in 1 2 3 4 5 6; do seed_note "zzcsync-f$i" "zzfill/cs$i.org" "$(filler "$i")"; done

for i in 1 2 3; do
    dismiss_keyguard
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG"
    if e2e_wait_text "New note" 40; then break; fi
done
e2e_wait_text "New note" 10
e2e_dismiss_cling || true
e2e_wait_text "$DIR" 60                    # bootstrap pull landed
wait_until 60 state_has "$TARGET"
SEQ_A=$(sync_state last_seq)
case "$SEQ_A" in ''|0|__*) echo "e2e: FAIL — no sync watermark after bootstrap (last_seq='$SEQ_A')" >&2; exit 1 ;; esac
content_has "$(note_on_disk "$TARGET")" "CACHED-STATE" "target note cached after bootstrap"
echo "e2e: install established (watermark $SEQ_A)"

# 2. Stop the app; land the edit on the server while it is stopped.
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
sleep 1
server_set zzcsync-target "$TARGET" "$V2"
TEL_SEQ=$(telemetry_seq)

# 3. Relaunch, timed: the edit must be on disk within LIMIT seconds.
T0=$SECONDS
dismiss_keyguard
adb_e shell am start -W -n "$PKG/.MainActivity" > "$E2E_OUT/cold-start-am-start.txt" 2>&1
LANDED=""
while [ $((SECONDS - T0)) -lt $LIMIT ]; do
    if disk_has "$TARGET" "COLD-START-LANDED"; then LANDED=$((SECONDS - T0)); break; fi
    sleep 1
done
if [ -z "$LANDED" ]; then
    echo "e2e: FAIL — the server edit was still not on the phone ${LIMIT}s after relaunch (the cold-start sync delay)" >&2
    echo "--- on disk ---" >&2; note_on_disk "$TARGET" >&2
    exit 1
fi
echo "e2e: cold-start sync landed ${LANDED}s after relaunch (limit ${LIMIT}s)"
echo "$LANDED" > "$E2E_OUT/cold-start-sync-seconds.txt"

# And it is what the note shows: navigate in and read it on screen.
e2e_wait_text "New note" 30
e2e_dismiss_cling || true
e2e_tap_text "$DIR"
e2e_wait_text "target" 20
e2e_tap_text "target"
e2e_wait_text "COLD-START-LANDED" 30
e2e_shot_active_display "cold-start-sync-note"
e2e_assert_status_bar_legible "$E2E_OUT/cold-start-sync-note.png" "cold-start-sync-note"

# 4. Telemetry evidence across the relaunch window (attribution, not an
# assertion: delivery timing above is the measurement).
sleep 3   # telemetry posts are batched; give the flush a moment
telemetry_since "$TEL_SEQ" "$E2E_OUT/telemetry-cold-start.txt"
echo "e2e: telemetry across the relaunch:"
cat "$E2E_OUT/telemetry-cold-start.txt" || true

echo "e2e: cold-start-sync OK (landed ${LANDED}s)"
