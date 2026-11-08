#!/usr/bin/env bash
# notes editor-pull-search — the note-switcher gesture inside the EDITOR:
#   1. open the longest note, tap Edit → full editor
#   2. pull down at the top of the editor text → same search overlay
#   3. close, scroll the buffer deep, pull down on the editor title bar →
#      overlay again (title trigger works mid-buffer)
#   4. search a different note, tap it → opens in VIEW mode (editor gone,
#      autosave flushed), Back returns to the edited note's document view
# Companion to pull-down-search.sh (viewer at-top) and title-pull-search.sh
# (viewer title bar).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
# Read-only against the vault, but the app must never bootstrap-push or sync
# while under test: disable sync before the first launch.
e2e_disable_app_sync "$PKG"
W=540   # screen center x (1080x2340 AVD)

device_notes() {
    adb_e shell "run-as $PKG find files/notes -type f -name '*.org'" 2>/dev/null |
        tr -d '\r' | sed 's|^files/notes/||' | grep -v '\.conflict\.' | sort -u
}

# Longest note by file size (paths in this vault have no spaces). The list
# is buffered in a variable and the first line taken with parameter
# expansion — piping it into `head -1` SIGPIPEs under lib.sh's pipefail
# (rc=141) once the listing exceeds the 64K pipe buffer, which it does at
# ~800 notes.
longest_note() {
    local lines first
    lines=$(adb_e shell "run-as $PKG find files/notes -name '*.org' -exec ls -l {} +" 2>/dev/null |
        tr -d '\r' | grep -v '\.conflict\.' | sort -k5 -rn)
    first=${lines%%$'\n'*}
    printf '%s\n' "${first##* files/notes/}"
}

node_center_by_text() {
    e2e_dump | E2E_ROW="$1" python3 -c '
import os, re, sys
target = os.environ["E2E_ROW"]
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    t = re.search(r"text=\"([^\"]*)\"", node.group(0))
    if t and t.group(1) == target:
        b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
'
}

# Vertical center of the node with content-desc == $1 (top-bar icon).
bar_y_by_desc() {
    e2e_dump | E2E_DESC="$1" python3 -c '
import os, re, sys
target = os.environ["E2E_DESC"]
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    if "content-desc=\"%s\"" % target in node.group(0):
        b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
        if b:
            y1, y2 = int(b.group(2)), int(b.group(4))
            print((y1 + y2) // 2); break
'
}

e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
e2e_wait_text "New note" 60
sleep 2

deadline=$(( $(date +%s) + 300 ))
while :; do
    mapfile -t ALL_NOTES < <(device_notes)
    [ "${#ALL_NOTES[@]}" -ge 2 ] && break
    if [ "$(date +%s)" -ge "$deadline" ]; then
        echo "e2e: fewer than 2 notes on device after 300s" >&2
        exit 1
    fi
    sleep 5
done

adb_e shell screenrecord --time-limit 60 /sdcard/e2e-editpull.mp4 &
REC_PID=$!

# --- open the longest note ------------------------------------------------------
A=$(longest_note)
[ -n "$A" ] || { echo "e2e: could not size-rank notes" >&2; exit 1; }
echo "e2e: opening longest note: $A"
BASE=$(basename "$A"); BASE=${BASE%.org}
DIR=$(dirname "$A")
if [ "$DIR" != "." ]; then
    IFS='/' read -ra PARTS <<< "$DIR"
    for f in "${PARTS[@]}"; do
        c=$(node_center_by_text "$f")
        [ -n "$c" ] || { echo "e2e: folder row not visible: $f" >&2; exit 1; }
        adb_e shell input tap $c
        sleep 1
    done
fi
C=$(node_center_by_text "$BASE")
[ -n "$C" ] || { echo "e2e: note row not visible: $A" >&2
    e2e_dump > "$E2E_OUT/fail-files-list.xml" || true; exit 1; }
adb_e shell input tap $C
e2e_wait_text "Back" 30

# --- into the editor ------------------------------------------------------------
e2e_tap_text "Edit"
e2e_wait_text "Insert headline" 15   # editor toolbar marker
e2e_assert_text "Close"              # editor back arrow
sleep 1
e2e_screenshot 01-editor-open

TITLE_Y=$(bar_y_by_desc "Close")
[ -n "$TITLE_Y" ] || { echo "e2e: editor top bar not found" >&2; exit 1; }
echo "e2e: editor title bar at y=$TITLE_Y"

# --- trigger 1: at-top pull on the editor text ----------------------------------
adb_e shell input swipe $W 600 $W 2000 900 &
sleep 0.7
e2e_screenshot 02-text-pull-pill
wait $! 2>/dev/null || true
e2e_wait_text "Search notes" 15 || e2e_wait_text "Close search" 5
e2e_screenshot 03-text-pull-overlay
e2e_assert_text "Close search"
e2e_tap_text "Close search"
sleep 1
e2e_assert_text "Insert headline"   # overlay closed, still editing

# --- scroll the buffer deep, then trigger 2: title-bar pull ---------------------
for _ in 1 2 3; do
    adb_e shell input swipe $W 1900 $W 400 120
    sleep 0.5
done
e2e_screenshot 04-editor-scrolled
adb_e shell input swipe $W $TITLE_Y $W 1400 900
e2e_wait_text "Search notes" 15 || e2e_wait_text "Close search" 5
e2e_screenshot 05-title-pull-overlay
e2e_assert_text "Close search"

# --- pick a different note → must open in VIEW mode ------------------------------
B=""
for cand in "${ALL_NOTES[@]}"; do
    bbase=$(basename "$cand" .org)
    frag=$(printf '%s' "$bbase" | grep -oE '[A-Za-z0-9]{3,}' | head -1 | tr 'A-Z' 'a-z')
    [ -n "$frag" ] && [ "$bbase" != "$BASE" ] && { B="$cand"; break; }
done
[ -n "$B" ] || { echo "e2e: no second note with a typeable name found" >&2; exit 1; }
FRAG=$(basename "$B" .org | grep -oE '[A-Za-z0-9]{3,}' | head -1 | tr 'A-Z' 'a-z')
echo "e2e: searching for note B: $B (query: $FRAG)"

adb_e shell input text "$FRAG"
sleep 1
# Match the row by its full path, not the bare basename: the query text
# itself sits in the search field, so waiting/tapping on the basename
# matches the field first (the tap then just refocuses the keyboard and
# the overlay never closes). The row's supporting text carries the path,
# which the field never contains — same rule as pull-down-search.sh.
e2e_wait_text "$B" 15
BC=$(e2e_dump | E2E_TARGET="$B" python3 -c '
import os, re, sys
xml = sys.stdin.read()
target = os.environ["E2E_TARGET"]
for node in re.finditer(r"<node [^>]*>", xml):
    t = re.search(r"text=\"([^\"]*)\"", node.group(0))
    if t and target in t.group(1):
        b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
sys.exit(f"result row not found: {target}")
')
[ -n "$BC" ] || { echo "e2e: B row vanished between wait and tap" >&2
    e2e_dump > "$E2E_OUT/fail-overlay-results.xml" || true; exit 1; }
adb_e shell input tap $BC

# View mode: document toolbar markers present, editor markers gone.
e2e_wait_text "Cycle visibility" 15
sleep 1
if e2e_text_on_screen "Insert headline"; then
    echo "e2e: editor still on screen after opening search result" >&2
    e2e_screenshot fail-still-editor
    exit 1
fi
e2e_assert_text "Edit"
e2e_screenshot 06-note-b-view-mode

# --- back → the edited note's document view (editor replaced, not stacked) -------
e2e_tap_text "Back"
e2e_wait_text "Cycle visibility" 15
sleep 1
if e2e_text_on_screen "Insert headline"; then
    echo "e2e: back landed in the editor again (stack not replaced)" >&2
    exit 1
fi
e2e_screenshot 07-back-to-note-a-view

kill $REC_PID 2>/dev/null || true
sleep 1
adb_e pull /sdcard/e2e-editpull.mp4 "$E2E_OUT/e2e-editpull.mp4" >/dev/null
adb_e shell rm -f /sdcard/e2e-editpull.mp4

echo "notes editor-pull-search: OK"
