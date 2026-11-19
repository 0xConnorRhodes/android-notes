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
# Gentle nudges, not full-width flings: a violent swipe flings the bar past
# the target and the momentum never settles inside the search loop.
swipe_bar_left() { # reveal the bar's right side
    local W y
    W=$(screen_w); y=$(bar_y)
    [ -z "$y" ] && { sleep 1; return 1; }
    adb_e shell input swipe $((W - 350)) "$y" 150 "$y" 500
    sleep 0.7
}
swipe_bar_right() { # reveal the bar's left side
    local W y
    W=$(screen_w); y=$(bar_y)
    [ -z "$y" ] && { sleep 1; return 1; }
    adb_e shell input swipe 150 "$y" $((W - 350)) "$y" 500
    sleep 0.7
}
bar_locate() { # DESC → "x y" — waits until DESC is visible AND stationary
    local desc="$1" c p="" i
    for i in $(seq 1 40); do
        c=$(onscreen_desc_center "$desc")
        if [ -n "$c" ]; then
            # Chained swipes build fling momentum; a tap at coords from a
            # moving bar lands on whatever button arrives there. Only
            # return when two consecutive dumps give the same position.
            if [ "$c" = "$p" ]; then echo "$c"; return 0; fi
            p="$c"
            sleep 0.4
            continue
        fi
        if [ -n "$p" ]; then
            # Seen but gone again: momentum carried it off an edge — chase it
            # back, alternating so a boundary bounce can't strand the search.
            if [ $((i % 2)) = 0 ]; then swipe_bar_right; else swipe_bar_left; fi
            p=""
            sleep 0.5
            continue
        fi
        # Sweep back toward the START first, then walk forward.
        if [ "$i" -le 5 ]; then swipe_bar_right; else swipe_bar_left; fi
    done
    echo "e2e: toolbar button not reachable: $desc" >&2
    return 1
}
bar_tap() { # DESC — scroll the bar until DESC is fully on-screen, tap it
    local c
    c=$(bar_locate "$1") || return 1
    read -r x y <<< "$c"
    # Re-verify coordinates right before the press (momentum + dump latency
    # can shift the bar).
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
special_pick() { # LABEL — tap a menu entry, scrolling the dialog list to it
    local i
    for i in $(seq 1 10); do
        if e2e_text_on_screen "$1"; then
            e2e_tap_text "$1"
            settle
            return 0
        fi
        adb_e shell input swipe 540 1600 540 800 300   # scroll the dialog list
        sleep 0.7
    done
    fail "entry-$1" "Special Key menu entry not reachable"
}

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
# The home list groups the vault into folders — open via the search overlay.
e2e_tap_text "Search"
e2e_wait_text "Search notes" 15
sleep 0.5
adb_e shell input text "$NOTE"
sleep 2
e2e_wait_text "$NOTE" 15
e2e_tap_text "$NOTE"
e2e_wait_text "filler line" 20
e2e_tap_text "Edit"
e2e_wait_text "Insert headline" 20
focus_end

# --- Line end / line start: on a fresh marker line, deterministic.
focus_end; newline; type_text "LNMK"
special_open
special_pick "Line start (Home)"
type_text "SSTART"
buf_has "SSTARTLNMK" || fail "line-start" "caret did not go to the line start"
special_open
special_pick "Line end (End)"
type_text "EEND"
buf_has "SSTARTLNMKEEND" || fail "line-end" "caret did not go to the line end"
focus_end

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
for i in $(seq 1 15); do b=$(buf); n=$(printf '%s' "$b" | grep -oF "DPL" | wc -l); [ "$n" -ge 2 ] && break; sleep 2; done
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
# A multi-line selection wraps as one span: star at line 2's start, star at
# line 3's end (line 2 already carries the G2 marker).
buf_has "*G2filler line 1 of the scratch note" || fail "select-lines" "line 2 not selected"
buf_has "filler line 2 of the scratch note*" || fail "select-lines" "line 3 not selected"
focus_end

# --- Select all: wrap the whole buffer in italics; the wrap proves it.
special_open
special_pick "Select all"
bar_tap "Italic"
# The whole buffer wraps: leading slash before DOCSTART, trailing slash after.
buf_starts "/DOCSTART" || fail "select-all" "whole buffer not selected (Italic wrapped nothing)"
buf_ends "DPL/" || fail "select-all" "whole buffer not selected (no trailing slash)"
focus_end

# --- Inserts: Tab, em space, zero-width space, guillemets, shrug (assert each).
special_open; special_pick "Insert Tab"
buf_has "$(printf '\t')" || fail "insert-tab" "no tab in buffer"
special_open; special_pick "Em space"
buf_has "$(printf '\u2003')" || fail "em-space" "no em space in buffer"
special_open; special_pick "Zero-width space"
buf_has "$(printf '\u200b')" || fail "zwsp" "no zero-width space in buffer"
special_open; special_pick "»«"
buf_has "»«" || fail "punct" "no guillemets in buffer"
special_open; special_pick "¯\\_(ツ)_/¯"
buf_has '¯\_(ツ)_/¯' || fail "shrug" "no shrug in buffer"

# --- Page up / Page down: caret at doc end; page up lands mid-doc (typing
# proves the landing spot is NOT the buffer end), page down returns.
focus_end
special_open
special_pick "Page up"
settle
type_text "PUP"
for i in $(seq 1 15); do b=$(buf); printf '%s' "$b" | grep -qF "PUP" && break; sleep 2; done
printf '%s' "$b" | grep -qF "PUP" || fail "page-up" "PUP missing"
special_open
special_pick "Page down"
settle
type_text "PDN"
# Page down must have moved the caret DOWN a viewport: PDN lands on a later
# line than PUP (the buffer is longer than one viewport with test junk).
b=$(buf)
printf '%s' "$b" > page-dump.txt
python3 - page-dump.txt <<'PY' || fail "page-down" "PDN not below PUP"
import sys
lines = open(sys.argv[1]).read().split("\n")
pup = next(i for i, l in enumerate(lines) if "PUP" in l)
pdn = next(i for i, l in enumerate(lines) if "PDN" in l)
assert pdn > pup, f"PUP line {pup}, PDN line {pdn}"
PY

e2e_screenshot specialkey-final

sleep 1
if adb_e logcat -d 2>/dev/null | grep -q "FATAL EXCEPTION"; then
    adb_e logcat -d | grep -A 30 "FATAL EXCEPTION" | head -60 >&2
    fail "logcat" "FATAL EXCEPTION in logcat"
fi

echo "e2e: toolbar-specialkey PASSED (all 16 entries)"
