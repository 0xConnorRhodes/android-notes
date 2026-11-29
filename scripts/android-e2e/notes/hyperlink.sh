#!/usr/bin/env bash
# notes hyperlink - separate globe toolbar button for web hyperlinks.
# Folded: tap globe ("Insert hyperlink", beside chain "Link"), enter URL +
# description, Insert -> [[URL][description]] on disk; screenshot asserts
# both toolbar buttons on screen together, chain and globe distinct descs.
# Unfolded: empty description -> [[URL]] on disk.
# Folded again: typed word selected before tapping globe -> description
# prefilled with the selection, confirm replaces it with the link.
# Cancel leg: open overlay, Cancel, disk unchanged for that URL.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"
SRC=zzhyperlinksrc

seed() {
    local tmp b64
    tmp=$(mktemp); printf '%s' "$2" > "$tmp"; b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/$1.org'"
}
disk_has() {
    local i
    for i in $(seq 1 40); do
        adb_e shell "run-as $PKG cat files/notes/$SRC.org" 2>/dev/null | grep -qF -- "$1" && return 0
        sleep 1
    done
    echo "e2e: disk missing: $1" >&2; return 1
}
disk_lacks() {
    sleep 3
    if adb_e shell "run-as $PKG cat files/notes/$SRC.org" 2>/dev/null | grep -qF -- "$1"; then
        echo "e2e: disk should NOT contain: $1" >&2; return 1
    fi
    return 0
}
posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
set_posture() {
    local want="$1" target=0 waited
    [ -n "$(posture)" ] || return 0
    [ "$want" = unfold ] && target=2
    if [ "$(posture)" != "$target" ]; then
        if [ "$want" = fold ]; then adb_e emu fold >/dev/null 2>&1; else adb_e emu unfold >/dev/null 2>&1; fi
    fi
    waited=0
    while [ "$(posture)" != "$target" ] && [ "$waited" -lt 30 ]; do sleep 1; waited=$((waited+1)); done
    sleep 3
}
shot() {
    local idx=0 ids id
    if [ -n "$(posture)" ] && [ "$(posture)" = "0" ]; then idx=1; fi
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | grep -oE '[0-9]{10,}')
    id=$(printf '%s\n' "$ids" | sed -n "$((idx + 1))p")
    [ -z "$id" ] && id=$(printf '%s\n' "$ids" | head -1)
    adb_e shell screencap -d "$id" -p /data/local/tmp/e2e_hl.png >/dev/null 2>&1 || adb_e shell screencap -p /data/local/tmp/e2e_hl.png >/dev/null
    adb_e pull /data/local/tmp/e2e_hl.png "$E2E_OUT/$1.png" >/dev/null
    e2e_assert_status_bar_legible "$E2E_OUT/$1.png" "$1" || { echo "e2e: status bar illegible in $1" >&2; exit 1; }
}
notes_display() {
    adb_e shell dumpsys activity activities 2>/dev/null | tr -d '\r' | python3 -c '
import re, sys
for block in sys.stdin.read().split("Task{"):
    if "com.connor.notes" in block:
        m = re.search(r"displayId=(\d+)", block)
        if m: print(m.group(1)); break
'
}
INP_D=0
onscreen_desc_center() {
    local W; W=$(adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | head -1 | cut -d x -f1)
    e2e_dump | E2E_D="$1" E2E_W="$W" python3 -c '
import os, re, sys
want, W = os.environ["E2E_D"], int(os.environ["E2E_W"])
q = chr(34)
needle = "content-desc=" + q + want + q
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    tag = node.group(0)
    if needle not in tag: continue
    seg = tag.split("bounds=", 1)[-1]
    nums = [int(x) for x in re.findall(r"\d+", seg)[:4]]
    if len(nums) < 4: continue
    x1, y1, x2, y2 = nums
    if x1 >= 0 and x2 <= W and y2 > y1: print((x1+x2)//2, (y1+y2)//2); break
'
}
# Scroll the horizontal toolbar until DESC is fully on screen and stable, tap it.
tap_toolbar() {
    local desc="$1" i c p="" y x
    INP_D=$(notes_display); INP_D=${INP_D:-0}
    for i in $(seq 1 30); do
        c=$(onscreen_desc_center "$desc")
        if [ -n "$c" ]; then
            if [ "$c" = "$p" ]; then
                read -r x y <<< "$c"
                adb_e shell input -d "$INP_D" tap "$x" "$y"; sleep 2; return 0
            fi
            p="$c"; sleep 0.5; continue
        fi
        p=""
        y=""
        for d in Undo Bold Italic Code; do
            c=$(e2e_node_center "$d" 2>/dev/null || true); y=${c##* }
            [ -n "$y" ] && [ "$y" != "$c" ] && break
            y=""
        done
        [ -n "$y" ] || y=2100
        adb_e shell input -d "$INP_D" swipe 700 "$y" 200 "$y" 300 >/dev/null 2>&1 || true
        sleep 1
    done
    e2e_dump > "$E2E_OUT/fail-dump.xml" 2>/dev/null || true
    shot "fail-toolbar-$desc"
    echo "e2e: toolbar button not reachable: $desc" >&2; exit 1
}
# Scroll until DESC is on screen (no tap) - for the both-buttons screenshot.
# Requires a STABLE center (two identical dumps): a bar still carrying
# swipe momentum passes through fully-visible and settles elsewhere.
reveal_toolbar() {
    local desc="$1" i c p=""
    INP_D=$(notes_display); INP_D=${INP_D:-0}
    for i in $(seq 1 30); do
        c=$(onscreen_desc_center "$desc")
        if [ -n "$c" ]; then
            if [ "$c" = "$p" ]; then sleep 1; return 0; fi
            p="$c"; sleep 0.5; continue
        fi
        p=""
        local y=""
        for d in Undo Bold Italic Code; do
            c=$(e2e_node_center "$d" 2>/dev/null || true); y=${c##* }
            [ -n "$y" ] && [ "$y" != "$c" ] && break
            y=""
        done
        [ -n "$y" ] || y=2100
        adb_e shell input -d "$INP_D" swipe 700 "$y" 200 "$y" 300 >/dev/null 2>&1 || true
        sleep 1
    done
    echo "e2e: could not reveal: $desc" >&2; exit 1
}
wait_home() {
    local i
    for i in $(seq 1 45); do
        e2e_text_on_screen "New note" && return 0
        if e2e_text_on_screen "isn't responding"; then e2e_tap_text "Wait" || true; fi
        sleep 2
    done
    echo "e2e: home screen never appeared" >&2; exit 1
}
wait_home_try() { # like wait_home but returns status instead of exiting
    local i
    for i in $(seq 1 45); do
        e2e_text_on_screen "New note" && return 0
        if e2e_text_on_screen "isn't responding"; then e2e_tap_text "Wait" || true; fi
        # A relaunch can restore the last open note instead of home;
        # one BACK gets from a document/editor back toward the list.
        if [ "$i" = 12 ]; then adb_e shell input keyevent 4 || true; fi
        sleep 2
    done
    e2e_dump > "$E2E_OUT/fail-home-dump.xml" 2>/dev/null || true
    e2e_screenshot fail-home 2>/dev/null || true
    return 1
}
open_editor() {
    adb_e shell am force-stop "$PKG"
    e2e_launch "$PKG/.MainActivity"
    if ! wait_home_try; then
        # One relaunch retry: a launch right after a posture change can
        # land on a stale window and never reach the home list.
        adb_e shell am force-stop "$PKG"
        e2e_launch "$PKG/.MainActivity"
        wait_home_try || { echo "e2e: home screen never appeared" >&2; exit 1; }
    fi
    sleep 1
    e2e_tap_text "Search"
    e2e_wait_text "Search notes" 15 || { echo "e2e: search never opened" >&2; exit 1; }
    sleep 0.5
    adb_e shell input text "$SRC"
    e2e_wait_text "$SRC" 15 || { echo "e2e: search result never appeared" >&2; exit 1; }
    e2e_tap_text "$SRC"
    e2e_wait_text "Edit" 20 || { echo "e2e: document screen never appeared" >&2; exit 1; }
    # Tap Edit and VERIFY the editor really opened: a toolbar button with
    # on-screen bounds. e2e_wait_text alone is not proof (it also matches
    # off-screen/hidden nodes and its failure does not stop the script),
    # and a missed Edit tap leaves every later step running on the
    # document (reading) screen, where typing silently does nothing.
    local t i
    for t in 1 2 3; do
        e2e_tap_text "Edit"
        for i in $(seq 1 10); do
            [ -n "$(onscreen_desc_center 'Undo')" ] && break 2
            sleep 1
        done
    done
    [ -n "$(onscreen_desc_center 'Undo')" ] || { e2e_dump > "$E2E_OUT/fail-open-editor.xml" 2>/dev/null; echo "e2e: editor never opened" >&2; exit 1; }
    sleep 1
    INP_D=$(notes_display); INP_D=${INP_D:-0}
}
focus_end() {
    adb_e shell input -d "$INP_D" keyevent 123; sleep 0.3
}
# Tap inside the editor text field (the node whose text is the buffer).
# After several force-stop relaunches the editor can open WITHOUT input
# focus on the field: `input text` then does nothing and ENTER activates
# the focused top-bar button (back), landing on the reading screen.
# A real user taps the text first; do the same before typing.
tap_editor_text() {
    local c fx fy
    c=$(e2e_dump | python3 -c '
import re, sys
xml = sys.stdin.read(); best = None
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    if not tm or "Hyperlink source" not in tm.group(1): continue
    bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not bm: continue
    x1, y1, x2, y2 = map(int, bm.groups())
    area = (x2 - x1) * (y2 - y1)
    if best is None or area > best[0]: best = (area, x1 + 120, y1 + 40)
print(best[1], best[2]) if best else print("")
')
    [ -n "$c" ] || { echo "e2e: editor field not found for focus tap" >&2; exit 1; }
    read -r fx fy <<< "$c"
    adb_e shell input -d "$INP_D" tap "$fx" "$fy"; sleep 1
}
fill_dialog() { # URL DESCRIPTION_OR_EMPTY
    e2e_wait_text "Insert hyperlink" 20
    e2e_tap_text "Hyperlink URL"
    sleep 0.5
    adb_e shell input -d "$INP_D" text "$1"
    sleep 0.5
    if [ -n "$2" ]; then
        e2e_tap_text "Hyperlink description"
        sleep 0.5
        adb_e shell input -d "$INP_D" text "$2"
        sleep 0.5
    fi
    shot "${3:-dialog}"
    e2e_tap_text "Insert"
    sleep 2
}

adb_e shell am force-stop "$PKG"
e2e_launch "$PKG/.MainActivity"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
wait_home
seed "$SRC" "* Hyperlink source
body text here
"

# ---- folded: URL + description, both buttons side by side ---------------
set_posture fold
open_editor
reveal_toolbar "Link"
# Chain (Link) and globe (Insert hyperlink) must both be on screen now.
[ -n "$(onscreen_desc_center 'Link')" ] || { echo "e2e: Link not on screen beside globe" >&2; exit 1; }
[ -n "$(onscreen_desc_center 'Insert hyperlink')" ] || { echo "e2e: Insert hyperlink not on screen beside Link" >&2; exit 1; }
shot 01-toolbar-both-folded
tap_toolbar "Insert hyperlink"
fill_dialog "https://example.com/page" "ExampleSite" 02-dialog-folded
disk_has "[[https://example.com/page][ExampleSite]]"
shot 03-inserted-folded

# ---- cancel changes nothing ---------------------------------------------
open_editor
tap_toolbar "Insert hyperlink"
e2e_wait_text "Insert hyperlink" 20
e2e_tap_text "Hyperlink URL"
sleep 0.5
adb_e shell input -d "$INP_D" text "https://cancel.example"
sleep 0.5
e2e_tap_text "Cancel"
sleep 1
disk_lacks "cancel.example"

# ---- unfolded: empty description ----------------------------------------
set_posture unfold
open_editor
tap_toolbar "Insert hyperlink"
fill_dialog "https://bare.example.org" "" 04-dialog-unfolded
disk_has "[[https://bare.example.org]]"
shot 05-bare-inserted-unfolded
reveal_toolbar "Link"
[ -n "$(onscreen_desc_center 'Link')" ] && [ -n "$(onscreen_desc_center 'Insert hyperlink')" ] || { echo "e2e: both buttons not on screen unfolded" >&2; exit 1; }
shot 06-toolbar-both-unfolded

# ---- folded: selection prefill -------------------------------------------
set_posture fold
open_editor
# Reveal the globe BEFORE selecting: scrolling the bar while a text
# selection is active is unreliable (selection handles/floating toolbar
# interfere with the dump), so position the bar first, select, then tap
# the already-visible button directly.
reveal_toolbar "Insert hyperlink"
tap_editor_text
focus_end
adb_e shell input -d "$INP_D" keyevent 66; sleep 0.3
adb_e shell input -d "$INP_D" text "SelWord"; sleep 0.5
for i in 1 2 3 4 5 6 7; do adb_e shell input -d "$INP_D" keycombination SHIFT_LEFT DPAD_LEFT; sleep 0.15; done
sleep 1
# The typed word must be in the editor buffer (the field's text node);
# if it is not, the typing went to the wrong screen - stop with evidence.
if ! e2e_text_on_screen "SelWord"; then
    e2e_dump > "$E2E_OUT/fail-typing.xml" 2>/dev/null || true
    echo "e2e: SelWord not in editor after typing" >&2; exit 1
fi
echo "e2e: INP_D=$INP_D; disk after typing SelWord:"
adb_e shell "run-as $PKG cat files/notes/$SRC.org" 2>/dev/null || true
shot 07a-selected
c=$(onscreen_desc_center "Insert hyperlink")
if [ -n "$c" ]; then
    read -r tx ty <<< "$c"
    adb_e shell input -d "$INP_D" tap "$tx" "$ty"; sleep 2
else
    tap_toolbar "Insert hyperlink"
fi
e2e_wait_text "Insert hyperlink" 20
# Description prefilled with the selection: SelWord visible in the dialog.
e2e_wait_text "SelWord" 10
shot 07-selection-prefill
fill_dialog "https://sel.example.net" "" 07b-selection-dialog
disk_has "[[https://sel.example.net][SelWord]]"
shot 08-selection-inserted

echo "notes hyperlink: OK"
