#!/usr/bin/env bash
# notes fresh-install-sync: a fresh install (pm clear, empty vault)
# against a scratch CouchDB holding 400 notes of ~3.4 KB each must
# complete its first bootstrap promptly, and afterwards the warm
# inbound legs must land in seconds: a brand-new server doc and an
# edit to an existing doc both reach the vault through the live feed.
#
# Pins the v134 benchmark rule (Connor, 2026-12-03): every leg of
# real-time sync must match or beat v134 (leg 1 CouchDB->app 3.8 s,
# leg 2 5.1 s, cold start 28.9 s on the Pixel 8a). On the v135 code a
# fresh install's bootstrap flushed the whole sync-state file once per
# note (O(n^2) writes of every note's ancestor text) and the engine's
# catch-up and longpoll sat blocked behind it, so the device's legs
# took ~60 s warm and ~190 s cold. Bootstrap now batches its state
# writes into one flush and the state file is written atomically.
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

N=400
BOOT_LIMIT=120   # seconds from launch to bootstrap complete
WARM_LIMIT=30    # seconds for each warm leg; expect ~2-5

# ---- CouchDB helpers (same plumbing as cold-start-sync) -------------------

couch_at() { # BASE METHOD PATH [JSON_BODY] -> stdout body, rc via $? (2 = 404)
    local base="$1" method="$2" path="$3" body="${4:-}"
    python3 - "$base" "$COUCH_PASS" "$method" "$path" "$body" <<'PY'
import base64, sys, urllib.request, urllib.error
base, password, method, path, body = sys.argv[1:6]
auth = "Basic " + base64.b64encode(f"connor:{password}".encode()).decode()
req = urllib.request.Request(base + path, method=method,
                             headers={"Authorization": auth,
                                      "Content-Type": "application/json",
                                      "User-Agent": "notes-e2e-fresh-install-sync/1"},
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
    printf '{"_id":"%s",%s"type":"note","path":"%s","content":%s,"content_hash":"%s","deleted":false,"updated_at":"2026-01-01T00:00:00Z","edited_by":"e2e-fresh-install-sync"}' \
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

seed_bulk() { # N — create zzfresh-0001..zzfresh-NNNN (~3.4 KB each)
    python3 - "$COUCH_BASE" "$COUCH_PASS" "$1" <<'PY' || { echo "e2e: FAIL — bulk seed failed" >&2; exit 1; }
import base64, hashlib, json, sys, urllib.request
base, password, n = sys.argv[1], sys.argv[2], int(sys.argv[3])
auth = "Basic " + base64.b64encode(f"connor:{password}".encode()).decode()
filler = ("Lorem ipsum dolor sit amet, consectetur adipiscing elit. "
          "Sed do eiusmod tempor incididunt ut labore et dolore magna aliqua. ") * 24
docs = []
for i in range(1, n + 1):
    content = f"* Fresh {i}\n\n{filler}\nmarker-{i}\n"
    docs.append({
        "_id": f"zzfresh-{i:04d}", "type": "note",
        "path": f"fresh/note-{i:04d}.org", "content": content,
        "content_hash": hashlib.sha256(content.encode()).hexdigest(),
        "deleted": False, "updated_at": "2026-01-01T00:00:00Z",
        "edited_by": "e2e-fresh-install-sync",
    })
for k in range(0, len(docs), 100):
    req = urllib.request.Request(base + "/_bulk_docs", method="POST",
        headers={"Authorization": auth, "Content-Type": "application/json",
                 "User-Agent": "notes-e2e-fresh-install-sync/1"},
        data=json.dumps({"docs": docs[k:k + 100]}).encode())
    with urllib.request.urlopen(req, timeout=60) as r:
        results = json.load(r)
    bad = [x for x in results if not x.get("ok")]
    if bad:
        print(f"bulk seed failed: {bad[:3]}", file=sys.stderr)
        sys.exit(1)
print(f"seeded {n} docs")
PY
}

cleanup_bulk() { # delete every zzfresh-* doc and the leg docs again
    python3 - "$COUCH_BASE" "$COUCH_PASS" <<'PY' || true
import base64, json, sys, urllib.request
base, password = sys.argv[1], sys.argv[2]
auth = "Basic " + base64.b64encode(f"connor:{password}".encode()).decode()
def call(method, path, body=None):
    req = urllib.request.Request(base + path, method=method,
        headers={"Authorization": auth, "Content-Type": "application/json",
                 "User-Agent": "notes-e2e-fresh-install-sync/1"},
        data=(json.dumps(body).encode() if body is not None else None))
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.load(r)
rows = call("GET", "/_all_docs?startkey=%22zzfresh-%22&endkey=%22zzfresh-%EF%BF%BF%22")["rows"]
docs = [{"_id": r["id"], "_rev": r["value"]["rev"], "_deleted": True} for r in rows]
for extra in ("zzfresh-leg1",):
    try:
        d = call("GET", f"/{extra}")
        docs.append({"_id": extra, "_rev": d["_rev"], "_deleted": True})
    except Exception:
        pass
for k in range(0, len(docs), 100):
    if docs[k:k + 100]:
        call("POST", "/_bulk_docs", {"docs": docs[k:k + 100]})
print(f"cleaned up {len(docs)} docs")
PY
}

telemetry_seq() { # -> the telemetry db's current update_seq
    couch_at "$TELEMETRY_BASE" GET "" | python3 -c 'import json,sys; print(json.load(sys.stdin)["update_seq"])'
}

telemetry_since() { # SEQ OUTFILE — bootstrap/app_open events since SEQ
    couch_at "$TELEMETRY_BASE" GET "/_changes?since=$1&include_docs=true" \
        > /tmp/fresh-telemetry-feed.json 2>/dev/null || true
    python3 - /tmp/fresh-telemetry-feed.json > "$2" <<'PY' || true
import json, sys
try:
    feed = json.load(open(sys.argv[1]))
except Exception:
    sys.exit(0)
for row in feed.get("results", []):
    doc = row.get("doc") or {}
    t = doc.get("type", "")
    if t in ("app_open", "sync_bootstrap"):
        print(doc.get("ts", "?"), t, json.dumps(doc)[:300])
PY
}

# ---- on-device helpers -----------------------------------------------------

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
if field == "count":
    print(len(d.get("files", {})))
else:
    print(d.get(field, "__MISSING__"))' "$1"
}

disk_has() { # REL_PATH NEEDLE — rc 0/1, retryable
    case "$(note_on_disk "$1")" in *"$2"*) return 0 ;; *) return 1 ;; esac
}

dismiss_keyguard() {
    if adb_e shell dumpsys window 2>/dev/null | grep -q 'isKeyguardShowing=true'; then
        adb_e shell wm dismiss-keyguard >/dev/null 2>&1 || true
        sleep 1
    fi
}

# ---- the measurement --------------------------------------------------------

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true

reset_couch
seed_bulk "$N"

adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

TEL_SEQ=$(telemetry_seq)
T0=$SECONDS
for i in 1 2 3; do
    dismiss_keyguard
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG"
    if e2e_wait_text "New note" 40; then break; fi
done
e2e_wait_text "New note" 10
e2e_dismiss_cling || true

BOOT=""
deadline=$(( T0 + BOOT_LIMIT + 60 ))
while [ "$SECONDS" -lt "$deadline" ]; do
    seq=$(sync_state last_seq)
    count=$(sync_state count)
    if [ -n "$seq" ] && [ "$seq" != "0" ] && [ "${seq#__}" = "$seq" ] && [ "${count:-0}" -ge "$N" ]; then
        BOOT=$((SECONDS - T0))
        break
    fi
    sleep 2
done
if [ -z "$BOOT" ]; then
    echo "e2e: FAIL — fresh-install bootstrap of $N notes did not complete within $((BOOT_LIMIT + 60))s (last_seq='$(sync_state last_seq)' count='$(sync_state count)')" >&2
    exit 1
fi
echo "e2e: fresh-install bootstrap of $N notes completed in ${BOOT}s (limit ${BOOT_LIMIT}s)"
if [ "$BOOT" -gt "$BOOT_LIMIT" ]; then
    echo "e2e: FAIL — bootstrap too slow: ${BOOT}s > ${BOOT_LIMIT}s" >&2
    exit 1
fi
echo "$BOOT" > "$E2E_OUT/fresh-install-bootstrap-seconds.txt"

# Warm leg 1: a brand-new server doc reaches the vault via the live feed.
seed_note zzfresh-leg1 "fresh/leg1.org" "* Leg1
LEG1-LANDED
"
T1=$SECONDS
LANDED=""
while [ $((SECONDS - T1)) -lt "$WARM_LIMIT" ]; do
    if disk_has "fresh/leg1.org" "LEG1-LANDED"; then LANDED=$((SECONDS - T1)); break; fi
    sleep 1
done
if [ -z "$LANDED" ]; then
    echo "e2e: FAIL — warm leg 1 (new doc) did not land within ${WARM_LIMIT}s" >&2
    exit 1
fi
echo "e2e: warm leg 1 (new doc) landed in ${LANDED}s (limit ${WARM_LIMIT}s)"

# Warm leg 2: an edit to an existing doc reaches the vault file.
server_set zzfresh-0042 "fresh/note-0042.org" "* Fresh 42
LEG2-LANDED
"
T2=$SECONDS
LANDED=""
while [ $((SECONDS - T2)) -lt "$WARM_LIMIT" ]; do
    if disk_has "fresh/note-0042.org" "LEG2-LANDED"; then LANDED=$((SECONDS - T2)); break; fi
    sleep 1
done
if [ -z "$LANDED" ]; then
    echo "e2e: FAIL — warm leg 2 (edit) did not land within ${WARM_LIMIT}s" >&2
    exit 1
fi
echo "e2e: warm leg 2 (edit) landed in ${LANDED}s (limit ${WARM_LIMIT}s)"

sleep 3   # telemetry posts are batched; give the flush a moment
telemetry_since "$TEL_SEQ" "$E2E_OUT/telemetry-fresh-install.txt"
echo "e2e: telemetry across the fresh install:"
cat "$E2E_OUT/telemetry-fresh-install.txt" || true

cleanup_bulk
echo "e2e: fresh-install-sync OK (bootstrap ${BOOT}s)"
