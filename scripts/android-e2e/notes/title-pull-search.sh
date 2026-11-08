#!/usr/bin/env bash
# notes title-pull-search — the note-switcher gesture from the title bar:
#   1. open the LONGEST synced note (guaranteed scrollable)
#   2. scroll deep into it (several flings; assert the view actually moved)
#   3. pull down on the top bar → the SAME search pill affordance appears
#      mid-pull and the note-switcher overlay opens — without scrolling
#      back to the top first (the point of the feature)
#   4. close the overlay → back on the note, still scrolled deep
# Companion to pull-down-search.sh, which covers the at-top overscroll
# trigger on the note body and the files list.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
# Read-only against the vault, but the app must never bootstrap-push or sync
# while under test: disable sync before the first launch.
e2e_disable_app_sync "$PKG"
W=540   # screen center x (1080x2340 AVD); title-bar y is derived from the
        # Back button's bounds so the swipe lands inside the top bar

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

# Center (x y) of the first dump node whose text equals $1.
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

# First text node inside the scrollable content (title bar excluded by its
# y > title bar bottom): the topmost visible line, for scrolled assertions.
top_visible_line() {
    e2e_dump | python3 -c '
import re, sys
best = None
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    t = re.search(r"text=\"([^\"]*)\"", node.group(0))
    if not t or not t.group(1):
        continue
    b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
    if not b:
        continue
    y1 = int(b.group(2))
    if y1 < 240:   # title-bar / status-bar band
        continue
    if best is None or y1 < best[0]:
        best = (y1, t.group(1))
if best:
    print(best[1])
'
}

e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
e2e_wait_text "New note" 60
sleep 2

deadline=$(( $(date +%s) + 300 ))
while :; do
    mapfile -t ALL_NOTES < <(device_notes)
    [ "${#ALL_NOTES[@]}" -ge 1 ] && break
    if [ "$(date +%s)" -ge "$deadline" ]; then
        echo "e2e: no notes on device after 300s" >&2
        exit 1
    fi
    sleep 5
done

adb_e shell screenrecord --time-limit 60 /sdcard/e2e-titlepull.mp4 &
REC_PID=$!

# --- open the LONGEST note (descend its folder path) --------------------------
A=$(longest_note)
[ -n "$A" ] || { echo "e2e: could not size-rank notes" >&2; exit 1; }
echo "e2e: opening longest note: $A"
BASE=$(basename "$A")
# Note rows show the display name: basename without the .org extension.
BASE=${BASE%.org}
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
e2e_wait_text "Back" 30   # document screen toolbar

# Title-bar y = vertical center of the Back icon (the drag target spans the
# full bar width, so x = screen center is safely inside it).
TITLE_Y=$(e2e_dump | python3 -c '
import re, sys
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    if "content-desc=\"Back\"" in node.group(0):
        b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
        if b:
            y1, y2 = int(b.group(2)), int(b.group(4))
            print((y1 + y2) // 2); break
')
[ -n "$TITLE_Y" ] || { echo "e2e: Back node not found; cannot locate title bar" >&2; exit 1; }
echo "e2e: title bar at y=$TITLE_Y"
e2e_screenshot 01-note-open

TOP_BEFORE=$(top_visible_line)
echo "e2e: top line before scrolling: $TOP_BEFORE"

# --- scroll deep into the note (several flings) --------------------------------
for _ in 1 2 3; do
    adb_e shell input swipe $W 1900 $W 400 120
    sleep 0.5
done
TOP_DEEP=$(top_visible_line)
echo "e2e: top line after scrolling: $TOP_DEEP"
if [ -z "$TOP_DEEP" ] || [ "$TOP_DEEP" = "$TOP_BEFORE" ]; then
    echo "e2e: note did not scroll — longest note fits one screen?" >&2
    e2e_screenshot fail-not-scrolled
    exit 1
fi
e2e_screenshot 02-scrolled-deep

# --- pull down on the title bar → same pill affordance + overlay ---------------
# Slow drag so the mid-pull affordance is captured; release well past the
# 80dp threshold so it triggers. Starting on the top bar, NOT the content:
# this must work while the note is scrolled deep.
adb_e shell input swipe $W $TITLE_Y $W 1400 900 &
sleep 0.7
e2e_screenshot 03-title-pull-pill
wait $! 2>/dev/null || true
e2e_wait_text "Search notes" 15 || e2e_wait_text "Close search" 5
e2e_screenshot 04-overlay-open
e2e_assert_text "Close search"

# --- close the overlay → still on the note, still scrolled deep -----------------
e2e_tap_text "Close search"
sleep 1
if e2e_text_on_screen "Search notes"; then
    echo "e2e: close arrow did not dismiss the overlay" >&2
    e2e_dump > "$E2E_OUT/fail-after-close.xml" || true
    exit 1
fi
e2e_assert_text "Back"
TOP_AFTER=$(top_visible_line)
if [ "$TOP_AFTER" != "$TOP_DEEP" ]; then
    echo "e2e: scroll position changed after the title pull (was: $TOP_DEEP, now: $TOP_AFTER)" >&2
    exit 1
fi
e2e_screenshot 05-back-to-note

kill $REC_PID 2>/dev/null || true
sleep 1
adb_e pull /sdcard/e2e-titlepull.mp4 "$E2E_OUT/e2e-titlepull.mp4" >/dev/null
adb_e shell rm -f /sdcard/e2e-titlepull.mp4

echo "notes title-pull-search: OK"
