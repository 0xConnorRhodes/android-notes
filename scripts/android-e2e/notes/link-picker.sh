#!/usr/bin/env bash
# notes link-picker - Option A editor link picker.
# Folded pass: open seeded source note in editor, tap toolbar Link,
# fuzzy-filter notes ("zzlnkgrd"), tap target note row -> whole-note
# link inserted and saved on disk.
# Unfolded pass (fold AVD only): reopen editor, Link, tap target's "#"
# button -> same sheet drills to headings with pinned "Link to whole
# note" row, filter "bds", tap Beds -> heading link inserted on disk.
# Separator passes: a spaced query ("zzlink sep") finds the hyphenated
# fixture note zzlink-sep-note in stage 1 (folded: whole-note link;
# unfolded: drill in), and a hyphenated query ("spaced-heading")
# finds its spaced heading "Spaced Heading Here" in stage 2.
# Screenshots in both postures with status-bar contrast asserts.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"
SRC=zzlinksrc
TGT=zzlinkgarden
SEP=zzlink-sep-note

seed() { # NAME CONTENT
    local tmp b64
    tmp=$(mktemp); printf '%s' "$2" > "$tmp"; b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/$1.org'"
}
disk_has() { # FRAGMENT FILE
    local i
    for i in $(seq 1 40); do
        adb_e shell "run-as $PKG cat files/notes/$2.org" 2>/dev/null | grep -qF -- "$1" && return 0
        sleep 1
    done
    echo "e2e: disk $2 missing: $1" >&2; return 1
}
posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
set_posture() { # fold|unfold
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
shot() { # NAME - screencap the display the app is on (fold-safe, like toolbar-buttons)
    local idx=0 ids id
    if [ -n "$(posture)" ] && [ "$(posture)" = "0" ]; then idx=1; fi
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | grep -oE '[0-9]{10,}')
    id=$(printf '%s\n' "$ids" | sed -n "$((idx + 1))p")
    [ -z "$id" ] && id=$(printf '%s\n' "$ids" | head -1)
    adb_e shell screencap -d "$id" -p /data/local/tmp/e2e_lp.png >/dev/null 2>&1 || adb_e shell screencap -p /data/local/tmp/e2e_lp.png >/dev/null
    adb_e pull /data/local/tmp/e2e_lp.png "$E2E_OUT/$1.png" >/dev/null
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
onscreen_desc_center() { # DESC - center only when fully within screen width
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
# Tap the toolbar Link button: the bar scrolls horizontally, so swipe
# it left (on the app's own display) until Link is fully on screen.
tap_link_button() {
    local i c p="" y x
    INP_D=$(notes_display); INP_D=${INP_D:-0}
    for i in $(seq 1 30); do
        c=$(onscreen_desc_center "Link")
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
    e2e_dump | grep -oE 'content-desc="[^"]*"' | sort -u >&2 || true
    echo "e2e: Link button not reachable" >&2; exit 1
}
dismiss_anr() { # startup ANR dialog under concurrent emulator load: choose Wait
    local i
    for i in 1 2 3 4 5 6; do
        if e2e_text_on_screen "isn't responding"; then e2e_tap_text "Wait" || true; sleep 2; else return 0; fi
    done
}
wait_home() { # home screen, dismissing a startup ANR whenever it appears
    local i
    for i in $(seq 1 45); do
        e2e_text_on_screen "New note" && return 0
        if e2e_text_on_screen "isn't responding"; then e2e_tap_text "Wait" || true; fi
        sleep 2
    done
    echo "e2e: home screen never appeared" >&2; exit 1
}
open_editor() {
    adb_e shell am force-stop "$PKG"
    e2e_launch "$PKG"
    wait_home
    sleep 1
    e2e_tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 0.5
    adb_e shell input text "$SRC"
    e2e_wait_text "$SRC" 15
    e2e_tap_text "$SRC"
    e2e_wait_text "Edit" 20
    e2e_tap_text "Edit"
    e2e_wait_text "Insert headline" 15
    sleep 1
}
hide_ime() {
    if adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
        adb_e shell input keyevent 66; sleep 1
    fi
}

adb_e shell am force-stop "$PKG"
e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
wait_home
seed "$SRC" "* Source note
body text here
"
seed "$TGT" "* Beds
raised beds
** North bed
* Paths
gravel
"
seed "$SEP" "* Spaced Heading Here
body
** Other Part
"

# ---- folded: whole-note link -------------------------------------------
set_posture fold
open_editor
tap_link_button
e2e_wait_text "Insert link" 20
e2e_wait_text "Search notes" 10
shot 01-picker-folded
adb_e shell input text "zzlnkgrd"
sleep 2
e2e_wait_text "$TGT" 15
shot 02-picker-filtered
# Fuzzy filter must also EXCLUDE non-matches: zzlinksrc does not
# contain z-z-l-n-k-g-r-d as a subsequence.
if e2e_text_on_screen "$SRC"; then echo "e2e: non-matching note $SRC still listed after fuzzy filter" >&2; exit 1; fi
hide_ime
e2e_tap_text "$TGT"
sleep 2
disk_has "[[file:zzlinkgarden.org][zzlinkgarden]]" "$SRC"
shot 03-whole-link-inserted

# ---- unfolded: heading link via drill-in --------------------------------
set_posture unfold
open_editor
tap_link_button
e2e_wait_text "Insert link" 20
adb_e shell input text "zzlnkgrd"
sleep 2
e2e_wait_text "$TGT" 15
hide_ime
# The "#" headings button for the (single filtered) target row.
e2e_tap_desc "Headings in $TGT"
sleep 2
e2e_wait_text "Link to whole note" 15
e2e_wait_text "Beds" 10
shot 04-headings-unfolded
adb_e shell input text "bds"
sleep 2
hide_ime
e2e_tap_text "Beds"
sleep 2
disk_has "[[file:zzlinkgarden.org::*Beds][Beds]]" "$SRC"
shot 05-heading-link-inserted

# ---- folded: spaced query finds hyphenated note -------------------------
set_posture fold
open_editor
tap_link_button
e2e_wait_text "Insert link" 20
adb_e shell input text "zzlink%ssep"
sleep 2
e2e_wait_text "$SEP" 15
shot 06-sep-filter-folded
hide_ime
e2e_tap_text "$SEP"
sleep 2
disk_has "[[file:zzlink-sep-note.org][zzlink-sep-note]]" "$SRC"
shot 07-sep-whole-link-inserted

# ---- unfolded: hyphenated query finds spaced heading --------------------
set_posture unfold
open_editor
tap_link_button
e2e_wait_text "Insert link" 20
adb_e shell input text "zzlink%ssep"
sleep 2
e2e_wait_text "$SEP" 15
shot 08-sep-filter-unfolded
hide_ime
e2e_tap_desc "Headings in $SEP"
sleep 2
e2e_wait_text "Link to whole note" 15
e2e_wait_text "Spaced Heading Here" 10
adb_e shell input text "spaced-heading"
sleep 2
e2e_wait_text "Spaced Heading Here" 15
shot 09-sep-headings-unfolded
hide_ime
e2e_tap_text "Spaced Heading Here"
sleep 2
disk_has "[[file:zzlink-sep-note.org::*Spaced Heading Here][Spaced Heading Here]]" "$SRC"
shot 10-sep-heading-link-inserted

echo "notes link-picker: OK"
