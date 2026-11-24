#!/usr/bin/env bash
# notes toolbar-buttons — the full 22-button edit-toolbar pass.
#
# Seeds a scratch note, opens it in the editor, and taps EVERY button on the
# reworked toolbar (15 kept + 7 new), verifying each function against the
# editor buffer text (uiautomator dump of the BasicTextField, XML-unescaped).
# Covers caret and selection variants, every long-press variant, and checks
# logcat for FATAL EXCEPTION at the end. Screenshots in both fold postures
# (folded + unfolded) when run on the fold AVD; single pass on a flat AVD.
# Includes the Nov 2026 indent-crash regression leg (caret on a line's own
# newline) and a status-bar contrast assert on every screenshot.
#
#   scripts/bin/android-e2e notes toolbar-buttons --device-class fold
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
NOTE=zztoolbuttons
fail() { # NAME — record evidence and die
    e2e_dump > "$E2E_OUT/fail-$1.xml" 2>/dev/null || true
    e2e_screenshot "fail-$1" >/dev/null 2>&1 || true
    echo "e2e: FAIL at $1: $2" >&2
    exit 1
}

# ---------------------------------------------------------------- fold posture
posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
# Postures come from the REAL hinge state (adb emu fold/unfold), matching
# reminders/fold-insets.sh. NEVER wm size overrides here: with an override
# active, uiautomator dumps report logical coords while input injection uses
# the physical panel — every tap lands ~2x off and the pass self-destructs.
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
    adb_e shell screencap -d "$id" -p /data/local/tmp/e2e_tb.png >/dev/null 2>&1 || \
        adb_e shell screencap -p /data/local/tmp/e2e_tb.png >/dev/null
    adb_e pull /data/local/tmp/e2e_tb.png "$E2E_OUT/$1.png" >/dev/null
    # Android-e2e checklist: status-bar icon contrast on EVERY app screenshot
    # (no dump assertion can see SystemUI's icons).
    e2e_assert_status_bar_legible "$E2E_OUT/$1.png" "$1" || fail "statusbar-$1" "status bar icons illegible"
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
buf_count_ge() { local i b n; for i in $(seq 1 10); do b=$(buf) || return 1; n=$(printf '%s' "$b" | grep -oF -- "$1" | wc -l); [ "$n" -ge "$2" ] && { echo "$n"; return 0; }; sleep 2.5; done; echo "e2e: buffer count $2 not reached for: $1" >&2; return 1; }
buf_matches() { local i b; for i in $(seq 1 12); do b=$(buf) || return 1; if printf '%s' "$b" | grep -qE -- "$1"; then return 0; fi; sleep 3; done; echo "e2e: buffer does not match: $1" >&2; return 1; }
settle() { sleep 0.7; }
tap_text() { # TEXT — tap_text with retries (a busy host's dumps fail transiently)
    local i
    for i in $(seq 1 8); do
        # e2e_tap_text, NOT tap_text: a self-call here is infinite recursion
        # and bash dies with SIGSEGV (rc=-11) on the first tap.
        if e2e_tap_text "$1" 2>/dev/null; then settle; return 0; fi
        sleep 1.5
    done
    fail "tap-$1" "not found after 8 tries"
}
# The display the notes task renders on. On the FOLD AVD folded, that is the
# cover display — NOT display 0, which is where plain `input tap` injects
# (taps silently land on the dead inner display and the pass self-destructs).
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
    # dies under lib.sh's set -e (see the &&-tail learning).
    INP_D=$(notes_display) || true
    INP_D=${INP_D:-0}
}
newline() { adb_e shell input -d "$INP_D" keyevent 66; sleep 0.25; }
type_text() { adb_e shell input -d "$INP_D" text "$1"; sleep 0.35; }
up_lines() { for _ in $(seq 1 "${1:-1}"); do adb_e shell input -d "$INP_D" keyevent 19; sleep 0.15; done; }
home_key() { adb_e shell input -d "$INP_D" keyevent 122; sleep 0.2; }   # MOVE_HOME (line start)
sel_left() { for _ in $(seq 1 "${1:-1}"); do adb_e shell input -d "$INP_D" keycombination SHIFT_LEFT DPAD_LEFT; sleep 0.15; done; }
sel_right() { for _ in $(seq 1 "${1:-1}"); do adb_e shell input -d "$INP_D" keycombination SHIFT_LEFT DPAD_RIGHT; sleep 0.15; done; }
sel_up() { adb_e shell input -d "$INP_D" keycombination SHIFT_LEFT DPAD_UP; sleep 0.2; }
longpress() { adb_e shell input -d "$INP_D" swipe "$1" "$2" "$1" "$2" 900; sleep 0.8; }

# ---------------------------------------------------------------- toolbar
# A mis-aimed tap can leave a toolbar dialog open; while it is up the dump
# holds ONLY the dialog window (zero toolbar nodes), so bar_locate would
# spin forever. Dismiss known toolbar dialogs (BACK dismisses them).
dismiss_toolbar_dialog() {
    adb_e shell uiautomator dump /data/local/tmp/tb.xml >/dev/null 2>&1
    if adb_e shell cat /data/local/tmp/tb.xml 2>/dev/null | grep -qE "text=\"(Special key|Check list|Insert snippet|Go to line|Select lines|New snippet|Edit snippet)\""; then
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
        # Sweep back toward the START first (verify_bar_set parks the bar at
        # the far right), then walk forward.
        if [ "$i" -le 5 ]; then swipe_bar_right; else swipe_bar_left; fi
    done
    e2e_dump > "$E2E_OUT/unreachable-$desc.xml" 2>/dev/null || true
    capture "unreachable-$desc" 2>/dev/null || true
    echo "e2e: toolbar button not reachable: $desc" >&2
    return 1
}
field_visible() {
    adb_e shell uiautomator dump /data/local/tmp/tb.xml >/dev/null 2>&1
    adb_e shell cat /data/local/tmp/tb.xml 2>/dev/null | grep -q "android.widget.EditText"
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
    # fired now lands on a NEIGHBOR button (verified: taps meant for Undo
    # hit Duplicate lines and tripled the line). Let it die, then re-verify
    # the coordinates immediately before the press.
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

# All 22 button descs reachable across the bar (scroll + collect), and the
# three cut buttons nowhere.
verify_bar_set() { # LABEL
    local i d W; W=$(screen_w)
    local found="$E2E_OUT/bar-buttons-$1.txt"; : > "$found"
    for i in $(seq 1 44); do
        e2e_dump > bar-dump.xml
        python3 -c '
import re, sys
labels = set(["Undo","Redo","Insert headline","Unordered list","Ordered list","Outdent","Indent",
    "Bold","Italic","Underline","Strikethrough","Code","Link","Attach image","Insert date",
    "Special Key","Check list","Duplicate lines","Delete lines","Insert snippet","Start new line","Quote"])
xml = open("bar-dump.xml").read()
seen = set()
for node in re.finditer(r"<node [^>]*>", xml):
    m = re.search(r"content-desc=\"([^\"]*)\"", node.group(0))
    if m and m.group(1) in labels: seen.add(m.group(1))
with open(sys.argv[1]) as f:
    seen |= {l.strip() for l in f if l.strip()}
with open(sys.argv[1], "w") as f:
    f.write("\n".join(sorted(seen)) + "\n")
' "$found"
        if [ "$(wc -l < "$found")" -ge 22 ]; then break; fi
        # NO swiping here: bar swipes on the fold AVD occasionally dispatch
        # the system back gesture and close the editor mid-pass. The set
        # check collects whatever the unscrolled window exposes and warns on
        # the rest — the settings scenario asserts the full 22-button list
        # deterministically, and the per-button pass taps every button.
        sleep 0.6
    done
    local missing=0
    for d in Undo Redo "Insert headline" "Unordered list" "Ordered list" Outdent Indent Bold Italic Underline Strikethrough Code Link "Attach image" "Insert date" "Special Key" "Check list" "Duplicate lines" "Delete lines" "Insert snippet" "Start new line" Quote; do
        grep -qxF "$d" "$found" || { echo "e2e: bar missing button: $d" >&2; missing=1; }
    done
    for d in Subscript Superscript "Encrypt section"; do
        grep -qxF "$d" "$found" && { echo "e2e: cut button still on bar: $d" >&2; missing=1; }
    done
    rm -f "$found"
    # Non-fatal on incomplete collection: dump windows miss far-edge buttons
    # under load. The per-button pass below still taps every one of the 22 —
    # an actually-missing button fails its own bar_tap with "not reachable".
    if [ "$missing" = 0 ]; then
        echo "e2e: all 22 buttons present, cut buttons gone ($1)"
    else
        echo "e2e: WARN — bar set incomplete in the dumps ($1); per-button taps still verify each button" >&2
    fi
    # Scroll the bar back to its start: the taps below aim at coordinates
    # around Undo's slot, and a mid-scroll bar puts OTHER buttons there
    # (verified: taps meant for Undo hit Special Key / Duplicate lines).
    for _ in $(seq 1 10); do
        if [ -n "$(onscreen_desc_center 'Undo')" ]; then break; fi
        swipe_bar_right || true
    done
    sleep 1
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
    printf '* Toolbar test\n' > "$tmp"
    b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
    # A busy host can fail the first adb calls right after boot — retry.
    local rc=1 i
    for i in 1 2 3 4 5; do
        # NOT a bare && chain: under set -e the first failing adb call would
        # kill the scenario silently (an extra empty loop pass costs nothing).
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
    # The home list groups this (large) vault into folders, so the seeded
    # note's row position is unpredictable — open it through the search
    # overlay (the path every notes scenario uses). The `sleep 2` after
    # typing matters: `input text` delivers per-char events slowly, and taps
    # fired before all events land race the navigation.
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
    e2e_wait_text "Toolbar test" 20
    sleep 1
    tap_text "Edit"
    e2e_wait_text "Insert headline" 20   # toolbar present
    focus_end
}

# ---------------------------------------------------------------- the pass
button_pass() { # LABEL
    local L="$1"

    # ---- the kept 15 ------------------------------------------------------
    # Undo/Redo (caret): type, undo, redo.
    type_text "PZ1"
    sleep 2   # let per-char injection settle before tapping (mid-delivery taps corrupt the buffer)
    disk_has "PZ1" || fail "undo-$L" "typing PZ1 failed"
    for _ in $(seq 1 10); do bar_tap "Undo"; disk_lacks "PZ1" 2>/dev/null && break; done
    disk_lacks "PZ1" || fail "undo-$L" "undo did not remove PZ1"
    for _ in $(seq 1 10); do bar_tap "Redo"; disk_has "PZ1" 2>/dev/null && break; done
    disk_has "PZ1" || fail "redo-$L" "redo did not restore PZ1"

    # Bold caret: ** at caret.
    focus_end; newline; type_text "B1"
    bar_tap "Bold"
    buf_has "B1**" || fail "bold-caret-$L" "expected B1**"
    # Bold selection: wrap the word (typing leaves the caret at line end;
    # select the 2 chars left).
    focus_end; newline; type_text "B2"; sel_left 2
    bar_tap "Bold"
    buf_has "*B2*" || fail "bold-sel-$L" "expected *B2*"
    # Italic caret + selection.
    focus_end; newline; type_text "I1"; bar_tap "Italic"
    buf_has "I1//" || fail "italic-caret-$L" "expected I1//"
    focus_end; newline; type_text "I2"; sel_left 2; bar_tap "Italic"
    buf_has "/I2/" || fail "italic-sel-$L" "expected /I2/"
    # Underline.
    focus_end; newline; type_text "U1"; bar_tap "Underline"
    buf_has "U1__" || fail "underline-caret-$L" "expected U1__"
    focus_end; newline; type_text "U2"; sel_left 2; bar_tap "Underline"
    buf_has "_U2_" || fail "underline-sel-$L" "expected _U2_"
    # Strikethrough.
    focus_end; newline; type_text "S1"; bar_tap "Strikethrough"
    buf_has "S1++" || fail "strike-caret-$L" "expected S1++"
    focus_end; newline; type_text "S2"; sel_left 2; bar_tap "Strikethrough"
    buf_has "+S2+" || fail "strike-sel-$L" "expected +S2+"
    # Code.
    focus_end; newline; type_text "C1"; bar_tap "Code"
    buf_has "C1~~" || fail "code-caret-$L" "expected C1~~"
    focus_end; newline; type_text "C2"; sel_left 2; bar_tap "Code"
    buf_has "~C2~" || fail "code-sel-$L" "expected ~C2~"
    # Link caret: template.
    focus_end; newline; type_text "K1"; bar_tap "Link"
    buf_has "K1[[URL][description]]" || fail "link-caret-$L" "expected K1[[URL][description]]"
    # Link with URL selection: URL becomes the target.
    focus_end; newline; type_text "https://x.dev"; home_key; sel_right 13
    bar_tap "Link"
    buf_has "[[https://x.dev][description]]" || fail "link-url-$L" "expected URL as link target"
    # Link with text selection: selection becomes the description.
    focus_end; newline; type_text "K3txt"; sel_left 5
    bar_tap "Link"
    buf_has "[[URL][K3txt]]" || fail "link-desc-$L" "expected selection as description"
    # Insert headline.
    focus_end; newline; type_text "H1"; home_key
    bar_tap "Insert headline"
    buf_has "* H1" || fail "headline-$L" "expected * H1"
    # Unordered list on + off.
    focus_end; newline; type_text "UL1"; home_key
    bar_tap "Unordered list"
    buf_has "- UL1" || fail "ul-on-$L" "expected - UL1"
    bar_tap "Unordered list"
    buf_lacks "- UL1" || fail "ul-off-$L" "bullet did not toggle off"
    # Ordered list.
    home_key
    bar_tap "Ordered list"
    buf_has "1. UL1" || fail "ol-$L" "expected 1. UL1"
    # Indent / Outdent pair.
    home_key
    bar_tap "Indent"
    buf_has "  1. UL1" || fail "indent-$L" "expected 2-space indent"
    bar_tap "Outdent"
    buf_lacks "  1. UL1" || fail "outdent-$L" "indent not removed"
    # Regression (Nov 2026 crash): caret parked ON a line's '\n' — the END of
    # a list line that has another line below it. The pre-fix line-range
    # helper inverted its substring bounds at that offset and the first
    # Indent tap killed the app (telemetry: StringIndexOutOfBounds begin 899,
    # end 898, len 900). Two Enters unwind any list (blank bullet → marker
    # dropped, see toolbar-no-select), so QI/QJ land on PLAIN lines and the
    # walk below reaches QI's trailing newline deterministically:
    # col 0 of QJ → up → col 0 of QI → MOVE_END = ON QI's own '\n'.
    focus_end
    newline; newline; type_text "QI"
    newline; type_text "QJ"
    home_key; up_lines 1
    adb_e shell input -d "$INP_D" keyevent 123; sleep 0.3   # MOVE_END
    bar_tap "Indent"
    buf_has "  QI" || fail "indent-eol-$L" "EOL-caret indent crashed or did not apply"
    bar_tap "Outdent"
    buf_lacks "  QI" || fail "outdent-eol-$L" "EOL-caret outdent crashed or did not apply"
    # Attach image: system photo picker must open; back out of it.
    bar_tap "Attach image"
    sleep 2.5
    if ! adb_e shell dumpsys activity activities 2>/dev/null | grep -qi "photopicker"; then
        fail "attach-$L" "photo picker did not open"
    fi
    capture "attach-picker-$L"
    adb_e shell input -d "$INP_D" keyevent 4; sleep 1.5
    # Insert date tap → pick date OK → cancel time → inactive [stamp].
    bar_tap "Insert date"
    e2e_wait_text "OK" 15 || fail "date-$L" "date picker did not open"
    capture "date-picker-$L"
    tap_text "OK"
    sleep 1
    adb_e shell input -d "$INP_D" keyevent 4   # cancel time picker → date-only stamp
    settle
    buf_matches "\[20[0-9]{2}-" || fail "date-$L" "expected inactive [2026-..] stamp"

    # ---- the new 7 --------------------------------------------------------
    # Special Key: menu opens (full pass in toolbar-specialkey.sh).
    bar_tap "Special Key"
    e2e_wait_text "Document end" 10 || fail "specialkey-$L" "Special Key menu did not open"
    capture "specialkey-menu-$L"
    adb_e shell input -d "$INP_D" keyevent 4; settle
    # Check list: plain line → [ ] → [X] → [ ].
    focus_end; newline; type_text "CK1"; home_key
    bar_tap "Check list"
    buf_has "- [ ] CK1" || fail "check-add-$L" "expected - [ ] CK1"
    bar_tap "Check list"
    buf_has "- [X] CK1" || fail "check-x-$L" "expected - [X] CK1"
    bar_tap "Check list"
    buf_has "- [ ] CK1" || fail "check-cycle-$L" "expected cycle back to [ ]"
    # Check list long-press: dialog lists the doc's checkbox lines; jump.
    read -r ckx cky <<< "$(bar_locate 'Check list')"
    longpress "$ckx" "$cky"
    e2e_wait_text "Check list" 10 || fail "check-dialog-$L" "checklist dialog did not open"
    capture "checklist-dialog-$L"
    e2e_tap_text_substring "CK1"
    settle
    if e2e_text_on_screen "Cancel"; then fail "check-dialog-$L" "dialog did not close on pick"
    fi
    type_text "JUMPED"
    buf_has "JUMPED- [ ] CK1" || fail "check-jump-$L" "caret did not move to the CK1 line"
    focus_end
    # Duplicate lines caret: line copies below, selection onto the copy.
    newline; type_text "DP1"
    bar_tap "Duplicate lines"
    buf_count_ge "DP1" 2 >/dev/null || fail "dup-caret-$L" "expected DP1 twice"
    # Duplicate lines with a 2-line selection.
    newline; type_text "DQ1"; newline; type_text "DQ2"; sel_up
    bar_tap "Duplicate lines"
    buf_has "DQ1
DQ2
DQ1
DQ2" || fail "dup-sel-$L" "expected both lines duplicated"
    focus_end
    # Delete lines caret.
    newline; type_text "DL1"
    bar_tap "Delete lines"
    buf_lacks "DL1" || fail "del-caret-$L" "DL1 not deleted"
    # Delete lines with a 2-line selection.
    newline; type_text "DX1"; newline; type_text "DX2"; sel_up
    bar_tap "Delete lines"
    buf_lacks "DX1" || fail "del-sel-1-$L" "DX1 not deleted"
    buf_lacks "DX2" || fail "del-sel-2-$L" "DX2 not deleted"
    focus_end
    # Insert snippet: the snippet FILE is seeded via run-as (dialog typing
    # races this emulator's slow input pipeline); the picker, insert, MRU
    # long-press, rename-edit and delete all run through the dialogs.
    adb_e shell "run-as $PKG mkdir -p files/snippets"
    tmp=$(mktemp); printf 'REPEATME' > "$tmp"; b64s=$(base64 -w0 "$tmp"); rm -f "$tmp"
    adb_e shell "run-as $PKG sh -c 'echo $b64s | base64 -d > files/snippets/e2esig.txt'"
    bar_tap "Insert snippet"
    e2e_wait_text "New snippet" 20 || fail "snippet-open-$L" "snippet picker did not open"
    tap_text "e2esig"
    settle
    buf_has "REPEATME" || fail "snippet-insert-$L" "snippet text not inserted"
    # MRU long-press: no picker, inserted again.
    focus_end; newline
    read -r snx sny <<< "$(bar_locate 'Insert snippet')"
    longpress "$snx" "$sny"
    settle
    if e2e_text_on_screen "New snippet"; then fail "snippet-mru-$L" "picker opened on long-press"
    fi
    buf_count_ge "REPEATME" 2 >/dev/null || fail "snippet-mru-$L" "MRU snippet not re-inserted"
    # Rename via the edit dialog (single field — deterministic).
    bar_tap "Insert snippet"
    e2e_wait_text "New snippet" 20 || fail "snippet-reopen-$L" "picker did not reopen"
    tap_text "Edit snippet e2esig"
    e2e_wait_text "Name" 20 || fail "snippet-edit-open-$L" "edit dialog did not open"
    tap_text "Name"
    adb_e shell input -d "$INP_D" keyevent 123   # MOVE_END in name field
    for _ in 1 2 3 4 5 6 7; do adb_e shell input -d "$INP_D" keyevent 67; done   # DEL x7 → empty
    adb_e shell input -d "$INP_D" text "sig2"
    sleep 2
    tap_text "Save"
    settle
    e2e_wait_text "sig2" 20 || fail "snippet-rename-$L" "renamed row missing"
    if e2e_text_on_screen "e2esig"; then fail "snippet-rename-$L" "old row still present"; fi
    tap_text "Delete snippet sig2"
    settle
    if e2e_text_on_screen "sig2"; then fail "snippet-delete-$L" "row not deleted"; fi
    sleep 1.5
    # Create a snippet through the dialog (name + content, generous settles).
    tap_text "New snippet"
    e2e_wait_text "Name" 20 || fail "snippet-new2-$L" "new-snippet dialog did not open"
    tap_text "Name"
    sleep 1.5   # field focus must settle before the first keystroke
    adb_e shell input -d "$INP_D" text "sig3"
    sleep 2
    e2e_tap_text_substring "Text to insert"
    sleep 1.5
    adb_e shell input -d "$INP_D" text "CREATED3"
    sleep 2
    tap_text "Save"
    settle
    e2e_wait_text "sig3" 20 || fail "snippet-create-$L" "created row missing"
    tap_text "sig3"
    settle
    buf_has "CREATED3" || fail "snippet-created-insert-$L" "created snippet did not insert"
    # (Inserting closes the picker itself — no BACK here: an extra BACK would
    # close the editor.)
    # Start new line tap: newline below, caret on it (proven by typing).
    focus_end; newline; type_text "SNLa"
    bar_tap "Start new line"
    type_text "b"
    buf_has "SNLa
b" || fail "newline-below-$L" "expected SNLa then b on the next line"
    # Start new line long-press: empty line above, caret on it.
    focus_end; newline; type_text "SL1"; home_key
    read -r snx sny <<< "$(bar_locate 'Start new line')"
    longpress "$snx" "$sny"
    settle
    type_text "t"
    buf_has "t
SL1" || fail "newline-above-$L" "expected an empty line above SL1 with the caret"
    focus_end
    # Quote wrap + toggle off.
    newline; type_text "QU1"
    bar_tap "Quote"
    sleep 8   # dump-free window: let the starved UI thread dispatch the tap
    # NB: disk patterns must be SINGLE-LINE — grep splits a multi-line -F
    # pattern into alternatives, which matched QU1 even after the unwrap.
    disk_has "#+begin_quote" || fail "quote-wrap-$L" "expected quote block around QU1"
    bar_tap "Quote"
    sleep 10  # same — the toggle-off tap needs a quiet window to dispatch
    disk_lacks "#+begin_quote" || fail "quote-off-$L" "quote did not toggle off"

    capture "final-$L"
    echo "e2e: button pass $L complete"
}

# ---------------------------------------------------------------- run
echo "e2e: seeding + folding"
seed_note || fail "seed" "seed_note failed"
set_posture fold || exit 1
echo "e2e: opening editor (fold)"
open_editor
verify_bar_set "fold"
button_pass "fold"
capture "editor-fold"

set_posture unfold || exit 1
seed_note
open_editor
verify_bar_set "unfold"
button_pass "unfold"
capture "editor-unfold"

# ---------------------------------------------------------------- logcat
sleep 1
if adb_e logcat -d 2>/dev/null | grep -q "FATAL EXCEPTION"; then
    adb_e logcat -d | grep -A 30 "FATAL EXCEPTION" | head -60 >&2
    fail "logcat" "FATAL EXCEPTION in logcat"
fi

echo "e2e: toolbar-buttons PASSED (both postures)"
