#!/usr/bin/env bash
# notes tag-picker - the "#" (Add tags) toolbar button and its B1 picker.
# Folded: worked example - cursor in body under "*** data types :python:",
# fuzzy "datatypes" matches data_types, tapping the already-present
# python row does nothing, check data_types + strings, create new tag
# "newtag", Insert -> heading on disk is exactly
# "*** data types :python:data_types:strings:newtag:" (python once).
# Unfolded: cursor on untagged heading "*** sorting algorithms", check
# loops -> "*** sorting algorithms :loops:".
# Folded: Cancel with a tag checked leaves the file unchanged.
# Folded: cursor before the first heading -> picker reports
# "No heading above the cursor", nothing inserted.
# Screenshots in both postures with status-bar contrast asserts.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"
SRC=zztagsrc

seed() { # CONTENT
    local tmp b64
    tmp=$(mktemp); printf '%s' "$1" > "$tmp"; b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    sleep 1
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/$SRC.org'"
}
disk_has() { # FRAGMENT
    local i
    for i in $(seq 1 40); do
        adb_e shell "run-as $PKG cat files/notes/$SRC.org" 2>/dev/null | grep -qF -- "$1" && return 0
        sleep 1
    done
    echo "e2e: disk missing: $1" >&2; return 1
}
disk_lacks() { # FRAGMENT
    sleep 3
    if adb_e shell "run-as $PKG cat files/notes/$SRC.org" 2>/dev/null | grep -qF -- "$1"; then
        echo "e2e: disk should NOT contain: $1" >&2; return 1
    fi
    return 0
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
shot() { # NAME
    local idx=0 ids id
    if [ -n "$(posture)" ] && [ "$(posture)" = "0" ]; then idx=1; fi
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | grep -oE '[0-9]{10,}')
    id=$(printf '%s\n' "$ids" | sed -n "$((idx + 1))p")
    [ -z "$id" ] && id=$(printf '%s\n' "$ids" | head -1)
    adb_e shell screencap -d "$id" -p /data/local/tmp/e2e_tp.png >/dev/null 2>&1 || adb_e shell screencap -p /data/local/tmp/e2e_tp.png >/dev/null
    adb_e pull /data/local/tmp/e2e_tp.png "$E2E_OUT/$1.png" >/dev/null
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
onscreen_desc_center() { # DESC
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
tap_toolbar() { # DESC
    local desc="$1" i c p="" y x ty=""
    INP_D=$(notes_display); INP_D=${INP_D:-0}
    for i in $(seq 1 40); do
        c=$(onscreen_desc_center "$desc")
        if [ -n "$c" ]; then
            if [ "$c" = "$p" ]; then
                read -r x y <<< "$c"
                adb_e shell input -d "$INP_D" tap "$x" "$y"; sleep 2; return 0
            fi
            p="$c"; sleep 0.5; continue
        fi
        p=""
        if [ -z "$ty" ]; then
            for d in Undo Bold Italic Code Link Quote; do
                c=$(e2e_node_center "$d" 2>/dev/null || true); ty=${c##* }
                [ -n "$ty" ] && [ "$ty" != "$c" ] && break
                ty=""
            done
        fi
        [ -n "$ty" ] || ty=2100
        adb_e shell input -d "$INP_D" swipe 800 "$ty" 100 "$ty" 300 >/dev/null 2>&1 || true
        sleep 1
    done
    e2e_dump | grep -oE 'content-desc="[^"]*"' | sort -u >&2 || true
    echo "e2e: toolbar button not reachable: $desc" >&2; exit 1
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
    INP_D=$(notes_display); INP_D=${INP_D:-0}
}
field_bounds() { # bounds of the editor field (largest text node)
    e2e_dump | python3 -c '
import re, sys
best = None; bestlen = -1
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    tag = node.group(0)
    m = re.search(r"bounds=..([0-9]+),([0-9]+)..([0-9]+),([0-9]+).", tag)
    if not m: continue
    ts = tag.find(" text=")
    l = 0
    if ts >= 0:
        rest = tag[ts + 7:]
        l = len(rest.split(chr(34))[0])
    if l >= bestlen:
        bestlen = l; best = m.groups()
if best: print(" ".join(best))
'
}
focus_end() { # caret at the very end of the document
    local b i
    for i in $(seq 1 8); do b=$(field_bounds); [ -n "$b" ] && break; sleep 1.5; done
    [ -z "$b" ] && { echo "e2e: editor field not found" >&2; exit 1; }
    read -r x1 y1 x2 y2 <<< "$b"
    adb_e shell input -d "$INP_D" tap $(((x1 + x2) / 2)) $((y2 - 40))
    sleep 0.4
    adb_e shell input -d "$INP_D" keyevent 123 # MOVE_END
    sleep 0.3
}
focus_start() { # caret in the first line (preamble, before any heading)
    local b i
    for i in $(seq 1 8); do b=$(field_bounds); [ -n "$b" ] && break; sleep 1.5; done
    [ -z "$b" ] && { echo "e2e: editor field not found" >&2; exit 1; }
    read -r x1 y1 x2 y2 <<< "$b"
    adb_e shell input -d "$INP_D" tap $((x1 + 60)) $((y1 + 25))
    sleep 0.4
    adb_e shell input -d "$INP_D" keyevent 122 # MOVE_HOME
    sleep 0.3
}
hide_ime() {
    if adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
        adb_e shell input keyevent 66; sleep 1
    fi
}
open_picker() {
    tap_toolbar "Add tags"
    e2e_wait_text "Add tags" 20
    e2e_wait_text "Search or new tag" 15
    sleep 1
}

adb_e shell am force-stop "$PKG"
e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
wait_home

# ---- folded: worked example (body cursor, multi-check, new tag) --------
set_posture fold
seed '* donor :data_types:strings:
*** data types :python:
body text here'
open_editor
focus_end
open_picker
e2e_wait_text "data_types" 10
e2e_wait_text "strings" 10
e2e_wait_text "python" 10
e2e_wait_text "already on heading" 10
shot 01-picker-folded
# Fuzzy: "datatypes" (no separator) must still match data_types.
adb_e shell input text "datatypes"
sleep 2
e2e_wait_text "data_types" 15
if e2e_text_on_screen "strings"; then echo "e2e: strings still listed after datatypes filter" >&2; exit 1; fi
shot 02-picker-fuzzy
e2e_tap_desc "Clear" || true
sleep 1
e2e_wait_text "strings" 15
hide_ime
# Tapping the already-present python row must not check it again.
e2e_tap_text "python"; sleep 1
e2e_tap_text "data_types"; sleep 1
e2e_tap_text "strings"; sleep 1
shot 03-picker-checked
# Create a brand new tag.
e2e_tap_desc "Tag picker search"; sleep 1
adb_e shell input text "newtag"
sleep 2
e2e_wait_text 'Add new tag "newtag"' 15
shot 04-picker-create-row
hide_ime
e2e_tap_text 'Add new tag "newtag"'; sleep 1
hide_ime
e2e_tap_text "Insert"
disk_has '*** data types :python:data_types:strings:newtag:'
count=$(adb_e shell "run-as $PKG cat files/notes/$SRC.org" 2>/dev/null | grep -o ':python:' | wc -l)
[ "$count" = "1" ] || { echo "e2e: :python: occurs $count times, want 1" >&2; exit 1; }
disk_has 'body text here'
shot 05-inserted-folded

# ---- unfolded: heading cursor on an untagged heading --------------------
set_posture unfold
seed '* donor :loops:
*** sorting algorithms'
open_editor
focus_end
open_picker
e2e_wait_text "loops" 10
shot 06-picker-unfolded
hide_ime
e2e_tap_text "loops"; sleep 1
hide_ime
e2e_tap_text "Insert"
disk_has '*** sorting algorithms :loops:'
shot 07-inserted-unfolded

# ---- folded: cancel discards ---------------------------------------------
set_posture fold
seed '* donor :data_types:strings:
*** data types :python:
body text here'
open_editor
focus_end
open_picker
hide_ime
e2e_tap_text "data_types"; sleep 1
hide_ime
e2e_tap_text "Cancel"
disk_lacks ':python:data_types:'
disk_has '*** data types :python:'
shot 08-cancel-folded

# ---- folded: no heading above the cursor ----------------------------------
seed 'preamble line
*** tagged :xtag:
body'
open_editor
focus_start
tap_toolbar "Add tags"
e2e_wait_text "No heading above the cursor" 20
shot 09-no-heading-folded
e2e_tap_text "Cancel"
disk_has '*** tagged :xtag:'
disk_lacks ':xtag:xtag:'

echo "notes tag-picker: OK"
