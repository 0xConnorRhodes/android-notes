#!/usr/bin/env bash
# notes refile-heading — swipe left on a heading → per-heading menu anchored
# at the heading (not a bottom sheet) → Refile → searchable outline picker of
# the whole file → tap a target → the subtree moves (levels adjusted, last
# child), goes through the app's commit/save path, and the view scrolls to
# the moved heading's new location. Covers:
#   - doc view:   *** d dames  from under ** archived  to ** subscribed
#                 (the playlists.org case that drove the feature)
#   - Top level:  ** hold → * hold at the END of the note; "Top level"
#                 grayed-out for an already top-level heading
#   - narrow:     the narrowed heading itself (top-bar menu → widen back to
#                 the doc, scrolled to the new spot) and a heading inside the
#                 narrow view (stays narrowed)
# Every seed stays on-device: the e2e_no_sync opt-out marker (SyncOptOut)
# keeps them out of the production CouchDB notes database. NEVER remove it.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"
NAME=zzrefile

seed_note() {
    local tmp b64
    tmp=$(mktemp)
    cat > "$tmp" <<'ORG'
#+title: Refile E2E
* channels
** subscribed
sub body
** archived
*** d dames
see the dames link and description
** hold
hold body
* inbox
inbox body
ORG
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NAME}.org'"
}

note_on_disk() {
    adb_e shell "run-as $PKG cat files/notes/${NAME}.org" | tr -d '\r'
}

# Swipe LEFT on the row containing TEXT (right-to-left drag) to reveal the
# heading menu. The pane fires at half of a 130dp extent, so drag well past
# that (~400px on the 1080-wide AVD).
swipe_left_on() { # TEXT
    local sx sy ex
    read -r x1 y1 x2 y2 <<< "$(e2e_node_bounds "$1")"
    sx=$((x2 - 20))
    ex=$((sx - 500))
    [ "$ex" -lt 20 ] && ex=20
    sy=$(((y1 + y2) / 2))
    adb_e shell input swipe "$sx" "$sy" "$ex" "$sy" 260
}

# Long-press to narrow (tap-and-hold in place).
long_press_on() { # TEXT
    local x y
    read -r x1 y1 x2 y2 <<< "$(e2e_node_bounds "$1")"
    x=$(((x1 + x2) / 2)); y=$(((y1 + y2) / 2))
    adb_e shell input swipe "$x" "$y" "$x" "$y" 1200
}

# Scroll up until TEXT is visible (finger drags down), max tries.
scroll_up_to() { # TEXT [TRIES]
    local tries="${2:-6}"
    for _ in $(seq 1 "$tries"); do
        if e2e_text_on_screen "$1"; then return 0; fi
        adb_e shell input swipe 540 400 540 1100 300
        sleep 1
    done
    e2e_wait_text "$1" 10
}

screen_height() {
    adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | tr -d '\r' | cut -d x -f 2
}

# The heading menu must be anchored AT THE HEADING: the Refile item sits just
# below the row, nowhere near the bottom of the screen.
assert_menu_anchored() { # HEADING_TEXT
    local hy2 my1 dist limit h
    h=$(screen_height)
    read -r _ hy2 _ _ <<< "$(e2e_node_bounds "$1")"
    read -r _ my1 _ _ <<< "$(e2e_node_bounds "Refile")"
    dist=$((my1 - hy2))
    limit=$((h * 3 / 4))
    echo "e2e: menu anchored check — heading bottom=$hy2 menu top=$my1 (delta $dist, screen $h)"
    if [ "$dist" -lt -500 ] || [ "$dist" -gt 400 ]; then
        echo "e2e: FAIL — Refile menu is not anchored at the heading (delta $dist)" >&2
        e2e_screenshot fail-menu-anchor
        exit 1
    fi
    if [ "$my1" -gt "$limit" ]; then
        echo "e2e: FAIL — Refile menu sits at the bottom of the screen (top=$my1, limit=$limit): bottom sheet, not anchored" >&2
        e2e_screenshot fail-menu-anchor
        exit 1
    fi
}

# Info about a node with EXACTLY TEXT in the topmost window that has one
# (the open picker dialog / popup, not the doc visible under it). Prints
# "clickable X Y" for a pickable row (nearest clickable ancestor, i.e. the
# row), "disabled 0 0" when no clickable ancestor exists (grayed-out row or
# the non-row header label), or nothing when absent.
picker_row() { # EXACT_TEXT
    e2e_dump | E2E_TEXT="$1" python3 -c '
import os, re, sys
import xml.etree.ElementTree as ET
root = ET.fromstring(sys.stdin.read())
target = os.environ["E2E_TEXT"]
parents = {c: p for p in root.iter() for c in p}
def find_in(node):
    for n in node.iter("node"):
        if n.get("text") == target:
            return n
    return None
hit = None
for w in reversed(list(root)):
    hit = find_in(w)
    if hit is not None:
        break
if hit is None:
    sys.exit(0)
n = hit
while n is not None and n.get("clickable") != "true":
    n = parents.get(n)
if n is None:
    print("disabled 0 0")
    sys.exit(0)
m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds"))
x1, y1, x2, y2 = map(int, m.groups())
print("clickable", (x1 + x2) // 2, (y1 + y2) // 2)
'
}

tap_picker_row() { # TEXT — must exist and be pickable
    local state x y
    read -r state x y <<< "$(picker_row "$1")"
    if [ "${state:-absent}" != "clickable" ]; then
        echo "e2e: FAIL — picker row '$1' is not pickable (state=${state:-absent})" >&2
        e2e_dump > "$E2E_OUT/fail-picker-row-$1.xml" || true
        exit 1
    fi
    adb_e shell input tap "$x" "$y"
}

assert_picker_disabled() { # TEXT — grayed-out row (or header label)
    local state
    read -r state _ _ <<< "$(picker_row "$1")"
    if [ "${state:-absent}" != "disabled" ]; then
        echo "e2e: FAIL — '$1' should be grayed out in the picker (state=${state:-absent})" >&2
        e2e_dump > "$E2E_OUT/fail-not-grayed-$1.xml" || true
        exit 1
    fi
}

assert_picker_pickable() { # TEXT
    local state
    read -r state _ _ <<< "$(picker_row "$1")"
    if [ "${state:-absent}" != "clickable" ]; then
        echo "e2e: FAIL — '$1' should be a pickable target (state=${state:-absent})" >&2
        e2e_dump > "$E2E_OUT/fail-not-pickable-$1.xml" || true
        exit 1
    fi
}

# The mover is HIDDEN from the picker's target list: no clickable row for it.
# (The dialog header may still name what is being moved — that is not a row.)
assert_picker_row_hidden() { # TEXT
    local state
    read -r state _ _ <<< "$(picker_row "$1")"
    if [ "${state:-absent}" = "clickable" ]; then
        echo "e2e: FAIL — '$1' must be hidden from the picker list" >&2
        e2e_dump > "$E2E_OUT/fail-mover-visible-$1.xml" || true
        exit 1
    fi
}

wait_disk() { # GREP_PATTERN [TIMEOUT_S] — poll until the note on disk matches
    local pattern="$1" timeout="${2:-12}" waited=0
    while true; do
        if note_on_disk | grep -qE "$pattern"; then return 0; fi
        if [ "$waited" -ge "$timeout" ]; then
            echo "e2e: disk never matched: $pattern" >&2
            note_on_disk >&2 || true
            exit 1
        fi
        sleep 1
        waited=$((waited + 1))
    done
}

# --- setup ------------------------------------------------------------------

e2e_disable_app_sync "$PKG"
adb_e shell am force-stop "$PKG"
e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
e2e_wait_text "New note" 60

seed_note
adb_e shell am force-stop "$PKG"
e2e_launch "$PKG"
e2e_wait_text "New note" 30
sleep 1

e2e_tap_text "Search"
e2e_wait_text "Search notes" 15
sleep 0.5
adb_e shell input text "$NAME"
e2e_wait_text "$NAME" 15
e2e_tap_text "$NAME"
e2e_wait_text "d dames" 20
sleep 1

# --- 1. doc view: dames from ** archived to ** subscribed -------------------

swipe_left_on "d dames"
e2e_wait_text "Refile" 10
assert_menu_anchored "d dames"
e2e_screenshot 01-menu-anchored-at-heading

e2e_node_center "Refile" | { read -r x y; adb_e shell input tap "$x" "$y"; }
e2e_wait_text "Top level" 10
e2e_wait_text "channels > archived" 10
e2e_screenshot 02-refile-picker
# Validity per the refile spec.
assert_picker_row_hidden "d dames"
assert_picker_disabled "archived"
assert_picker_pickable "Top level"
assert_picker_pickable "subscribed"

tap_picker_row "subscribed"
# Debounced save lands within a few seconds; the moved subtree keeps its
# level (3) and its body, now under subscribed.
wait_disk '\*\*\* d dames'
sleep 3
note_on_disk > "$E2E_OUT/disk-after-dames.org"
grep -q 'see the dames link and description' "$E2E_OUT/disk-after-dames.org" || {
    echo "e2e: FAIL — moved body text lost" >&2; exit 1
}
python3 - "$E2E_OUT/disk-after-dames.org" <<'PY' || exit 1
import sys, re
text = open(sys.argv[1]).read()
sub = re.search(r"\*\* subscribed\n(.*?)(?=\n\*\* |\n\* )", text, re.S)
assert sub, "subscribed section not found"
assert "*** d dames" in sub.group(1), "dames not inside subscribed"
assert "see the dames link and description" in sub.group(1), "dames body not inside subscribed"
arch = re.search(r"\*\* archived\n(.*?)(?=\n\*\* |\n\* |\Z)", text, re.S)
assert arch is not None and "dames" not in arch.group(1), "dames still under archived"
assert re.search(r"^\*\*\* d dames$", text, re.M), "dames level changed"
PY
# The view scrolled to the moved heading's new location.
e2e_wait_text "d dames" 15
e2e_screenshot 03-moved-and-scrolled

# --- 2. Top level: grayed for top-level movers; real move for ** hold -------

scroll_up_to "channels"
swipe_left_on "inbox"
e2e_wait_text "Top level" 10
assert_picker_disabled "Top level"
e2e_screenshot 04-top-level-grayed-for-inbox
adb_e shell input keyevent 4
sleep 1

swipe_left_on "hold"
e2e_wait_text "Top level" 10
tap_picker_row "Top level"
wait_disk '^\* hold' 12
sleep 3
note_on_disk > "$E2E_OUT/disk-after-hold.org"
python3 - "$E2E_OUT/disk-after-hold.org" <<'PY' || exit 1
import sys, re
text = open(sys.argv[1]).read()
tops = [m.group(1) for m in re.finditer(r"^\* (.+)$", text, re.M)]
assert tops == ["channels", "inbox", "hold"], f"unexpected top level: {tops}"
PY

# --- 3. narrow: the narrowed heading itself (top-bar menu) ------------------

scroll_up_to "channels"
long_press_on "channels"
sleep 2
e2e_wait_text "Heading actions" 15
e2e_tap_text "Heading actions"
e2e_wait_text "Refile" 10
e2e_screenshot 05-narrow-topbar-menu
e2e_tap_text "Refile"
e2e_wait_text "Top level" 10
# The picker lists the ENTIRE file even though we are narrowed to channels.
assert_picker_pickable "inbox"
e2e_screenshot 06-narrow-picker-whole-file
tap_picker_row "inbox"
# Widen back to the document, scrolled to the moved subtree's new location:
# "Heading actions" (narrow-only) disappears, moved content is on screen.
sleep 2
if e2e_text_on_screen "Heading actions"; then
    echo "e2e: FAIL — self-refile must widen back to the document view" >&2
    e2e_screenshot fail-still-narrow
    exit 1
fi
wait_disk '\*\* channels' 12
sleep 2
e2e_wait_text "sub body" 15
e2e_screenshot 07-widened-after-self-refile
note_on_disk > "$E2E_OUT/disk-after-channels.org"
python3 - "$E2E_OUT/disk-after-channels.org" <<'PY' || exit 1
import sys, re
text = open(sys.argv[1]).read()
inbox = re.search(r"\* inbox\n(.*?)(?=\n\* |\Z)", text, re.S)
assert inbox, "inbox section not found"
assert "** channels" in inbox.group(1), "channels not under inbox"
assert "** subscribed" in inbox.group(1), "subscribed no longer under channels"
assert "*** d dames" in inbox.group(1), "dames no longer under subscribed"
assert re.search(r"^\*\* channels$", text, re.M), "channels not re-leveled to 2"
PY

# --- 4. narrow: a heading INSIDE the narrowed view stays narrowed -----------

long_press_on "subscribed"
sleep 2
e2e_wait_text "Heading actions" 15
e2e_wait_text "d dames" 15
swipe_left_on "d dames"
e2e_wait_text "Refile" 10
assert_menu_anchored "d dames"
e2e_screenshot 08-narrow-row-menu
e2e_node_center "Refile" | { read -r x y; adb_e shell input tap "$x" "$y"; }
e2e_wait_text "Top level" 10
tap_picker_row "hold"
# Stays narrowed (Heading actions still there), dames left the subtree.
sleep 3
if ! e2e_text_on_screen "Heading actions"; then
    echo "e2e: FAIL — in-narrow refile must STAY narrowed" >&2
    e2e_screenshot fail-unexpected-widen
    exit 1
fi
wait_disk '\*\* d dames' 12
note_on_disk > "$E2E_OUT/disk-final.org"
python3 - "$E2E_OUT/disk-final.org" <<'PY' || exit 1
import sys, re
text = open(sys.argv[1]).read()
hold = re.search(r"\* hold\n(.*?)(?=\n\* |\Z)", text, re.S)
assert hold, "hold section not found"
assert "** d dames" in hold.group(1), "dames not under hold at level 2"
assert "see the dames link and description" in hold.group(1), "dames body lost"
sub = re.search(r"\*\* subscribed\n(.*?)(?=\n\*\* |\n\* |\Z)", text, re.S)
assert sub is not None and "dames" not in sub.group(1), "dames still under subscribed"
PY
e2e_screenshot 09-still-narrow-after-move

echo "e2e: refile-heading OK"
