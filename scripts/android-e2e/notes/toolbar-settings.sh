#!/usr/bin/env bash
# notes toolbar-settings — the Edit toolbar settings screen.
#
# Exercises the whole customization surface: one row per button with icon +
# switch, reorder via up/down buttons AND via the drag handle, per-button
# hide/show returning to its slot, the whole-bar switch, and the factory
# reset (order + visibility + bar switch all back to shipped defaults).
# After each change, the note editor is re-opened and the live bar is
# checked against the new prefs — the bar must never keep a stale order.
#   scripts/bin/android-e2e notes toolbar-settings
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
NOTE=zztoolsettings
fail() {
    e2e_dump > "$E2E_OUT/fail-$1.xml" 2>/dev/null || true
    e2e_screenshot "fail-$1" >/dev/null 2>&1 || true
    echo "e2e: FAIL at $1: $2" >&2
    exit 1
}
settle() { sleep 0.8; }

screen_w() { adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | head -1 | cut -d x -f1; }
screen_h() { adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | head -1 | cut -d x -f2; }

# Position (dump order) of the first node whose text or content-desc is EXACTLY t.
label_pos() { # t
    e2e_dump | E2E_T="$1" python3 -c '
import os, re, sys
t = os.environ["E2E_T"]
found = -1
for i, node in enumerate(re.finditer(r"<node [^>]*>", sys.stdin.read())):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    dm = re.search(r"content-desc=\"([^\"]*)\"", tag)
    if t in ((tm and tm.group(1)), (dm and dm.group(1))):
        found = i
        break
print(found)
'
}
pos_before() { # A B — true if A's label sits before B's in the dump
    local a b; a=$(label_pos "$1"); b=$(label_pos "$2")
    [ "$a" -ge 0 ] && [ "$b" -ge 0 ] && [ "$a" -lt "$b" ]
}
scroll_until_text() { # TEXT — swipe the list (gently, no fling) until TEXT shows
    local i
    for i in $(seq 1 24); do
        if e2e_text_on_screen "$1"; then sleep 1.2; return 0; fi
        if [ $((i % 7)) -lt 5 ]; then
            # reveal items below (short swipe, no fling momentum)
            adb_e shell input swipe 540 $(( $(screen_h) - 300 )) 540 $(( $(screen_h) - 1100 )) 500
        else
            # target may sit ABOVE us
            adb_e shell input swipe 540 900 540 $(( $(screen_h) - 400 )) 500
        fi
        sleep 1.2
    done
    return 1
}

bar_y() {
    e2e_dump | python3 -c '
import re, sys
labels = ["Undo","Redo","Insert headline","Unordered list","Ordered list","Outdent","Indent",
    "Bold","Italic","Underline","Strikethrough","Code","Link","Insert hyperlink","Attach image","Insert date",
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
onscreen_text_center() { # TEXT — center of a fully-visible text node
    local W; W=$(screen_w)
    e2e_dump | TEXT="$1" E2E_W="$W" python3 -c '
import os, re, sys
want, W = os.environ["TEXT"], int(os.environ["E2E_W"])
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    tag = node.group(0)
    m = re.search(r" text=\"([^\"]*)\"", tag)
    if not m or m.group(1) != want: continue
    b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not b: continue
    x1, y1, x2, y2 = map(int, b.groups())
    if x1 >= 0 and x2 <= W and y2 > y1:
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
'
}

toggle_switch_and_verify() { # DESC WANT(true|false) — tap until checked==WANT
    # Only tap when the switch reads the SAME state across two dumps (the
    # list/scroll settle; a mid-settle tap stops momentum instead of
    # toggling), and never double-tap a state we just can't read stably.
    # Re-anchor the row before each tap: under heavy host load a tap fired
    # while the list has drifted lands on whatever row moved into the old
    # coordinates (verified: Quote stayed off through six taps this way).
    local desc="$1" want="$2" state state2 i
    for i in 1 2 3 4 5 6 7 8 9; do
        sleep 1
        state=$(e2e_node_attr "$desc" checked)
        sleep 1
        state2=$(e2e_node_attr "$desc" checked)
        if [ "$state" != "$state2" ]; then continue; fi
        if [ "$state" = "$want" ]; then return 0; fi
        if [ -n "$state" ]; then
            scroll_until_text "$desc" || true
            e2e_tap_text "$desc"
        fi
    done
    state=$(e2e_node_attr "$desc" checked)
    [ "$state" = "$want" ]
}
open_settings_toolbar() { # from anywhere: home → Menu → Settings → Edit toolbar
    adb_e shell am force-stop "$PKG"
    e2e_launch "$PKG"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    e2e_wait_text "New note" 60
    e2e_dismiss_cling
    e2e_tap_text "Menu"
    e2e_wait_text "Settings" 10
    e2e_tap_text "Settings"
    e2e_wait_text "Edit toolbar" 15
    e2e_tap_text "Edit toolbar"
    e2e_wait_text "Changes apply to open editors immediately" 15   # screen top marker
    settle
}
open_editor_and_bar() { # open the note's editor; echo the bar desc order into a file
    adb_e shell input keyevent 4; settle   # settings → settings home
    adb_e shell input keyevent 4; settle   # settings home → notes home
    e2e_tap_text "$NOTE"
    e2e_wait_text "Settings bar note" 20
    e2e_tap_text "Edit"
    sleep 2.5   # editor opens; no toolbar-dependent wait (the bar may be hidden)
    settle
    # Collect the bar's button order by scrolling it: only near-viewport
    # buttons carry usable bounds in the dump. Ordered fragments are merged
    # (first-seen order) until all 23 are seen. Dump-to-file first: a
    # `e2e_dump | python3 -` pipe cannot coexist with a heredoc program.
    local W; W=$(screen_w)
    : > "$1"
    collect_bar_row() { # OUTFILE → "count lasty" (merges unseen buttons in dump order)
        e2e_dump > bar-dump.xml
        python3 -c '
import re, sys
labels = ["Undo","Redo","Insert headline","Unordered list","Ordered list","Outdent","Indent",
    "Bold","Italic","Underline","Strikethrough","Code","Link","Insert hyperlink","Attach image","Insert date",
    "Special Key","Check list","Duplicate lines","Delete lines","Insert snippet","Start new line","Quote"]
xml = open("bar-dump.xml").read()
have = [l.strip() for l in open(sys.argv[1]) if l.strip()]
seen = set(have)
lasty = 0
for node in re.finditer(r"<node [^>]*>", xml):
    m = re.search(r"content-desc=\"([^\"]*)\"", node.group(0))
    b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
    if not m or not b or m.group(1) not in labels: continue
    x1, y1, x2, y2 = map(int, b.groups())
    lasty = (y1 + y2) // 2
    if m.group(1) not in seen:
        have.append(m.group(1)); seen.add(m.group(1))
open(sys.argv[1], "w").write("\n".join(have) + "\n")
print(len(have), lasty)
' "$1"
    }
    # Three leftward passes with narrow overlapping swipes; each pass resets
    # to the bar's start first, so window boundaries can't permanently skip a
    # button (the merge dedupes, first-seen order wins). The reset swipe must
    # NOT start near the left edge: on the pooled AVDs' gesture nav an
    # edge-adjacent swipe IS the system back gesture and closes the editor
    # mid-collect (the failure mode toolbar-buttons' verify_bar_set avoids by
    # never swiping). x=150 is past the inset zone on every device class.
    for pass in 1 2 3; do
        for _ in $(seq 1 10); do
            read -r _c lasty < <(collect_bar_row "$1")
            if [ -z "$lasty" ] || [ "$lasty" -le 0 ]; then break; fi
            adb_e shell input swipe 150 "$lasty" $((W - 60)) "$lasty" 250
            sleep 0.5
        done
        for _ in $(seq 1 16); do
            read -r count lasty < <(collect_bar_row "$1")
            [ "$count" -ge 23 ] && break 2
            [ "$lasty" -gt 0 ] || break   # no toolbar buttons at all (bar hidden)
            adb_e shell input swipe $((W - 180)) "$lasty" $((W - 180 - 380)) "$lasty" 300
            sleep 0.6
        done
    done
    adb_e shell input keyevent 4; settle   # editor → document
    adb_e shell input keyevent 4; settle   # document → home
}

# ---------------------------------------------------------------- setup
e2e_disable_app_sync "$PKG"
adb_e logcat -c 2>/dev/null || true

tmp=$(mktemp)
printf '* Settings bar note\n' > "$tmp"
b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
adb_e shell "run-as $PKG mkdir -p files/notes"
adb_e shell "run-as $PKG mkdir -p files/notes"
adb_e shell "run-as $PKG sh -c 'cd files/notes && rm -f zz*.org'" 2>/dev/null || true
adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NOTE}.org'"

open_settings_toolbar

# --- Screen content: explanatory header, whole-bar switch, reset row, 23 rows.
e2e_assert_text "Changes apply to open editors immediately" || fail "header" "explanatory text missing"
e2e_assert_text "Show toolbar" || fail "show-toolbar" "whole-bar row missing"
scroll_until_text "Reset toolbar to defaults" || fail "reset-row" "reset row missing"
for d in Bold Quote "Special Key" "Insert snippet"; do
    scroll_until_text "$d" || fail "row-$d" "button row missing: $d"
done
e2e_screenshot 01-settings-screen

# --- Reorder via the UP button: "Move Italic up" swaps Bold/Italic.
# Tap-and-verify retry: under load a tap can land while the list is still
# settling and no-op (same treatment toggle_switch_and_verify gives switches).
scroll_until_text "Move Italic up" || fail "up-btn" "Move Italic up not reachable"
for i in 1 2 3 4 5 6; do
    if pos_before "Italic" "Bold"; then break; fi
    e2e_tap_text "Move Italic up"
    settle
done
pos_before "Italic" "Bold" || fail "reorder-up" "Italic did not move above Bold"
e2e_screenshot 02-after-move-italic-up

# --- Reorder via DRAG: long-press Bold's handle, then drag down several rows.
# Whole-drag retry: a drag whose MOVE stream races the long-press window can
# scroll the list instead of lifting the row; verify the move and retry.
scroll_until_text "Drag to reorder Bold" || fail "drag-handle" "Bold handle not reachable"
p1=$(label_pos Bold)
dragged=0
for attempt in 1 2 3; do
    read -r hx hy <<< "$(onscreen_desc_center 'Drag to reorder Bold')"
    [ -n "$hy" ] || { scroll_until_text "Drag to reorder Bold" || fail "drag-handle" "Bold handle lost"; continue; }
    adb_e shell input motionevent DOWN "$hx" "$hy"
    sleep 0.9   # long-press window
    for dy in 20 40 60 80 100 120 140 160 180 200 220 240 260 280 300 320; do
        adb_e shell input motionevent MOVE "$hx" $((hy + dy))
        sleep 0.05
    done
    adb_e shell input motionevent UP "$hx" $((hy + 320))
    sleep 1.5
    # A dump can transiently fail (rc 141 family) and label_pos reads that as
    # "not found", so retry each measurement.
    p2=-1
    for _ in 1 2 3 4 5 6; do
        p2=$(label_pos Bold)
        [ "$p2" -ge 0 ] && break
        adb_e shell input swipe 540 $(( $(screen_h) - 400 )) 540 600 300
        sleep 1
    done
    echo "e2e: Bold row $p1 -> $p2 after drag (attempt $attempt)"
    [ "$p2" -ge $((p1 + 2)) ] && { dragged=1; break; }
    p1=$p2
    scroll_until_text "Drag to reorder Bold" || fail "drag-handle" "Bold handle lost"
done
[ "$dragged" = 1 ] || fail "reorder-drag" "Bold did not move down (drag handle)"
e2e_screenshot 03-after-drag-bold-down

# --- Persisted order applies to the editor bar (settings → editor round trip).
open_editor_and_bar "$E2E_OUT/bar-reordered.txt"
python3 - "$E2E_OUT/bar-reordered.txt" <<'PY' || { echo "e2e: bar order wrong after reorder" >&2; exit 1; }
import sys
order = open(sys.argv[1]).read().splitlines()
assert order.index("Italic") < order.index("Bold"), "Italic not before Bold on the bar"
# The drag moved Bold past Underline (2+ rows below its post-move-up slot).
assert "Underline" in order and "Bold" in order, f"bar incomplete: {order}"
assert order.index("Bold") > order.index("Underline"), "Bold did not move past Underline"
assert len(order) == 23, f"bar shows {len(order)} buttons, not 23"
PY
echo "e2e: reorder (up + drag) applied to the editor bar"

# --- Reorder via ROW LONG-PRESS (2026-11-21): lift the Italic ROW itself —
# pressing on its label, NOT on the drag handle — and drag it UP two-plus
# rows. The row gesture and the handle must behave identically. Same
# whole-drag retry as the handle section above.
open_settings_toolbar
scroll_until_text "Italic" || fail "row-drag" "Italic row not reachable"
row_dragged=0
for attempt in 1 2 3; do
    p1=$(label_pos Italic)
    read -r ix iy <<< "$(onscreen_text_center Italic)"
    [ -n "$iy" ] || { scroll_until_text "Italic" || fail "row-drag" "Italic row lost"; continue; }
    adb_e shell input motionevent DOWN "$ix" "$iy"
    sleep 0.9   # long-press window
    # 400px: each swap crossing consumes half a row and the swap's own
    # full-row compensation cancels most of the remaining travel, so 160px
    # only ever yields ONE swap; 400px reliably yields three.
    for dy in $(seq 20 20 400); do
        adb_e shell input motionevent MOVE "$ix" $((iy - dy))
        sleep 0.05
    done
    adb_e shell input motionevent UP "$ix" $((iy - 400))
    sleep 1.5
    p2=-1
    for _ in 1 2 3 4 5 6; do
        p2=$(label_pos Italic)
        [ "$p2" -ge 0 ] && break
        adb_e shell input swipe 540 $(( $(screen_h) - 400 )) 540 600 300
        sleep 1
    done
    echo "e2e: Italic row $p1 -> $p2 after row long-press drag (attempt $attempt)"
    [ "$p2" -ge 0 ] && [ "$p2" -le $((p1 - 2)) ] && { row_dragged=1; break; }
    scroll_until_text "Italic" || fail "row-drag" "Italic row lost"
done
[ "$row_dragged" = 1 ] || fail "row-drag" "Italic did not move up 2+ rows (row long-press)"
e2e_screenshot 03b-after-row-drag

# --- Row-drag persisted and applies to the editor bar.
open_editor_and_bar "$E2E_OUT/bar-rowdrag.txt"
python3 - "$E2E_OUT/bar-rowdrag.txt" <<'PY' || { echo "e2e: bar order wrong after row drag" >&2; exit 1; }
import sys
order = open(sys.argv[1]).read().splitlines()
assert len(order) == 23, f"bar shows {len(order)} buttons, not 23"
# The row drag moved Italic up 2+ slots: past Outdent (its pre-drag slot
# sat directly below Indent).
assert order.index("Italic") < order.index("Outdent"), "Italic not above Outdent after row drag"
PY
echo "e2e: reorder (row long-press drag) applied to the editor bar"

# --- Hide Quote: switch off → gone from the bar; on → back in its slot.
open_settings_toolbar
scroll_until_text "Show Quote switch" || fail "quote-switch" "Quote switch not reachable"
toggle_switch_and_verify "Show Quote switch" false || fail "quote-hide" "Quote switch did not turn off"
e2e_screenshot 04-quote-hidden
open_editor_and_bar "$E2E_OUT/bar-quote-hidden.txt"
grep -qx "Quote" "$E2E_OUT/bar-quote-hidden.txt" && fail "quote-hide" "Quote still on the bar"
grep -qx "Start new line" "$E2E_OUT/bar-quote-hidden.txt" || fail "quote-hide" "Start new line missing from bar"
echo "e2e: hidden Quote gone from the bar"

open_settings_toolbar
scroll_until_text "Show Quote switch" || fail "quote-show" "Quote switch not reachable"
toggle_switch_and_verify "Show Quote switch" true || fail "quote-show" "Quote switch did not turn back on"
open_editor_and_bar "$E2E_OUT/bar-quote-shown.txt"
grep -qx "Quote" "$E2E_OUT/bar-quote-shown.txt" || fail "quote-show" "Quote not back on the bar"
python3 - "$E2E_OUT/bar-quote-shown.txt" <<'PY' || { echo "e2e: Quote not back at its slot" >&2; exit 1; }
import sys
order = open(sys.argv[1]).read().splitlines()
assert order.index("Quote") == len(order) - 1, "Quote not at the end (its default slot)"
PY
echo "e2e: Quote returned to its position"

# --- Whole-bar switch: off → no bar at all; on → bar back.
open_settings_toolbar
toggle_switch_and_verify "Show toolbar switch" false || fail "bar-off" "Show toolbar switch did not turn off"
e2e_screenshot 05-bar-switch-off
open_editor_and_bar "$E2E_OUT/bar-hidden-all.txt"
if grep -qE "Undo|Redo|Bold|Quote" "$E2E_OUT/bar-hidden-all.txt"; then
    fail "bar-off" "toolbar still rendered while switched off"
fi
echo "e2e: whole toolbar hidden"

open_settings_toolbar
toggle_switch_and_verify "Show toolbar switch" true || fail "bar-on" "Show toolbar switch did not turn back on"

# --- Factory reset: order, visibility, and bar switch all to shipped defaults.
scroll_until_text "Reset toolbar to defaults" || fail "reset-row-2" "reset row missing"
e2e_tap_text "Reset toolbar to defaults"
e2e_wait_text "Reset toolbar to defaults?" 10 || fail "reset-dialog" "confirmation dialog did not open"
e2e_screenshot 06-reset-confirm
# While the dialog is up the dump holds ONLY the dialog window, so the
# plain "Reset" confirm button is unambiguous (the row text is invisible).
e2e_tap_text "Reset"
settle
# Every switch on, order back to default: Bold before Italic again. The list
# is still parked at the bottom (reset row), so scroll Bold back into view —
# both compared rows must be in the same dump.
scroll_until_text "Drag to reorder Bold" || fail "reset-order" "Bold row not reachable after reset"
pos_before "Bold" "Italic" || fail "reset-order" "Bold/Italic not back in default order"
scroll_until_text "Show Quote switch" || fail "reset-quote" "Quote switch not reachable"
state=$(e2e_node_attr "Show Quote switch" checked)
[ "$state" = "true" ] || fail "reset-quote" "Quote switch not back on"
e2e_screenshot 07-after-reset
open_editor_and_bar "$E2E_OUT/bar-reset.txt"
python3 - "$E2E_OUT/bar-reset.txt" <<'PY' || { echo "e2e: bar not back to shipped defaults" >&2; exit 1; }
import sys
default = ["Undo","Redo","Insert headline","Unordered list","Ordered list","Outdent","Indent",
    "Bold","Italic","Underline","Strikethrough","Code","Link","Insert hyperlink","Attach image","Insert date",
    "Special Key","Check list","Duplicate lines","Delete lines","Insert snippet","Start new line","Quote"]
order = open(sys.argv[1]).read().splitlines()
assert order == default, f"bar order is {order}"
PY
echo "e2e: factory reset restored the shipped bar"

sleep 1
if adb_e logcat -d 2>/dev/null | grep -q "FATAL EXCEPTION"; then
    adb_e logcat -d | grep -A 30 "FATAL EXCEPTION" | head -60 >&2
    fail "logcat" "FATAL EXCEPTION in logcat"
fi

echo "e2e: toolbar-settings PASSED"
