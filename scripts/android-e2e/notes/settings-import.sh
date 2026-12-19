#!/usr/bin/env bash
# settings-import: the settings bundle flow end to end (rungs 3-5).
#
#   A. A bundle opened from outside (ACTION_VIEW on a JSON file, through
#      the MediaStore content URI a real file manager hands out) routes
#      into Settings with the import summary — never into the editor as
#      a document: the summary names sections, the unused field is
#      called out, values never on screen.
#   B. Approval gate: nothing is written until Import is tapped (the
#      DataStore still holds no connection values).
#   C. After the one approval tap every value is in the store the
#      settings page writes; the secrets read back only through the
#      store (encrypted at rest).
#   D. The per-section probes run against the imported values and the
#      outcomes come back verbatim: OK: HTTP 200 per section against a
#      local receiver through adb reverse.
#   E. Another app's bundle is refused by name with no Import button,
#      and a broken file shows the raw parse error.
#
# Delivery target: a throwaway HTTP receiver on the host (port 15991,
# reached through adb reverse; the agent-send scenario pattern).
#
#   android-e2e-driver notes settings-import   (split-repo hand driver;
#   ANDROID_SERIAL + E2E_OUT + E2E_PKG set by the harness)
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:?}"
note() { echo "scenario: $*" >&2; }
fail() { echo "e2e: $1" >&2; e2e_dump > "$E2E_OUT/fail-dump.xml" 2>/dev/null || true; e2e_screenshot "fail-screen" || true; exit 1; }

node_exact() { # EXACT_TEXT -> "x y" from a fresh dump
    e2e_dump | E2E_TARGET="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read(); target = os.environ["E2E_TARGET"]
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag); dm = re.search(r"content-desc=\"([^\"]*)\"", tag)
    if target not in (tm and tm.group(1), dm and dm.group(1)): continue
    bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not bm: continue
    x1,y1,x2,y2 = map(int, bm.groups()); print((x1+x2)//2,(y1+y2)//2); sys.exit(0)
sys.exit(1)'
}
tap_exact() { local c; c=$(node_exact "$1") && adb_e shell input tap $c; }

# --- local receiver (couch + attachment + agent probes) -----------------------
IMPORT_PORT=15991
pkill -f "python3? - $IMPORT_PORT " 2>/dev/null || true
fuser -k "$IMPORT_PORT"/tcp 2>/dev/null || true
sleep 1
IMPORT_HITS="$E2E_OUT/import-receiver-requests.txt"
: > "$IMPORT_HITS"

receiver_up() {
    adb_e reverse "tcp:$IMPORT_PORT" "tcp:$IMPORT_PORT" >/dev/null
    # 9<&-: never inherit the AVD lease guard; the EXIT trap frees the port.
    python3 - "$IMPORT_PORT" "$IMPORT_HITS" 9<&- <<'PY' &
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer
port, log = int(sys.argv[1]), sys.argv[2]

class H(BaseHTTPRequestHandler):
    def _answer(self, code, body):
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        with open(log, "ab") as f:
            f.write(f"GET {self.path}\n".encode())
        # Couch probe: GET {base}/{db} with basic auth → 200 db info doc.
        self._answer(200, b'{"db_name":"notes","doc_count":0}')

    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0))
        body = self.rfile.read(n) if n else b""
        with open(log, "ab") as f:
            # The x-api-key here is the scenario's own fake key, safe to log.
            f.write(f"POST {self.path} key={self.headers.get('x-api-key','')}\n".encode() + body[:1500] + b"\n")
        # Attachment probe and agent probe both land here, both → 200.
        self._answer(200, b'{"status":"ok","stored":true}')

    def log_message(self, *a):
        pass

HTTPServer(("127.0.0.1", port), H).serve_forever()
PY
    RX_PID=$!
    kill_rx() { kill "$RX_PID" 2>/dev/null || true; }
    trap kill_rx EXIT
    sleep 1
}

receiver_up || fail "receiver did not start"
BASE="http://127.0.0.1:$IMPORT_PORT"

# --- the test bundle ----------------------------------------------------------
BLOB_NAME="notes-e2e-import.json"
BLOB_DEVICE="/sdcard/Download/$BLOB_NAME"
BLOB_LOCAL="$E2E_OUT/$BLOB_NAME"
cat > "$BLOB_LOCAL" <<EOF
{"appId": "$PKG", "formatVersion": 1, "fields": {
  "CouchDB URL": "$BASE",
  "CouchDB database": "notes",
  "CouchDB username": "e2e-import-user",
  "Device name": "e2e-import-device",
  "CouchDB password": "e2e-import-password",
  "Attachment upload URL": "$BASE/upload",
  "Attachment upload key": "e2e-import-upkey",
  "Send to Agent URL": "$BASE/send",
  "Send to Agent token": "e2e-import-agent-token",
  "telemetryEnabled": false
}}
EOF
adb_e push "$BLOB_LOCAL" "$BLOB_DEVICE" >/dev/null || fail "bundle push failed"

wrong_app_local="$E2E_OUT/wrong-app.json"
cat > "$wrong_app_local" <<'EOF'
{"appId": "com.connor.movieplayer", "formatVersion": 1,
 "fields": {"syncServerUrl": "https://db.example.com"}}
EOF
adb_e push "$wrong_app_local" "/sdcard/Download/wrong-app-e2e.json" >/dev/null || fail "wrong-app push failed"

broken_local="$E2E_OUT/broken.json"
echo '{"appId": broken' > "$broken_local"
adb_e push "$broken_local" "/sdcard/Download/broken-e2e.json" >/dev/null || fail "broken push failed"

media_id() { # FILENAME -> content id, scanning until it appears
    local name="$1" i
    for i in 1 2 3 4 5; do
        adb_e shell "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/$name" >/dev/null 2>&1
        sleep 1
        local got
        got=$(adb_e shell "content query --uri content://media/external/file --projection _id --where \"_display_name='$name'\"" 2>/dev/null |
            grep -oE "_id=[0-9]+" | head -1 | cut -d= -f2)
        [ -n "$got" ] && { echo "$got"; return 0; }
        sleep 1
    done
    return 1
}

open_blob() { # FILENAME — ACTION_VIEW through MediaStore, straight to the app
    local id
    id=$(media_id "$1") || fail "$1 never indexed by MediaStore"
    # --grant-read-uri-permission: what real sending apps set; am from
    # shell omits it, so without the flag MediaProvider refuses the read.
    adb_e shell "am start -a android.intent.action.VIEW -p $PKG -t application/json --grant-read-uri-permission -d 'content://media/external/file/$id'" >/dev/null
}

# --- fresh state, then the bundle opens ---------------------------------------
# Pre-grant notifications: a plain dialog denial is not sticky, so the
# prompt would reappear and eat taps aimed at the app.
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell "am start -n $PKG/.MainActivity" >/dev/null
sleep 2
if e2e_text_on_screen "isn't responding"; then
    tap_exact "Wait" || tap_exact "Close app" || true
    sleep 2
fi
tap_exact "Don't allow" || tap_exact "Don’t allow" || true
e2e_wait_text "New note" 40 || fail "home never appeared"
tap_exact "Menu" || tap_exact "Search" || true
tap_exact "Settings" || { tap_exact "Menu" && tap_exact "Settings"; } || fail "Settings never opened"

open_blob "$BLOB_NAME"

# ============================================================ leg A: summary
e2e_wait_text "Import settings" 20 || {
    e2e_dump > "$E2E_OUT/routing-debug.xml" 2>/dev/null || true
    fail "open did not land on the import section"
}
e2e_wait_text "Fills: Sync, Attachments, Send to Agent" 10 || {
    e2e_dump > "$E2E_OUT/summary-debug.xml" 2>/dev/null || true
    fail "import summary never shown"
}
e2e_wait_text "Not used by this app: telemetryEnabled" 5 || fail "unused field not reported"
e2e_screenshot "import-summary"

# ============================================================ leg B: approval gate
PREFS_DB="$E2E_OUT/notes_prefs.pb"
adb_e shell "run-as $PKG cat files/datastore/notes_prefs.preferences_pb" > "$PREFS_DB" 2>/dev/null || true
if grep -q "$BASE\|e2e-import-password" "$PREFS_DB" 2>/dev/null; then
    fail "connection value written before the approval tap"
fi

# ============================================================ leg C+D: import + probes
tap_exact "Import" || fail "Import button not tappable"
e2e_wait_text "Sync: OK: HTTP 200 OK" 25 || {
    e2e_dump > "$E2E_OUT/import-debug.xml" 2>/dev/null || true
    e2e_screenshot "import-debug" || true
    fail "sync probe result never shown"
}
e2e_wait_text "Attachments: OK: HTTP 200 OK" 10 || fail "attachment probe result never shown"
e2e_wait_text "Send to Agent: OK: HTTP 200 OK" 10 || fail "agent probe result never shown"
e2e_screenshot "import-results"

adb_e shell "run-as $PKG cat files/datastore/notes_prefs.preferences_pb" > "$PREFS_DB" 2>/dev/null || true
grep -q "$BASE" "$PREFS_DB" 2>/dev/null || fail "sync server URL not in the store"
# Grouped writes: the bundle's URL/database/username/device all present.
grep -q "e2e-import-device" "$PREFS_DB" 2>/dev/null || fail "device name not in the store"
grep -q "e2e-import-password" "$PREFS_DB" 2>/dev/null && fail "sync password stored in plain text"
grep -q "e2e-import-upkey" "$PREFS_DB" 2>/dev/null && fail "upload key stored in plain text"
grep -q "e2e-import-agent-token" "$PREFS_DB" 2>/dev/null && fail "agent token stored in plain text"
grep -q "sync_password_enc" "$PREFS_DB" 2>/dev/null || fail "encrypted password pref absent"

grep -q "GET /notes" "$IMPORT_HITS" || fail "couch probe never reached the receiver"
grep -q "POST /upload" "$IMPORT_HITS" || fail "attachment probe never reached the receiver"
grep -q "POST /send" "$IMPORT_HITS" || fail "agent probe never reached the receiver"
grep -q "key=e2e-import-upkey" "$IMPORT_HITS" || fail "attachment probe did not send the imported key"

# ============================================================ leg E: refusals
open_blob "wrong-app-e2e.json"
e2e_wait_text "This settings file is for com.connor.movieplayer" 20 || {
    e2e_dump > "$E2E_OUT/wrongapp-debug.xml" 2>/dev/null || true
    fail "wrong-app bundle not refused by name"
}
if [ "$(e2e_dump | grep -c 'text="Import"')" -ge 1 ]; then
    fail "Import button offered for another app's bundle"
fi
e2e_screenshot "wrong-app-refused"

open_blob "broken-e2e.json"
e2e_wait_text "Not a settings file" 20 || {
    e2e_dump > "$E2E_OUT/broken-debug.xml" 2>/dev/null || true
    fail "broken file error not shown"
}
e2e_screenshot "broken-file-refused"

# --- cleanup ------------------------------------------------------------------
adb_e shell rm -f "$BLOB_DEVICE" /sdcard/Download/wrong-app-e2e.json /sdcard/Download/broken-e2e.json >/dev/null 2>&1 || true
note "settings-import: GREEN"
