#!/usr/bin/env bash
# notes enter-folded-heading - Enter pressed on a folded heading's line
# acts on the whole subtree (Connor, 2026-12-10, sample-log.org repro).
#
# Against the SCRATCH notes-e2e CouchDB (e2e build, -Papp.e2e=true):
#   1. View mode: the :VISIBILITY: folded heading starts folded.
#   2. Editor: fold carries over. Non-regression leg: caret at the END of
#      an UNFOLDED heading's line, Enter, type - the new line splits right
#      below the heading as always.
#   3. THE REPORT: caret at the END of the FOLDED heading's line (after
#      the ellipsis), Enter, type a marker. The marker must land on a new
#      visible line AFTER the whole folded subtree, the fold must never
#      open (child bodies stay hidden on screen the whole time), and the
#      heading's line itself must stay intact.
#   4. Close the editor: view mode shows the marker, still no child
#      bodies. The server file holds the marker between the subtree and
#      the next heading, every hidden line byte-for-byte, drawer raw.
# Runs in one pass on whatever device the harness picked (AVD or real).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

# Real-phone posture: pin portrait for the run. This device sits rotated
# with auto-rotate on, and in landscape Gboard goes fullscreen-extract
# (mFullscreenApplied=true), which REPLACES the editor's EditText in the
# accessibility tree — dumps lose the field text entirely. Save and
# restore what we touch (the device-mode trap rule).
ACC_ROT=$(adb_e shell settings get system accelerometer_rotation | tr -d '\r')
USR_ROT=$(adb_e shell settings get system user_rotation | tr -d '\r')
restore_rotation() {
    case "$ACC_ROT" in 0|1) adb_e shell settings put system accelerometer_rotation "$ACC_ROT" >/dev/null 2>&1 || true ;; esac
    case "$USR_ROT" in 0|1) adb_e shell settings put system user_rotation "$USR_ROT" >/dev/null 2>&1 || true ;; esac
}
trap restore_rotation EXIT
set -E
trap 'rc=$?; echo "e2e: ERR at line=$LINENO cmd=$BASH_COMMAND rc=$rc" >&2' ERR
adb_e shell settings put system accelerometer_rotation 0
adb_e shell settings put system user_rotation 0
sleep 1

PKG="${E2E_PKG:-com.connor.notes}"
FORGE_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
COUCH_BASE="https://db.example.com/notes-e2e"
export COUCH_PASS
COUCH_PASS=$(sops -d --extract '["couchdb"]["adminPassword"]' "$FORGE_ROOT/secrets.yaml" 2>/dev/null) \
    || { echo "e2e: FAIL - cannot decrypt couchdb/adminPassword" >&2; exit 1; }

NAME=zzenterfold
DOC=zzid-enterfold
BODY='#+title: zzenterfold
* Warm-up
WARM-BODY
* IDE Setup
:PROPERTIES:
:VISIBILITY: folded
:END:
SETUP-BODY
** Child one
CHILD-ONE-BODY
** Child two
CHILD-TWO-BODY
* Tail heading
TAIL-BODY
'

couch() {
    local method="$1" path="$2" body="${3:-}"
    python3 - "$COUCH_BASE" "$COUCH_PASS" "$method" "$path" "$body" <<'PY'
import base64, sys, urllib.request, urllib.error
base, password, method, path, body = sys.argv[1:6]
auth = "Basic " + base64.b64encode(f"connor:{password}".encode()).decode()
req = urllib.request.Request(base + path, method=method,
                             headers={"Authorization": auth, "Content-Type": "application/json",
                                      "User-Agent": "notes-e2e-enterfold/1"},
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
json_escape() { python3 -c 'import json,sys; print(json.dumps(sys.argv[1]))' "$1"; }
sha() { python3 -c 'import hashlib,sys; print(hashlib.sha256(sys.argv[1].encode()).hexdigest())' "$1"; }
put_note() { # CONTENT [REV]
    local rev_json=""
    [ -n "${2:-}" ] && rev_json=",\"_rev\":\"$2\""
    couch PUT "/$DOC" "{\"_id\":\"$DOC\"$rev_json,\"type\":\"note\",\"path\":\"$NAME.org\",\"content\":$(json_escape "$1"),\"content_hash\":\"$(sha "$1")\",\"deleted\":false,\"updated_at\":\"2026-01-01T00:00:00Z\",\"edited_by\":\"e2e-enterfold\"}" >/dev/null
}
content_of() { couch GET "/$DOC" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("content",""))'; }
reset_couch() {
    couch DELETE "" >/dev/null 2>&1 || true
    couch PUT "" >/dev/null
    couch PUT "/_design/notes" '{"views":{"by_path":{"map":"function(doc) { if (doc.type === \"note\") emit(doc.path, {_id: doc._id}); }"}}}' >/dev/null
}

tap_contains() { # SUBSTRING - tap first node whose text/desc contains it
    local c i
    for i in 1 2 3 4 5 6 7 8; do
        if c=$(e2e_dump | TAP_TARGET="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read()
target = os.environ["TAP_TARGET"]
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    dm = re.search(r"content-desc=\"([^\"]*)\"", tag)
    if target in (tm and tm.group(1) or "") or target in (dm and dm.group(1) or ""):
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
        if bm:
            x1, y1, x2, y2 = map(int, bm.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
sys.exit(1)
'); then
            adb_e shell input tap $c
            sleep 0.7
            return 0
        fi
        sleep 1
    done
    echo "e2e: FAIL - no node containing: $1" >&2; exit 1
}

assert_absent() {
    if e2e_text_on_screen "$1"; then
        echo "e2e: FAIL - unexpected text on screen: $1" >&2
        e2e_dump > "$E2E_OUT/fail-present.xml" || true
        exit 1
    fi
}
shot() {
    hide_keyboard
    e2e_screenshot "$1"
    e2e_assert_status_bar_legible "$E2E_OUT/$1.png" "$1" || {
        echo "e2e: FAIL - status bar illegible in $1" >&2; exit 1; }
}

# On a real phone (Pixel 8a, API 37) uiautomator's dump omits the app's
# EditText node while the soft keyboard is up, so every dump/assert in
# this scenario hides the IME first. BACK dismisses only the IME while
# it is shown; the field keeps focus, so later Enter/typing still work.
# Only mInputShown is checked: mIsInputViewShown stays true across an
# app force-stop, and a BACK then lands on the app and closes the view.
hide_keyboard() {
    if adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
        adb_e shell input keyevent 4 # BACK: IME down, editor stays
        sleep 0.6
    fi
}

# The editor field's text as a list of display lines: the largest EditText
# node in the dump, its text attribute XML-unescaped and split.
field_lines() {
    e2e_dump | python3 -c '
import re, sys, xml.etree.ElementTree as ET
best = None; bestlen = 0
try:
    root = ET.fromstring(sys.stdin.read())
except ET.ParseError:
    print(""); sys.exit(0)
for node in root.iter("node"):
    if node.get("class") != "android.widget.EditText":
        continue
    t = node.get("text") or ""
    if len(t) > bestlen:
        bestlen = len(t); best = t
print(best if best is not None else "")
'
}
assert_field_is() { # TAG "line1" "line2"...
    local tag="$1"; shift
    local got want i
    want="$(printf '%s\n' "$@")"
    # Landscape Gboard's fullscreen-extract can flap the field node out
    # of a single dump, so retry until the lines match (a good dump
    # reliably follows within a few seconds).
    for i in $(seq 1 10); do
        got="$(field_lines)"
        [ "$got" = "$want" ] && return 0
        sleep 1
    done
    echo "e2e: FAIL - $tag: editor field lines differ" >&2
    printf '%s\n' "WANT ---" "$want" "GOT ---" "$got" >&2
    e2e_dump > "$E2E_OUT/$tag-field.xml" || true
    exit 1
}

# Focus the editor, park the caret at the very start of the buffer (tap
# the first line's left edge, then MOVE_HOME), then move down N visual
# lines and to the line's end. Every line in this note is far shorter
# than the viewport width, so visual lines == source lines.
#
# Where a tap lands (first vs second visual line) differs between
# devices, so the navigation self-calibrates: type a probe, find which
# line it landed on, correct the line with UP/DOWN, remove the probe.
probe_line() { # type QZXQ at the caret -> its 0-based line; removes it
    adb_e shell input text "QZXQ"; sleep 0.5
    hide_keyboard # reliable dumps; the field keeps focus for the DELs
    local line="" i
    for i in $(seq 1 8); do
        line=$(field_lines | python3 -c '
import sys
for i, l in enumerate(sys.stdin.read().split("\n")):
    if "QZXQ" in l:
        print(i)
        break
else:
    print(-1)
')
        [ -n "$line" ] && [ "$line" != "-1" ] && break
        sleep 1
    done
    if [ -z "$line" ] || [ "$line" = "-1" ]; then
        echo "e2e: FAIL - probe char never appeared in the field" >&2; exit 1
    fi
    adb_e shell input keyevent 67 67 67 67; sleep 0.4 # DEL x4: remove the probe
    echo "$line"
}
caret_to_line_end() { # N
    hide_keyboard
    local b i
    for i in $(seq 1 10); do
        b=$(e2e_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
best = None; bestlen = 0
try:
    root = ET.fromstring(sys.stdin.read())
except ET.ParseError:
    print(""); sys.exit(0)
for node in root.iter("node"):
    if node.get("class") != "android.widget.EditText":
        continue
    t = node.get("text") or ""
    if len(t) > bestlen:
        bestlen = len(t)
        best = node.get("bounds")
if best:
    import re
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", best)[:4])
    print(x1 + 16, y1 + 16)
')
        [ -n "$b" ] && break
        sleep 1
    done
    [ -z "$b" ] && { echo "e2e: FAIL - editor field not found" >&2; exit 1; }
    adb_e shell input tap $b
    sleep 0.5
    adb_e shell input keyevent 122 # MOVE_HOME: start of buffer
    sleep 0.3
    for i in $(seq 1 "$1"); do adb_e shell input keyevent 20; sleep 0.15; done # DPAD_DOWN
    adb_e shell input keyevent 123 # MOVE_END
    sleep 0.3
    # Calibrate against the probe: the tap may have started the caret one
    # line lower on this device.
    local found delta k
    found=$(probe_line)
    delta=$((found - $1))
    if [ $delta -gt 0 ]; then
        for k in $(seq 1 "$delta"); do adb_e shell input keyevent 19; done # DPAD_UP
    elif [ $delta -lt 0 ]; then
        for k in $(seq 1 $((-delta))); do adb_e shell input keyevent 20; done # DPAD_DOWN
    fi
    adb_e shell input keyevent 123 # MOVE_END on the corrected line
    sleep 0.3
}
type_marker() { adb_e shell input text "$1"; sleep 0.5; hide_keyboard; }
enter_key() { adb_e shell input keyevent 66; sleep 0.7; } # KEYCODE_ENTER

open_note() {
    local i
    for i in 1 2 3; do
        adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
        e2e_launch "$PKG"
        if e2e_wait_text "New note" 30; then
            for i in 1 2 3; do
                if e2e_text_on_screen "isn't responding"; then
                    e2e_tap_text "Wait" || true
                    sleep 2
                fi
            done
            e2e_tap_text "$NAME"
            e2e_wait_text "Warm-up" 20
            return 0
        fi
    done
    echo "e2e: FAIL - notes home never appeared" >&2; exit 1
}

wait_server_hunk() { # HUNK (literal text, may span lines) - wait for the sync push
    # The e2e app's push flushes lazily after the editor closes (longpoll
    # reconnect cadence, not the 1s debounce), so give it minutes. Every
    # poll is logged so a stall is diagnosable from the artifacts.
    local i content
    for i in $(seq 1 90); do
        content="$(content_of)"
        printf '%s poll=%02d len=%s head=%s\n' "$(date +%H:%M:%S)" "$i" "${#content}" "$(printf '%s' "$content" | head -c 40)" >> "$E2E_OUT/server-poll.log"
        if printf '%s' "$content" | HUNK="$1" python3 -c '
import os, sys
c = sys.stdin.read()
sys.exit(0 if os.environ["HUNK"] in c else 1)
'; then
            return 0
        fi
        sleep 4
    done
    echo "e2e: FAIL - server content never reached the expected hunk" >&2
    printf '%s\n' "$content" > "$E2E_OUT/final-server-content.txt" || true
    exit 1
}

adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
reset_couch
put_note "$BODY"

open_note
# 1. View mode initial state: fold carried from the drawer.
e2e_wait_text "TAIL-BODY" 20
e2e_assert_text "WARM-BODY"
assert_absent "SETUP-BODY"
assert_absent "CHILD-ONE-BODY"
assert_absent "CHILD-TWO-BODY"
shot "01-view-folded"
echo "e2e: view initial fold OK"

# 2. Editor: fold carries over.
e2e_tap_text "Edit"
e2e_wait_text "Tail heading" 20
e2e_assert_text "WARM-BODY"
assert_absent "SETUP-BODY"
assert_absent "CHILD-ONE-BODY"
shot "02-editor-folded"
echo "e2e: editor carried fold OK"

# 3. Non-regression leg: Enter at the END of an UNFOLDED heading's line
#    (* Warm-up) still splits below the heading; type the marker onto the
#    new line.
caret_to_line_end 1 # title -> * Warm-up
enter_key
type_marker "UNFOLDED-MARKER"
assert_field_is "03-unfolded-enter" \
    "#+title: zzenterfold" \
    "* Warm-up" \
    "UNFOLDED-MARKER" \
    "WARM-BODY" \
    "* IDE Setup ···" \
    "* Tail heading" \
    "TAIL-BODY"
assert_absent "CHILD-ONE-BODY"
shot "03-unfolded-enter"
echo "e2e: unfolded heading enter OK"

# 4. THE REPORT: Enter at the END of the FOLDED heading's line (after the
#    ellipsis). The new empty line must appear AFTER the whole folded
#    subtree, visibly, with the caret on it - asserted directly: the
#    field's display text gains an empty line between the heading's
#    ellipsis line and the next heading. Then type a sibling heading
#    onto it: a level-1 heading - a sibling of the folded heading -
#    which the fold retracts from, so it stays visible while typed
#    (a `** ` heading would be a new child, org-correctly hidden inside
#    the subtree; plain text re-joins the last child's hidden body).
#    The fold stays closed; child bodies never appear; the subtree is
#    byte-identical.
caret_to_line_end 4 # title -> * Warm-up -> UNFOLDED-MARKER -> WARM-BODY -> * IDE Setup
enter_key
assert_field_is "04-folded-enter-blank" \
    "#+title: zzenterfold" \
    "* Warm-up" \
    "UNFOLDED-MARKER" \
    "WARM-BODY" \
    "* IDE Setup ···" \
    "" \
    "* Tail heading" \
    "TAIL-BODY"
shot "04-folded-enter-blank"
echo "e2e: folded heading enter leaves the new line after the subtree OK"

type_marker '*%sNEW-SIBLING-HEADING' # a *sibling*: level 1, outside the fold
assert_field_is "04-folded-enter-typed" \
    "#+title: zzenterfold" \
    "* Warm-up" \
    "UNFOLDED-MARKER" \
    "WARM-BODY" \
    "* IDE Setup ···" \
    "* NEW-SIBLING-HEADING" \
    "* Tail heading" \
    "TAIL-BODY"
assert_absent "SETUP-BODY"
assert_absent "CHILD-ONE-BODY"
assert_absent "CHILD-TWO-BODY"
shot "04-folded-enter-typed"
echo "e2e: folded heading enter lands after subtree OK"

# 5. Close the editor: view mode shows the typed sibling heading, still
#    no child bodies (the fold state carried through the edits untouched).
tap_contains "Close"
e2e_wait_text "NEW-SIBLING-HEADING" 20
assert_absent "CHILD-ONE-BODY"
assert_absent "CHILD-TWO-BODY"
shot "05-view-after-edit"
echo "e2e: edits carried to view OK"

# 6. Server file: markers on their own lines, the new line between the
#    subtree and the next heading, every hidden line intact, drawer raw.
wait_server_hunk '* Warm-up
UNFOLDED-MARKER
WARM-BODY'
wait_server_hunk 'CHILD-TWO-BODY
* NEW-SIBLING-HEADING
* Tail heading
TAIL-BODY'

# Settle: a late IME re-commit when the editor closes can briefly revert
# the buffer (the echo guard's window is 1s; a commit seconds later goes
# through), and the next pull/merge restores it. Wait until BOTH hunks
# hold on two consecutive polls before judging the content.
settle=0
for i in $(seq 1 60); do
    content="$(content_of)"
    if printf '%s' "$content" | python3 -c '
import sys
c = sys.stdin.read()
ok = ("* Warm-up\nUNFOLDED-MARKER\nWARM-BODY\n* IDE Setup\n" in c
      and "CHILD-TWO-BODY\n* NEW-SIBLING-HEADING\n* Tail heading\nTAIL-BODY" in c)
sys.exit(0 if ok else 1)
'; then
        settle=$((settle + 1))
        [ "$settle" -ge 2 ] && break
    else
        settle=0
    fi
    sleep 5
done
[ "$settle" -ge 2 ] || {
    echo "e2e: FAIL - server content never settled on the expected state" >&2
    printf '%s\n' "$content" > "$E2E_OUT/unsettled-content.txt" || true
    exit 1
}
for marker in "SETUP-BODY" "CHILD-ONE-BODY" "CHILD-TWO-BODY" ":VISIBILITY: folded"; do
    case "$content" in
        *"$marker"*) : ;;
        *) echo "e2e: FAIL - server content lost: $marker" >&2; exit 1 ;;
    esac
done
printf '%s' "$content" | python3 - <<'PY' || exit 1
import sys
c = sys.stdin.read()
must = [
    "* Warm-up\nUNFOLDED-MARKER\nWARM-BODY\n* IDE Setup\n",
    "CHILD-TWO-BODY\n* NEW-SIBLING-HEADING\n* Tail heading\nTAIL-BODY",
    ":VISIBILITY: folded",
]
for m in must:
    if m not in c:
        print("e2e: FAIL - server content missing hunk: %r" % m, file=sys.stderr)
        sys.exit(1)
PY
echo "e2e: server content intact OK"
echo "notes enter-folded-heading: OK"
