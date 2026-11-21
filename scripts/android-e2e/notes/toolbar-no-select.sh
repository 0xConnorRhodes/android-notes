#!/usr/bin/env bash
# notes toolbar-no-select — line-marker buttons must NOT leave the line
# selected (2026-12 fix). Check list / Unordered list / Ordered list used to
# select the whole line they just marked, so the next typed character
# REPLACED the line. Each leg: known text on a line, tap the button, then
# TYPE a character and assert the original text is still there with the
# character inserted at the cursor and the marker applied/toggled. Insert
# headline has no selection side effect; its leg guards that. Run on both
# fold postures (screenshots + status-bar contrast check on the fold AVD).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
NOTE=zztoolnoselect
fail() { # NAME — record evidence and die
    e2e_dump > "$E2E_OUT/fail-$1.xml" 2>/dev/null || true
    e2e_screenshot "fail-$1" >/dev/null 2>&1 || true
    echo "e2e: FAIL at $1: $2" >&2
    exit 1
}

# ---------------------------------------------------------------- fold posture
posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
# Postures come from the REAL hinge state (adb emu fold/unfold). NEVER wm size
# overrides here: with an override active, uiautomator dumps report logical
# coords while input injection uses the physical panel — taps land ~2x off.
set_posture() { # fold|unfold — no-op on a flat AVD; retries the flip
    local want="$1" cur target attempt waited
    [ -n "$(posture)" ] || return 0
    target=0; [ "$want" = unfold ] && target=2
    for attempt in 1 2 3 4 5; do
        cur="$(posture)"
        if [ "$cur" != "$target" ]; then
            if [ "$want" = fold ]; then adb_e emu fold >/dev/null 2>&1; else adb_e emu unfold >/dev/null 2>&1; fi
        fi
        waited=0
        while [ "$(posture)" != "$target" ] && [ "$waited" -lt 30 ]; do sleep 1; waited=$((waited+1)); done
        [ "$(posture)" = "$target" ] && { sleep 3; return 0; }
        sleep 3   # posture flips can silently fail on a busy AVD — retry
    done
    echo "e2e: posture never became $want" >&2
    return 1
}
capture() { # NAME — screencap the display the app is on (fold-safe)
    local idx=0 ids id
    if [ -n "$(posture)" ] && [ "$(posture)" = "0" ]; then idx=1; fi
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | grep -oE '[0-9]{10,}')
    id=$(printf '%s\n' "$ids" | sed -n "$((idx + 1))p")
    [ -z "$id" ] && id=$(printf '%s\n' "$ids" | head -1)
    adb_e shell screencap -d "$id" -p /data/local/tmp/e2e_ns.png >/dev/null 2>&1 || \
        adb_e shell screencap -p /data/local/tmp/e2e_ns.png >/dev/null
    adb_e pull /data/local/tmp/e2e_ns.png "$E2E_OUT/$1.png" >/dev/null 2>&1 || true
}

# ---------------------------------------------------------------- editor buffer
buf() { # editor buffer text (the longest text node, XML-unescaped)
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
buf_has() { local i b; for i in $(seq 1 15); do b=$(buf) || return 1; if printf '%s' "$b" | grep -qF -- "$1"; then return 0; fi; sleep 2.5; done; echo "e2e: buffer missing: $1" >&2; return 1; }
buf_lacks() { local i b; for i in $(seq 1 12); do b=$(buf) || return 1; if printf '%s' "$b" | grep -qF -- "$1"; then sleep 3; else return 0; fi; done; echo "e2e: buffer should NOT contain: $1" >&2; return 1; }
buf_matches() { local i b; for i in $(seq 1 12); do b=$(buf) || return 1; if printf '%s' "$b" | grep -qE -- "$1"; then return 0; fi; sleep 3; done; echo "e2e: buffer does not match: $1" >&2; return 1; }
# This AVD's input pipeline can DOUBLE-dispatch one tap (verified: one Check
# list tap landed [ ] and [X] before the first poll). Tap BUTTON until the
# buffer matches PATTERN and STAYS matching — a doubled tap toggles right
# back and the loop retaps, a missed tap is retapped, so every leg asserts
# the state it was designed for. The marker cycles are length-neutral around
# the caret, so the extra cycles never move the typing position.
tap_until() { # GREP_PATTERN BUTTON
    local i b
    for i in $(seq 1 5); do
        b=$(buf) || return 1
        if printf '%s' "$b" | grep -qE -- "$1"; then
            sleep 2   # let a straggling second dispatch land
            b=$(buf) || return 1
            printf '%s' "$b" | grep -qE -- "$1" && return 0
        fi
        bar_tap "$2"
    done
    echo "e2e: tap_until never stabilized: $1" >&2
    return 1
}
tap_until_absent() { # GREP_PATTERN BUTTON — tap until PATTERN is gone and stays gone
    local i b
    for i in $(seq 1 5); do
        b=$(buf) || return 1
        if ! printf '%s' "$b" | grep -qE -- "$1"; then
            sleep 2   # let a straggling second dispatch land
            b=$(buf) || return 1
            printf '%s' "$b" | grep -qE -- "$1" || return 0
        fi
        bar_tap "$2"
    done
    echo "e2e: tap_until_absent never stabilized: $1" >&2
    return 1
}
settle() { sleep 0.7; }
tap_text() { # TEXT — tap_text with retries (a busy host's dumps fail transiently)
    local i
    for i in $(seq 1 8); do
        if e2e_tap_text "$1" 2>/dev/null; then settle; return 0; fi
        sleep 1.5
    done
    fail "tap-$1" "not found after 8 tries"
}
# The display the notes task renders on. On the FOLD AVD folded, that is the
# cover display — NOT display 0, which is where plain `input tap` injects.
notes_display() {
    adb_e shell dumpsys activity activities 2>/dev/null | tr -d '\r' \
        | python3 -c '
import re, sys
txt = sys.stdin.read()
for block in txt.split("Task{"):
    if "com.connor.notes" in block:
        m = re.search(r"displayId=(\d+)", block)
        if m:
            print(m.group(1))
            break
'
}
INP_D="0"
disk_has() { local i; for i in $(seq 1 60); do adb_e shell "run-as $PKG cat files/notes/${NOTE}.org 2>/dev/null" | grep -qF -- "$1" && return 0; sleep 1; done; echo "e2e: disk missing: $1" >&2; return 1; }
disk_lacks() { local i; for i in $(seq 1 60); do adb_e shell "run-as $PKG cat files/notes/${NOTE}.org 2>/dev/null" | grep -qF -- "$1" || return 0; sleep 1; done; echo "e2e: disk should not have: $1" >&2; return 1; }

# ---------------------------------------------------------------- caret / keys
screen_w() { adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | head -1 | cut -d x -f1; }
field_bounds() { # the editor BasicTextField (biggest editable text node)
    e2e_dump | python3 -c '
import re, sys
xml = sys.stdin.read()
best = None; bestlen = 0
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    if "text=\"\"" in tag or "class=\"android.widget.EditText\"" not in tag:
        continue
    m = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not m: continue
    t = re.search(r" text=\"([^\"]*)\"", tag)
    l = len(t.group(1)) if t else 0
    if l >= bestlen:
        bestlen = l; best = m.groups()
if best:
    print(" ".join(best))
'
}
focus_end() { # focus the field and put the caret at the doc end
    local b i
    for i in $(seq 1 8); do
        b=$(field_bounds)
        [ -n "$b" ] && break
        sleep 1.5   # transient dump failures / window transitions
    done
    [ -z "$b" ] && fail "focus" "editor field not found (8 retries)"
    read -r x1 y1 x2 y2 <<< "$b"
    adb_e shell input -d "$INP_D" tap $(((x1 + x2) / 2)) $((y2 - 40))
    sleep 0.4
    adb_e shell input -d "$INP_D" keyevent 123 # MOVE_END → end of last line = doc end
    sleep 0.3
    # NOT a `[ -z ] &&` tail: when notes_display already returned a display,
    # the guard short-circuits and the function returns 1 — the bare caller
    # dies under lib.sh's set -e (see the &&-tail learning). `|| true` keeps
    # an adb hiccup in the substitution from being fatal too.
    INP_D=$(notes_display) || true
    INP_D=${INP_D:-0}
}
newline() { adb_e shell input -d "$INP_D" keyevent 66; sleep 0.25; }
type_text() { adb_e shell input -d "$INP_D" text "$1"; sleep 0.35; }
home_key() { adb_e shell input -d "$INP_D" keyevent 122; sleep 0.2; }   # MOVE_HOME (line start)
dpad_right() { for _ in $(seq 1 "${1:-1}"); do adb_e shell input -d "$INP_D" keyevent 22; sleep 0.15; done; }

# ---------------------------------------------------------------- toolbar
# A mis-aimed tap can leave a toolbar dialog open; while it is up the dump
# holds ONLY the dialog window (zero toolbar nodes), so bar_locate would
# spin forever. Dismiss known toolbar dialogs (BACK dismisses them).
dismiss_toolbar_dialog() {
    adb_e shell uiautomator dump /data/local/tmp/ns.xml >/dev/null 2>&1
    if adb_e shell cat /data/local/tmp/ns.xml 2>/dev/null | grep -qE "text=\"(Special key|Check list|Insert snippet|Go to line|Select lines|New snippet|Edit snippet)\""; then
        echo "e2e: dialog detected — dismissing (BACK)" >&2
        adb_e shell input -d "$INP_D" keyevent 4
        sleep 1
        return 0
    fi
    return 1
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
        dismiss_toolbar_dialog && continue
        # Sweep back toward the START first, then walk forward.
        if [ "$i" -le 5 ]; then swipe_bar_right; else swipe_bar_left; fi
    done
    e2e_dump > "$E2E_OUT/unreachable-$desc.xml" 2>/dev/null || true
    capture "unreachable-$desc" 2>/dev/null || true
    echo "e2e: toolbar button not reachable: $desc" >&2
    return 1
}
field_visible() {
    adb_e shell uiautomator dump /data/local/tmp/ns.xml >/dev/null 2>&1
    adb_e shell cat /data/local/tmp/ns.xml 2>/dev/null | grep -q "android.widget.EditText"
}
reopen_editor() { # after a stray system back: re-enter from the document view
    echo "e2e: editor closed — re-opening" >&2
    local c; c=$(onscreen_desc_center 'Edit')
    [ -z "$c" ] && return 1
    read -r x y <<< "$c"
    adb_e shell input -d "$INP_D" tap "$x" "$y"
    sleep 2.5
}
bar_tap() { # DESC — scroll the bar until DESC is fully on-screen, tap it
    local c
    if ! c=$(bar_locate "$1"); then
        # A stray system BACK can close the editor mid-pass; re-open and
        # retry once before giving up.
        field_visible || reopen_editor
        field_visible || return 1
        c=$(bar_locate "$1") || { fail "tap-$1" "button not reachable after reopen"; }
    fi
    read -r x y <<< "$c"
    # The bar still has scroll momentum after bar_locate's swipes: a press
    # fired now lands on a NEIGHBOR button. Let it die, then re-verify the
    # coordinates immediately before the press.
    sleep 0.7
    c=$(onscreen_desc_center "$1")
    if [ -n "$c" ]; then read -r x y <<< "$c"; fi
    adb_e shell input -d "$INP_D" tap "$x" "$y"
    # A dump-free window: the tap only dispatches when this emulator's
    # starved UI thread gets a break from a11y tree fetches.
    sleep 3
}
onscreen_desc_center() { # DESC → "x y" for a fully-visible content-desc node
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
    adb_e shell input -d "$INP_D" swipe $((W - 350)) "$y" 150 "$y" 500
    sleep 0.7
}
swipe_bar_right() { # reveal the bar's left side
    local W y
    W=$(screen_w); y=$(bar_y)
    [ -z "$y" ] && { sleep 1; return 1; }
    adb_e shell input -d "$INP_D" swipe 150 "$y" $((W - 350)) "$y" 500
    sleep 0.7
}
bar_y() { # vertical center of any visible toolbar button (desc-keyed)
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

# ---------------------------------------------------------------- setup
e2e_disable_app_sync "$PKG"
adb_e logcat -c 2>/dev/null || true
sleep 30   # cold-boot warmup: swiftshader's first minutes dispatch input pathologically late

seed_note() {
    local tmp b64
    tmp=$(mktemp)
    # Wipe scratch notes from earlier scenarios/runs BEFORE seeding, so the
    # home list's exact-match row tap can only hit this note.
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'cd files/notes && rm -f zz*.org'" 2>/dev/null || true
    printf '* Toolbar no-select test\n' > "$tmp"
    b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
    # A busy host can fail the first adb calls right after boot — retry.
    local rc=1 i
    for i in 1 2 3 4 5; do
        if adb_e shell "run-as $PKG mkdir -p files/notes" \
           && adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NOTE}.org'"; then
            rc=0
            break
        fi
        sleep 3
    done
    [ "$rc" = 0 ] || { echo "e2e: seed_note failed" >&2; return 1; }
}
open_editor() {
    # Open the seeded note through the search overlay (the path every notes
    # scenario uses). The `sleep 2` after typing matters: `input text`
    # delivers per-char events slowly, and taps fired before all events land
    # race the navigation.
    adb_e shell am force-stop "$PKG" 2>/dev/null || true
    e2e_launch "$PKG"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    e2e_wait_text "New note" 60
    tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 0.5
    adb_e shell input -d "$INP_D" text "$NOTE"
    sleep 2
    e2e_wait_text "$NOTE" 15
    tap_text "$NOTE"
    e2e_wait_text "Toolbar no-select test" 20
    sleep 1
    tap_text "Edit"
    e2e_wait_text "Insert headline" 20   # toolbar present
    focus_end
}

# ---------------------------------------------------------------- the pass
# Every leg starts: focus_end (doc end) + TWO Enters. ONE Enter after a
# checkbox/bullet line triggers list continuation — the new line is BORN as
# "- [ ] " and the leg's tap_until matches instantly without the button ever
# firing (verified via a transform() logcat trace: zero transforms during the
# CK2 leg). The second Enter hits the blank continuation bullet and exits the
# list (marker dropped, caret on a clean empty line) — the documented
# "two Enters unwind". After a plain line the second Enter just adds another
# blank line. Either way the leg's tag lands on a PLAIN line.
newline2() { newline; newline; }
button_pass() { # LABEL — the four line-marker buttons + Quote (caret guard)
    local L="$1"

    # Check list, home caret: plain line → checkbox, then type — the typed
    # character must INSERT at the caret, never replace the line.
    focus_end; newline2; type_text "CK1"; sleep 2; home_key
    tap_until "- \\[ \\] CK1" "Check list"
    disk_has "- [ ] CK1" || fail "check-add-disk-$L" "marker not on disk"
    type_text "Q"
    buf_has "- [ ] QCK1" || fail "check-type-$L" "typed Q did not insert at caret (line replaced or caret lost?)"
    buf_lacks "- [ ] CK1" # Q landed between the marker and the text — the pre-type variant must be gone

    # Check list, MID-LINE caret: proves exact caret-position preservation.
    focus_end; newline2; type_text "CK2"; sleep 2; home_key; dpad_right 2
    tap_until "- \\[ \\] CK2" "Check list"
    type_text "Q"
    # Caret was between K and 2; the 6-char head shifts it along: CKQ2.
    buf_has "- [ ] CKQ2" || fail "check-mid-type-$L" "mid-line caret not preserved"

    # Check list toggle [ ]→[X]: length-neutral, caret must not move.
    tap_until "- \\[[Xx]\\] CKQ2" "Check list"
    type_text "R"
    buf_has "- [X] CKQR2" || fail "check-x-type-$L" "checked-cycle moved the caret"

    # Unordered list, home caret: bullet on, type, bullet off, type again.
    focus_end; newline2; type_text "UL1"; sleep 2; home_key
    tap_until "- UL1" "Unordered list"
    type_text "Q"
    buf_has "- QUL1" || fail "ul-type-$L" "typed Q did not insert at caret"
    home_key
    tap_until_absent "- QUL1" "Unordered list"
    buf_has "QUL1" || fail "ul-off-$L" "bullet toggle-off lost the text"
    type_text "Z"
    buf_has "ZQUL1" || fail "ul-off-type-$L" "toggle-off left a selection (Z replaced the line)"

    # Ordered list, home caret: marker on, type, marker off, type again.
    focus_end; newline2; type_text "OL1"; sleep 2; home_key
    tap_until "1\\. OL1" "Ordered list"
    type_text "Q"
    buf_has "1. QOL1" || fail "ol-type-$L" "typed Q did not insert at caret"
    home_key
    tap_until_absent "1\\. QOL1" "Ordered list"
    buf_has "QOL1" || fail "ol-off-$L" "marker toggle-off lost the text"
    type_text "W"
    buf_has "WQOL1" || fail "ol-off-type-$L" "toggle-off left a selection (W replaced the line)"

    # Insert headline (guard: it already collapsed the caret; since v93 it
    # maps the caret to the same content offset, so a home caret lands right
    # after the new stars) — marker applies and typing inserts, not replaces.
    focus_end; newline2; type_text "HL1"; sleep 2; home_key
    tap_until "^\\* HL1" "Insert headline"
    type_text "Q"
    buf_has "* QHL1" || fail "headline-type-$L" "typed Q did not insert at caret"

    # Quote (audit guard: wrap keeps the collapsed caret, never selects).
    focus_end; newline2; type_text "QU1"; sleep 2
    tap_until "#\\+begin_quote" "Quote"
    sleep 8   # dump-free window: let the starved UI thread dispatch the tap
    disk_has "#+begin_quote" || fail "quote-wrap-$L" "expected quote block"
    type_text "Q"
    buf_has "QU1Q" || fail "quote-type-$L" "typed Q did not insert at caret"

    # Persistence: everything the pass typed survives autosave (single-line
    # patterns — grep splits multi-line -F patterns into alternatives).
    disk_has "- [X] CKQR2" || fail "disk-$L" "CK2 line not on disk"
    disk_has "ZQUL1" || fail "disk-$L" "UL1 line not on disk"
    disk_has "WQOL1" || fail "disk-$L" "OL1 line not on disk"
    disk_has "* QHL1" || fail "disk-$L" "HL1 line not on disk"

    capture "final-$L"
    echo "e2e: no-select pass $L complete"
}

# ---------------------------------------------------------------- run
echo "e2e: seeding + folding"
seed_note || fail "seed" "seed_note failed"
set_posture fold || exit 1
echo "e2e: opening editor (fold)"
open_editor
button_pass "fold"
capture "editor-fold"

set_posture unfold || exit 1
seed_note
open_editor
button_pass "unfold"
capture "editor-unfold"

# ---------------------------------------------------------------- logcat
sleep 1
if adb_e logcat -d 2>/dev/null | grep -q "FATAL EXCEPTION"; then
    adb_e logcat -d | grep -A 30 "FATAL EXCEPTION" | head -60 >&2
    fail "logcat" "FATAL EXCEPTION in logcat"
fi

echo "e2e: toolbar-no-select PASSED (both postures)"
