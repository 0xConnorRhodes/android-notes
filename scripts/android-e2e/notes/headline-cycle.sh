#!/usr/bin/env bash
# notes headline-cycle — the Insert headline button's 2026-11-21 rework.
#
# The button must cycle the CARET LINE's heading level in place — never
# insert a line. Against seeded scratch notes, it presses the button on a
# plain line under an H2 (expected H2,H3,H1,H2,H3), under an H4
# (H4,H5,H1,H2), at the top of a file with no heading above (H1,H2,H1), and
# on an out-of-cycle H6 under an H2 (folds to H1, then steps back into the
# cycle). Every press asserts the WHOLE editor buffer exactly: the level,
# the line's text surviving verbatim, and the document's line count
# unchanged. Runs the whole pass in BOTH fold postures (real hinge state),
# screenshots each phase, checks logcat for FATAL EXCEPTION at the end.
#
#   scripts/bin/android-e2e notes headline-cycle --device-class fold
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
NOTE=zzheadlinecycle
fail() {
    e2e_dump > "$E2E_OUT/fail-$1.xml" 2>/dev/null || true
    e2e_screenshot "fail-$1" >/dev/null 2>&1 || true
    echo "e2e: FAIL at $1: $2" >&2
    exit 1
}
settle() { sleep 0.7; }
screen_w() { adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | head -1 | cut -d x -f1; }

# ---------------------------------------------------------------- fold posture
posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
# Real hinge state (adb emu fold/unfold) — NEVER wm size overrides on the
# fold AVD: with an override active, dump coords and input injection use
# different frames and every tap silently misses (see
# $home_repo/apps/android/learnings/fold-avd-e2e-input-desync.md).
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
    adb_e shell screencap -d "$id" -p /data/local/tmp/e2e_hc.png >/dev/null 2>&1 || \
        adb_e shell screencap -p /data/local/tmp/e2e_hc.png >/dev/null
    adb_e pull /data/local/tmp/e2e_hc.png "$E2E_OUT/$1.png" >/dev/null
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
buf_equals() { # "$1" = expected buffer (multi-line) — exact match, trailing
               # newlines normalized (uiautomator may trim them)
    local i b
    for i in $(seq 1 12); do
        b=$(buf) || { sleep 2.5; continue; }
        EXPECTED="$1" ACTUAL="$b" python3 -c '
import os, sys
sys.exit(0 if os.environ["ACTUAL"].rstrip("\n") == os.environ["EXPECTED"].rstrip("\n") else 1)
' && return 0
        sleep 2.5
    done
    echo "e2e: buffer mismatch" >&2
    echo "e2e: expected >>>" >&2; printf '%s\n' "$1" >&2
    echo "e2e: actual   >>>" >&2; printf '%s\n' "$(buf)" >&2
    return 1
}
disk_has() { local i; for i in $(seq 1 60); do adb_e shell "run-as $PKG cat files/notes/${NOTE}.org 2>/dev/null" | grep -qF -- "$1" && return 0; sleep 1; done; echo "e2e: disk missing: $1" >&2; return 1; }

# The display the notes task renders on. On the FOLD AVD folded, that is the
# cover display — NOT display 0, which is where plain `input` injects.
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

# ---------------------------------------------------------------- caret / keys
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
        sleep 1.5
    done
    [ -z "$b" ] && fail "focus" "editor field not found (8 retries)"
    read -r x1 y1 x2 y2 <<< "$b"
    adb_e shell input -d "$INP_D" tap $(((x1 + x2) / 2)) $((y2 - 40))
    sleep 0.4
    adb_e shell input -d "$INP_D" keyevent 123 # MOVE_END → end of last line
    sleep 0.3
    # No `[ -z "$INP_D" ] && INP_D=0` here: as a function's last line that
    # && guard returns 1 when INP_D is already set, and the caller's bare
    # call dies silently under lib.sh's set -euo pipefail.
    INP_D=$(notes_display)
    INP_D=${INP_D:-0}
}
newline() { adb_e shell input -d "$INP_D" keyevent 66; sleep 0.25; }
type_text() { adb_e shell input -d "$INP_D" text "$1"; sleep 0.35; }
home_key() { adb_e shell input -d "$INP_D" keyevent 122; sleep 0.2; }  # MOVE_HOME
dpad_right() { for _ in $(seq 1 "${1:-1}"); do adb_e shell input -d "$INP_D" keyevent 22; sleep 0.15; done; }

# ---------------------------------------------------------------- toolbar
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
    local W y
    W=$(screen_w); y=$(bar_y)
    [ -z "$y" ] && { sleep 1; return 1; }
    adb_e shell input -d "$INP_D" swipe $((W - 350)) "$y" 150 "$y" 500
    sleep 0.7
}
swipe_bar_right() {
    local W y
    W=$(screen_w); y=$(bar_y)
    [ -z "$y" ] && { sleep 1; return 1; }
    adb_e shell input -d "$INP_D" swipe 150 "$y" $((W - 350)) "$y" 500
    sleep 0.7
}
bar_tap() { # DESC — wait until the button is visible AND stationary, tap it
    local c p="" i
    for i in $(seq 1 30); do
        c=$(onscreen_desc_center "$1")
        if [ -n "$c" ]; then
            if [ "$c" = "$p" ]; then break; fi
            p="$c"; sleep 0.4; continue
        fi
        if [ $((i % 2)) = 0 ]; then swipe_bar_right; else swipe_bar_left; fi
        sleep 0.5
    done
    [ -n "$c" ] || fail "tap-$1" "button not reachable"
    read -r x y <<< "$c"
    sleep 0.7   # let any scroll momentum die before the press
    c=$(onscreen_desc_center "$1")
    [ -n "$c" ] && read -r x y <<< "$c"
    adb_e shell input -d "$INP_D" tap "$x" "$y"
    sleep 3   # dump-free window: let the tap dispatch
}

# ---------------------------------------------------------------- phases
seed_note() { # CONTENT-FILE — rewrite the scratch note (app stopped first)
    local b64
    adb_e shell am force-stop "$PKG" 2>/dev/null || true
    sleep 1
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'cd files/notes && rm -f zz*.org'" 2>/dev/null || true
    b64=$(base64 -w0 "$1"); rm -f "$1"
    local rc=1 i
    for i in 1 2 3 4 5; do
        if adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NOTE}.org'"; then rc=0; break; fi
        sleep 3
    done
    [ "$rc" = 0 ] || fail "seed" "seed_note failed"
}
open_editor() {
    e2e_launch "$PKG" || fail "launch" "am start / monkey failed"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    e2e_wait_text "New note" 60 || fail "home" "notes home list did not appear"
    e2e_dismiss_cling
    tap_text "Search"
    e2e_wait_text "Search notes" 15 || fail "search-open" "search overlay did not open"
    sleep 0.5
    adb_e shell input -d "$INP_D" text "$NOTE"
    sleep 2
    e2e_wait_text "$NOTE" 15 || fail "search-hit" "note row did not appear in search"
    tap_text "$NOTE"
    e2e_wait_text "target" 20 || fail "doc-open" "document view did not open"
    sleep 1
    tap_text "Edit"
    e2e_wait_text "Insert headline" 20 || fail "edit" "editor toolbar did not appear"
    focus_end
}
tap_text() { # TEXT — tap_text with retries
    local i
    for i in $(seq 1 8); do
        if e2e_tap_text "$1" 2>/dev/null; then settle; return 0; fi
        sleep 1.5
    done
    fail "tap-$1" "not found after 8 tries"
}

press() { # EXPECTED-BUFFER — press Insert headline once, assert the whole
          # buffer matches EXACTLY (level + text + line count in one check;
          # the caret must still be on the last line for the next press)
    bar_tap "Insert headline"
    buf_equals "$1" || fail "press" "buffer after press:
$1"
}

caret_pass() { # LABEL — the 2026-11-20 caret-preservation fix: press the
               # button, then TYPE a tag and assert exactly where it landed
               # in the buffer. Typing proves the caret position.
    local L="$1"

    echo "e2e: [$L] caret case 1 — empty plain line: caret after the new stars"
    # Trailing newline ON PURPOSE: MOVE_END then parks the caret on the
    # empty last line, which is the case from the bug report. The buffer
    # assert happens AFTER typing: the typed name proves the caret sat
    # right after the new stars (and a dump would risk trimming the
    # trailing space on `** `).
    printf '* Top\n** Sec\nnamed target line\n' > /tmp/hc-seed.txt
    seed_note /tmp/hc-seed.txt
    open_editor
    bar_tap "Insert headline"
    type_text "NAME1"
    buf_equals '* Top\n** Sec\nnamed target line\n** NAME1' || fail "caret-empty-$L" "typed name did not land after the new stars (caret not preserved)"
    capture "caret1-empty-$L"

    echo "e2e: [$L] caret case 2 — plain line with text: caret keeps its spot"
    printf '* Top\n** Sec\nplain target line' > /tmp/hc-seed.txt
    seed_note /tmp/hc-seed.txt
    open_editor
    # Caret at END of the line's text; the press must keep it there.
    press '* Top\n** Sec\n** plain target line'
    type_text "Z2"
    buf_equals '* Top\n** Sec\n** plain target lineZ2' || fail "caret-end-$L" "typed tag did not land at the old caret spot"
    # Now caret at line START (inside the would-be prefix): the press must
    # move it to the new content start, not leave it before the stars.
    home_key
    press '* Top\n** Sec\n*** plain target lineZ2'
    type_text "Z4"
    buf_equals '* Top\n** Sec\n*** Z4plain target lineZ2' || fail "caret-start-$L" "caret inside the stars did not clamp to the new content start"
    capture "caret2-plain-$L"

    echo "e2e: [$L] caret case 3 — heading with a name: cycle keeps the caret on the name"
    printf '* Top\n** Sec\n*** named target' > /tmp/hc-seed.txt
    seed_note /tmp/hc-seed.txt
    open_editor
    # Wrap press first (H3 under an H2 folds to H1 — the prefix SHRINKS):
    # the caret at the content end must survive it.
    press '* Top\n** Sec\n* named target'
    type_text "Z5"
    buf_equals '* Top\n** Sec\n* named targetZ5' || fail "caret-wrap-$L" "the wrap press (prefix shrink) did not preserve the caret"
    # Caret mid-name (9 DPAD-RIGHTs from content start = after "named t"),
    # then a normal cycle press (H1 below the H2 steps up to H2): the tag
    # must land at the same character of the name.
    home_key
    dpad_right 9
    press '* Top\n** Sec\n** named target'
    type_text "Z6"
    buf_equals '* Top\n** Sec\n** named tZ6argetZ5' || fail "caret-midname-$L" "cycling with the caret mid-name moved it"
    capture "caret3-heading-$L"
    echo "e2e: caret pass $L complete"
}

headline_pass() { # LABEL — all four phases in the current posture
    local L="$1"

    echo "e2e: [$L] phase 1 — plain line under an H2 (H2,H3,H1,H2,H3)"
    printf '* Top level\n** Second\ntarget line under h2' > /tmp/hc-seed.txt
    seed_note /tmp/hc-seed.txt
    open_editor
    capture "p1-underh2-editor-$L"
    press '* Top level
** Second
** target line under h2'
    press '* Top level
** Second
*** target line under h2'
    press '* Top level
** Second
* target line under h2'
    press '* Top level
** Second
** target line under h2'
    press '* Top level
** Second
*** target line under h2'
    capture "p1-underh2-final-$L"

    echo "e2e: [$L] phase 2 — plain line under an H4 (H4,H5,H1,H2)"
    printf '* Top level\n** Second\n*** Third\n**** Fourth\ntarget line under h4' > /tmp/hc-seed.txt
    seed_note /tmp/hc-seed.txt
    open_editor
    press '* Top level
** Second
*** Third
**** Fourth
**** target line under h4'
    press '* Top level
** Second
*** Third
**** Fourth
***** target line under h4'
    press '* Top level
** Second
*** Third
**** Fourth
* target line under h4'
    press '* Top level
** Second
*** Third
**** Fourth
** target line under h4'
    capture "p2-underh4-final-$L"

    echo "e2e: [$L] phase 3 — top of file, no heading above (H1,H2,H1)"
    printf 'target line at top' > /tmp/hc-seed.txt
    seed_note /tmp/hc-seed.txt
    open_editor
    press '* target line at top'
    press '** target line at top'
    press '* target line at top'
    capture "p3-top-final-$L"

    echo "e2e: [$L] phase 4 — out-of-cycle H6 under an H2 folds in"
    printf '* A\n** B\n****** deep target line' > /tmp/hc-seed.txt
    seed_note /tmp/hc-seed.txt
    open_editor
    press '* A
** B
* deep target line'
    press '* A
** B
** deep target line'
    capture "p4-foldin-final-$L"
    # The presses autosave; the persisted file must carry the final level.
    disk_has '** deep target line' || fail "autosave-$L" "final level not saved to disk"
    echo "e2e: headline pass $L complete"
    caret_pass "$L"
}

# ---------------------------------------------------------------- run
e2e_disable_app_sync "$PKG"
adb_e logcat -c 2>/dev/null || true
sleep 30   # cold-boot warmup: swiftshader's first minutes dispatch input pathologically late

echo "e2e: folding"
set_posture fold || exit 1
headline_pass "fold"

echo "e2e: unfolding"
set_posture unfold || exit 1
headline_pass "unfold"

# ---------------------------------------------------------------- logcat
sleep 1
if adb_e logcat -d 2>/dev/null | grep -q "FATAL EXCEPTION"; then
    adb_e logcat -d | grep -A 30 "FATAL EXCEPTION" | head -60 >&2
    fail "logcat" "FATAL EXCEPTION in logcat"
fi

echo "e2e: headline-cycle PASSED (both postures)"
