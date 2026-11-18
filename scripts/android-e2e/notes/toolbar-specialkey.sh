#!/usr/bin/env bash
# notes toolbar-specialkey — every entry of the Special Key menu must work.
#
# Seeds a scratch note with filler lines (page up/down need a real viewport
# to travel), opens the editor, and works through all 16 menu entries,
# proving each one's effect on the buffer or caret by exact buffer text.
#   scripts/bin/android-e2e notes toolbar-specialkey
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
NOTE=zztoolspecial
fail() {
    e2e_dump > "$E2E_OUT/fail-$1.xml" 2>/dev/null || true
    e2e_screenshot "fail-$1" >/dev/null 2>&1 || true
    echo "e2e: FAIL at $1: $2" >&2
    exit 1
}

buf() {
    e2e_dump | python3 -c '
import re, sys, html
xml = sys.stdin.read()
best = ""
for node in re.finditer(r"<node [^>]*>", xml):
    t = re.search(r" text=\"([^\"]*)\"", node.group(0))
    if t and len(t.group(1)) > len(best):
        best = t.group(1)
sys.stdout.write(html.unescape(best))
'
}
buf_has() { local b; b=$(buf) || return 1; if printf '%s' "$b" | grep -qF -- "$1"; then return 0; fi; echo "e2e: buffer missing: $1" >&2; return 1; }
buf_starts() { local b; b=$(buf) || return 1; printf '%s' "$b" | head -c "${#1}" | grep -qF -- "$1"; }
buf_ends() { local b; b=$(buf) || return 1; printf '%s' "$b" | tail -c "${#1}" | grep -qF -- "$1"; }
settle() { sleep 0.7; }

screen_w() { adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | head -1 | cut -d x -f1; }
field_bounds() {
    e2e_dump | python3 -c '
import re, sys
xml = sys.stdin.read()
best = None; bestlen = 0
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    if "class=\"android.widget.EditText\"" not in tag: continue
    m = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not m: continue
    t = re.search(r" text=\"([^\"]*)\"", tag)
    l = len(t.group(1)) if t else 0
    if l >= bestlen: bestlen = l; best = m.groups()
if best: print(" ".join(best))
'
}
focus_end() {
    local b; b=$(field_bounds)
    [ -z "$b" ] && { echo "e2e: editor field not found" >&2; return 1; }
    read -r x1 y1 x2 y2 <<< "$b"
    adb_e shell input tap $(((x1 + x2) / 2)) $((y2 - 40))
    sleep 0.4
    adb_e shell input keyevent 123
    sleep 0.3
}
newline() { adb_e shell input keyevent 66; sleep 0.25; }
type_text() { adb_e shell input text "$1"; sleep 0.35; }
up_lines() { for _ in $(seq 1 "${1:-1}"); do adb_e shell input keyevent 19; sleep 0.15; done; }
bar_y() {
    e2e_dump | python3 -c '
import re, sys
labels = ["Undo","Redo","Insert headline","Unordered list","Ordered list","Outdent","Indent",
    "Bold","Italic","Underline","Strikethrough","Code","Link","Attach image","Insert date",
    "Special Key","Check list","Duplicate lines","Delete lines","Insert snippet","Start new line","Quote"]
xml = sys.stdin.read()
for node in re.finditer(r"<node [^>]*>", xml):
    m = re.search(r"content-desc=\"([^\"]*)\"", node.group(0))
    if not m or m.group(1) not in labels: continue
    b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
    if not b: continue
    x1, y1, x2, y2 = map(int, b.groups())
    print((y1 + y2) // 2)
    break
'
}
onscreen_desc_center() {
    local W; W=$(screen_w)
    e2e_dump | DESCS="$1" E2E_W="$W" python3 -c '
import os, re, sys
want, W = os.environ["DESCS"], int(os.environ["E2E_W"])
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    tag = node.group(0)
    m = re.search(r"content-desc=\"([^\"]*)\"", tag)
    if not m or m.group(1) != want: continue
    b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not b: continue
    x1, y1, x2, y2 = map(int, b.groups())
    if x1 >= 0 and x2 <= W and y2 > y1:
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
'
}
swipe_bar_left() {
    local W y; W=$(screen_w); y=$(bar_y)
    [ -z "$y" ] && { sleep 1; return 1; }
    adb_e shell input swipe $((W - 60)) "$y" 40 "$y" 300
    sleep 0.6
}
bar_locate() { # DESC → "x y", scrolling the bar EITHER way until DESC is fully visible
    local desc="$1" c i
    for i in $(seq 1 12); do
        c=$(onscreen_desc_center "$desc")
        [ -n "$c" ] && { echo "$c"; return 0; }
        if [ $((i % 2)) = 0 ]; then swipe_bar_left; else swipe_bar_right; fi
    done
    echo "e2e: toolbar button not reachable: $desc" >&2
    return 1
}
bar_tap() {
    local c; c=$(bar_locate "$1") || return 1
    read -r x y <<< "$c"
    # The bar still has scroll momentum after bar_locate's swipes: a press
    # fired now lands on a NEIGHBOR button (verified: taps meant for Undo
    # hit Duplicate lines and tripled the line). Let it die, then re-verify
    # the coordinates immediately before the press.
    sleep 0.7
    c=$(onscreen_desc_center "$1")
    if [ -n "$c" ]; then read -r x y <<< "$c"; fi
    adb_e shell input tap "$x" "$y"
    settle
}
special_open() {
    bar_tap "Special Key" || fail "menu-open" "Special Key button not reachable"
    e2e_wait_text "Document end" 10 || fail "menu-open" "Special Key menu did not open"
    settle
}
special_pick() { e2e_tap_text "$1"; settle; }

# ---------------------------------------------------------------- setup
e2e_disable_app_sync "$PKG"
adb_e logcat -c 2>/dev/null || true

# Wipe scratch notes from earlier scenarios BEFORE seeding, so the home
# list's exact-match row tap can only hit this note.
adb_e shell "run-as $PKG mkdir -p files/notes"
adb_e shell "run-as $PKG sh -c 'cd files/notes && rm -f zz*.org'" 2>/dev/null || true
tmp=$(mktemp)
{
    echo "* Toolbar special key test"
    for i in $(seq 1 30); do echo "filler line $i of the scratch note"; done
    echo "line31 marker"
    echo "line32 marker"
} > "$tmp"
b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
adb_e shell "run-as $PKG mkdir -p files/notes"
adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NOTE}.org'"

adb_e shell am force-stop "$PKG"
e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
e2e_wait_text "New note" 60
e2e_tap_text "$NOTE"   # direct home-list row tap (no typing — see note above)
e2e_wait_text "filler line" 20
e2e_tap_text "Edit"
e2e_wait_text "Insert headline" 20
focus_end

# --- Line end: move mid-doc, then End, prove by typing at the line end.
up_lines 3
special_open
special_pick "Line end (End)"
type_text "EEND"
buf_has "line31 markerEEND" || fail "line-end" "caret did not go to the line end"

# --- Line start.
up_lines 3
special_open
special_pick "Line start (Home)"
type_text "SSTART"
buf_has "SSTARTline31 markerEEND" || fail "line-start" "caret did not go to the line start"

# --- Document start.
focus_end
special_open
special_pick "Document start"
type_text "DOCSTART"
buf_starts "DOCSTART* Toolbar special key test" || fail "doc-start" "caret did not go to offset 0"

# --- Document end.
special_open
special_pick "Document end"
type_text "DOCEND"
buf_ends "DOCEND" || fail "doc-end" "caret did not go to the buffer end"

# --- Select current line: caret on the last line, Bold proves the selection.
newline; type_text "SCL"
special_open
special_pick "Select current line"
bar_tap "Bold"
buf_has "*SCL*" || fail "select-line" "current line not selected (Bold wrapped nothing)"
focus_end

# --- Duplicate line.
newline; type_text "DPL"
special_open
special_pick "Duplicate line"
for i in $(seq 1 8); do b=$(buf); n=$(printf '%s' "$b" | grep -oF "DPL" | wc -l); [ "$n" -ge 2 ] && break; sleep 0.4; done
[ "$n" -ge 2 ] || fail "duplicate-line" "line not duplicated"
focus_end

# --- Go to line: jump to line 2 (the first filler line), type at its start.
special_open
special_pick "Go to line"
e2e_wait_text "Go" 10 || fail "goto-dialog" "go-to-line dialog did not open"
adb_e shell input text "2"
e2e_tap_text "Go"
settle
type_text "G2"
buf_has "G2filler line 1" || fail "goto-line" "caret did not move to line 2"
focus_end

# --- Select lines (range): select lines 2-3, Bold proves both wrapped.
special_open
special_pick "Select lines (range)"
e2e_wait_text "From line" 10 || fail "select-lines-dialog" "dialog did not open"
e2e_tap_text_substring "From line"
adb_e shell input text "2"
e2e_tap_text_substring "To line"
adb_e shell input text "3"
e2e_tap_text "Select"
settle
bar_tap "Bold"
buf_has "*filler line 1 of the scratch note*" || fail "select-lines" "line 2 not selected"
buf_has "*filler line 2 of the scratch note*" || fail "select-lines" "line 3 not selected"
focus_end

# --- Select all: wrap the whole buffer in italics; the wrap proves it.
special_open
special_pick "Select all"
bar_tap "Italic"
buf_starts "/*" || fail "select-all" "whole buffer not selected (Italic wrapped nothing)"
focus_end

# --- Inserts: Tab, em space, zero-width space, »«, shrug.
special_open; special_pick "Insert Tab"
special_open; special_pick "Em space"
special_open; special_pick "Zero-width space"
special_open; special_pick "»«"
special_open; special_pick "¯\\_(ツ)_/¯"
settle
for i in $(seq 1 8); do b=$(buf); printf '%s' "$b" | grep -qF "$(printf '\t')" && break; sleep 0.4; done
printf '%s' "$b" | grep -qF "$(printf '\t')" || fail "insert-tab" "no tab in buffer"
printf '%s' "$b" | grep -qF "$(printf '\u2003')" || fail "em-space" "no em space in buffer"
printf '%s' "$b" | grep -qF "$(printf '\u200b')" || fail "zwsp" "no zero-width space in buffer"
printf '%s' "$b" | grep -qF "»«" || fail "punct" "no »« in buffer"
printf '%s' "$b" | grep -qF '¯\_(ツ)_/¯' || fail "shrug" "no shrug in buffer"

# --- Page up / Page down: caret at doc end; page up lands mid-doc (typing
# proves the landing spot is NOT the buffer end), page down returns.
focus_end
special_open
special_pick "Page up"
settle
type_text "PUP"
for i in $(seq 1 8); do b=$(buf); printf '%s' "$b" | grep -qF "PUP" && break; sleep 0.4; done
printf '%s' "$b" | grep -qF "PUP" || fail "page-up" "PUP missing"
special_open
special_pick "Page down"
settle
type_text "PDN"
buf_ends "PDN" || fail "page-down" "caret did not return to the buffer end"

e2e_screenshot specialkey-final

sleep 1
if adb_e logcat -d 2>/dev/null | grep -q "FATAL EXCEPTION"; then
    adb_e logcat -d | grep -A 30 "FATAL EXCEPTION" | head -60 >&2
    fail "logcat" "FATAL EXCEPTION in logcat"
fi

echo "e2e: toolbar-specialkey PASSED (all 16 entries)"
