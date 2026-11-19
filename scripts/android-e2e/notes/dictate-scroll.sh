#!/usr/bin/env bash
# notes dictate-scroll — an IME/dictation-style insertion must not move the
# editor viewport.
#
# Reproduces the exact transport the dictation driver uses to insert dictated text
# (commitText where reachable, else ACTION_SET_TEXT with the whole spliced
# buffer, then a 250ms-delayed ACTION_SET_SELECTION) via the debug-only
# InsertDriverService (src/debug — not in the release APK), while a debug
# scroll trace (logcat tag NotesEditorScroll) records the editor's scroll
# offset. Asserts the offset is IDENTICAL before and after the insertion,
# that the transcript lands at the caret the inserter asked for, that the
# autosaved file holds it, and that plain typing + gesture scrolling still
# work afterwards. Runs in both fold postures on the fold AVD (real hinge
# state, never wm size overrides); single pass on a flat AVD.
#
#   scripts/bin/android-e2e notes dictate-scroll
#   scripts/bin/android-e2e notes dictate-scroll --device-class fold
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
# Seed notes must stay local: disable sync before the first launch.
e2e_disable_app_sync "$PKG"
NAME=zzdictatescroll
TRANSCRIPT="dictated marker sentence omega"

fail() { echo "e2e: $1: $2" >&2; exit 1; }

# ---------------------------------------------------------------- fold posture
# Copied from toolbar-buttons.sh: real hinge state only — with a wm size
# override active, dump coords and input injection desync and every tap
# silently misses.
posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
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
capture() { # NAME — screencap the display the app is on (fold-safe; never fatal:
    #       screenshots are artifacts, not assertions)
    local idx=0 ids id
    if [ -n "$(posture)" ] && [ "$(posture)" = "0" ]; then idx=1; fi
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | { grep -oE '[0-9]{10,}' || true; })
    id=$(printf '%s\n' "$ids" | sed -n "$((idx + 1))p")
    [ -z "$id" ] && id=$(printf '%s\n' "$ids" | head -1)
    if [ -n "$id" ]; then
        adb_e shell screencap -d "$id" -p /data/local/tmp/e2e_ds.png >/dev/null 2>&1 || true
    fi
    adb_e shell screencap -p /data/local/tmp/e2e_ds.png >/dev/null 2>&1 || true
    adb_e pull /data/local/tmp/e2e_ds.png "$E2E_OUT/$1.png" >/dev/null 2>&1 || true
}

# The display the notes task renders on (folded: the cover display — plain
# `input` targets the dead inner display and taps land on nothing).
notes_display() {
    adb_e shell dumpsys activity activities 2>/dev/null | tr -d '\r' \
        | python3 -c '
import re, sys
for block in sys.stdin.read().split("Task{"):
    if "com.connor.notes" in block:
        m = re.search(r"displayId=(\d+)", block)
        if m:
            print(m.group(1)); break
'
}
INP_D=0
inp() { adb_e shell input -d "$INP_D" "$@"; }
screen_wh() { # -> prints "w h" of the active display
    local wh
    wh=$(adb_e shell wm size | tr -d '\r' | { grep -o '[0-9]\+x[0-9]\+' || true; } | head -1)
    echo "${wh%x*} ${wh#*x}"
}
tap_text() { # TEXT — e2e_tap_text but injecting on the app's display
    local center i
    for i in 1 2 3 4 5 6 7 8; do
        if center=$(e2e_node_center "$1" 2>/dev/null); then
            inp tap $center
            sleep 0.7
            return 0
        fi
        sleep 1
    done
    echo "e2e: node not found after retries: $1" >&2
    return 1
}

# ---------------------------------------------------------------- scroll trace
# All parsers are pipefail-safe: a no-match grep inside a live adb pipe must
# yield EMPTY, not a nonzero pipeline that kills the scenario under set -e.
last_scroll() { # -> last recorded scroll offset from the debug trace
    adb_e shell "logcat -d -s NotesEditorScroll:v" 2>/dev/null | tr -d '\r' | \
        { grep -o 'scroll=[0-9-]*' || true; } | tail -1 | cut -d= -f2
}
wait_scroll_stable() { # -> print the settled scroll offset
    local prev cur i
    prev="$(last_scroll)"
    for i in $(seq 1 40); do
        sleep 0.7
        cur="$(last_scroll)"
        if [ -n "$cur" ] && [ "$cur" = "$prev" ]; then echo "$cur"; return 0; fi
        prev="$cur"
    done
    echo "${prev:-NONE}"
}
dump_trace() { # NAME — pull the trace window into the artifacts
    adb_e shell "logcat -d -s NotesEditorScroll:v InsertDriver:v" 2>/dev/null \
        | tr -d '\r' > "$E2E_OUT/$1.log"
}
wait_driver_done() { # MODE — wait for the driver's completion log (10s)
    local i
    for i in $(seq 1 20); do
        adb_e shell "logcat -d -s InsertDriver:v" 2>/dev/null | tr -d '\r' | \
            grep -qF "insert mode=$1 ok=" && return 0
        sleep 0.5
    done
    return 1
}
driver_caret() { # -> targetCaret from the last InsertDriver splice log
    adb_e shell "logcat -d -s InsertDriver:v" 2>/dev/null | tr -d '\r' | \
        { grep -o 'targetCaret=[0-9]*' || true; } | tail -1 | cut -d= -f2
}
applied_caret() { # -> caret the editor APPLIED, from the last accepted-edit trace line
    adb_e shell "logcat -d -s NotesEditorScroll:v" 2>/dev/null | tr -d '\r' | \
        { grep 'applied sel=' || true; } | tail -1 | sed 's/.*applied sel=//' | cut -d' ' -f1 | cut -d- -f1
}

# ---------------------------------------------------------------- seed + save
seed_note() {
    local tmp b64 i
    tmp=$(mktemp)
    {
        printf 'TOPMARKER alpha\n\n'
        printf '* Daily log\n\n'
        for i in $(seq 1 40); do
            printf 'filler line %s of the dictation scroll note with some padding text here\n\n' "$i"
        done
        printf '* Tasks\n\n'
        for i in $(seq 41 110); do
            printf 'filler line %s of the dictation scroll note with some padding text here\n\n' "$i"
        done
        printf 'DEEPMARKER omega\n\n'
    } > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/$NAME.org'"
    adb_e shell "run-as $PKG wc -c files/notes/$NAME.org"
}
disk_has() { # SUBSTRING — poll the autosaved file (3s debounce)
    local i body
    for i in $(seq 1 20); do
        # Capture first, THEN grep: grep -q on a live adb pipe closes it and
        # SIGPIPEs the pipeline (pipefail) even on a match.
        body=$(adb_e shell "run-as $PKG cat files/notes/$NAME.org 2>/dev/null" | tr -d '\r')
        printf '%s' "$body" | grep -qF -- "$1" && return 0
        sleep 1
    done
    return 1
}

enable_driver() {
    adb_e shell settings put secure enabled_accessibility_services \
        "$PKG/com.connor.notes.debugtools.InsertDriverService"
    adb_e shell settings put secure accessibility_enabled 1
    # The service binds asynchronously; wait for its own connect log so a
    # broadcast fired too early cannot silently no-op.
    local i
    for i in $(seq 1 20); do
        adb_e shell "logcat -d -s InsertDriver:v" 2>/dev/null | tr -d '\r' | grep -qF "listening" && { sleep 0.5; return 0; }
        sleep 1
    done
    adb_e shell settings get secure enabled_accessibility_services >&2
    fail "insert-driver" "service never connected (settings line above)"
}
disable_driver() {
    adb_e shell settings put secure enabled_accessibility_services "" >/dev/null 2>&1 || true
    adb_e shell settings put secure accessibility_enabled 0 >/dev/null 2>&1 || true
}
trap disable_driver EXIT

# ---------------------------------------------------------------- flow bits
open_editor() { # force-stop -> launch -> search -> note -> editor
    adb_e shell am force-stop "$PKG" 2>/dev/null || true
    e2e_launch "$PKG"
    e2e_wait_text "New note" 60
    sleep 1
    INP_D=$(notes_display); [ -z "$INP_D" ] && INP_D=0
    tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 0.5
    inp text "$NAME"
    sleep 2
    e2e_wait_text "$NAME" 15
    tap_text "$NAME"
    e2e_wait_text "TOPMARKER alpha" 20
    sleep 1
    tap_text "Edit"
    e2e_wait_text "Insert headline" 20
    sleep 1
}
place_caret() { # tap mid-text (40% down, comfortably inside the follow margins)
    local w h
    read -r w h <<< "$(screen_wh)"
    inp tap $((w / 2)) $((h * 40 / 100))
    # Let the IME come up and the viewport/caret settle.
    adb_e shell 'for i in $(seq 1 60); do dumpsys input_method 2>/dev/null | grep -q mInputShown=true && echo SHOWN && exit 0; sleep 0.5; done; echo NEVER' \
        | tr -d '\r' | grep -q SHOWN || echo "e2e: IME did not show (continuing)" >&2
    sleep 1.5
}

# ================================================================ run
echo "e2e: seeding + enabling insert driver"
seed_note
e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
e2e_wait_text "New note" 60
enable_driver

adb_e shell logcat -c
LEG=0
# Posture legs only on the pooled fold AVD (a phone AVD reports device_state 0
# too — gate on the AVD name, not on print-state output).
IS_FOLD=$(adb_e emu avd name 2>/dev/null | tr -d '\r' | head -1 | grep -c fold || true)
for WANT in unfold fold; do
    [ "$IS_FOLD" = "1" ] || WANT=flat   # phone AVD: single pass
    echo "e2e: --- leg $LEG posture=$WANT ---"
    if [ "$WANT" != "flat" ]; then set_posture "$WANT" || exit 1; fi
    seed_note   # fresh buffer per leg (insertions accumulate otherwise)
    adb_e shell logcat -c

    open_editor
    # am force-stop strips enabled_accessibility_services — re-enable the
    # driver AFTER the stop, every leg (float_dictate learning).
    enable_driver
    place_caret
    S0=$(wait_scroll_stable)
    if [ -z "$S0" ] || [ "$S0" = "NONE" ]; then
        fail "$WANT-scroll-trace" "no scroll samples — debug trace missing?"
    fi
    echo "e2e: leg=$WANT scroll before insertion S0=$S0"
    capture "$LEG-$WANT-1-before"

    # NB: no logcat -c here — the trace only logs CHANGES, so a clean window
    # after the broadcast would read as "no samples" when the viewport held
    # still (the goal). S1 just reads the newest line, which is S0's line if
    # nothing moved.
    #
    # Leg 1: mode=fd — the FULL the dictation driver ladder (commitText attempt →
    # SET_TEXT → delayed SET_SELECTION), the transport real dictation uses.
    adb_e shell "am broadcast -a com.connor.notes.debugtools.INSERT --es text '$TRANSCRIPT' --es mode fd" > "$E2E_OUT/$LEG-$WANT-broadcast.txt"
    wait_driver_done fd || FAIL="fd: driver never completed the insertion"
    sleep 1
    S1=$(wait_scroll_stable)
    TARGET=$(driver_caret); APPLIED=$(applied_caret)
    dump_trace "$LEG-$WANT-insert"
    echo "e2e: leg=$WANT fd scroll after insertion S1=$S1 targetCaret=$TARGET appliedCaret=$APPLIED"
    FAIL=""
    [ "$S1" = "$S0" ] || FAIL="viewport moved: S0=$S0 S1=$S1"
    if [ -z "$TARGET" ] || [ -z "$APPLIED" ] || [ "$TARGET" != "$APPLIED" ]; then
        FAIL="$FAIL; caret mismatch: driver=$TARGET applied=$APPLIED (end-of-buffer artifact?)"
    fi
    # The follow effect must not have chased anything: with the caret held at
    # the splice point it has no reason to fire at all.
    if grep -q 'follow sel=' "$E2E_OUT/$LEG-$WANT-insert.log"; then
        FAIL="$FAIL; caret-follow fired during insertion"
    fi

    # Leg 2: mode=nosel — SET_TEXT with NO caret-restore action. The reported
    # caret stays at end-of-buffer; only the editor's own handling can keep
    # the viewport (and caret) at the splice point.
    S0N=$(last_scroll)
    adb_e shell "am broadcast -a com.connor.notes.debugtools.INSERT --es text '$TRANSCRIPT' --es mode nosel" > "$E2E_OUT/$LEG-$WANT-broadcast-nosel.txt"
    wait_driver_done nosel || FAIL="$FAIL nosel: driver never completed the insertion"
    sleep 1
    S1N=$(wait_scroll_stable)
    TARGETN=$(driver_caret); APPLIEDN=$(applied_caret)
    dump_trace "$LEG-$WANT-insert"
    echo "e2e: leg=$WANT nosel scroll S0=$S0N S1=$S1N targetCaret=$TARGETN appliedCaret=$APPLIEDN"
    [ "$S1N" = "$S0N" ] || FAIL="$FAIL; nosel viewport moved: S0=$S0N S1=$S1N"
    if [ -z "$APPLIEDN" ] || [ "$TARGETN" != "$APPLIEDN" ]; then
        FAIL="$FAIL; nosel caret not held at splice: driver=$TARGETN applied=$APPLIEDN"
    fi
    if grep -q 'follow sel=' "$E2E_OUT/$LEG-$WANT-insert.log"; then
        FAIL="$FAIL; nosel caret-follow fired"
    fi
    capture "$LEG-$WANT-2-after"

    # Autosave must hold both transcripts, exactly twice.
    sleep 4
    adb_e shell "run-as $PKG cat files/notes/$NAME.org" > "$E2E_OUT/$LEG-$WANT-file.txt" 2>/dev/null || true
    # Occurrences, not matching lines: consecutive insertions share one line.
    N=$(grep -oF "$TRANSCRIPT" "$E2E_OUT/$LEG-$WANT-file.txt" 2>/dev/null | wc -l)
    [ "$N" = "2" ] || FAIL="$FAIL; transcript count in saved file = ${N:-0}, want 2"

    # Normal typing still works: text lands, no crash, viewport stays sane.
    S_T0=$(last_scroll)
    inp text "typedword"
    sleep 1.5
    S_T1=$(wait_scroll_stable)
    dump_trace "$LEG-$WANT-typing"
    disk_has "typedword" || FAIL="$FAIL; typed text missing from saved file"
    if [ "$S_T1" != "$S_T0" ]; then
        echo "e2e: leg=$WANT typing moved scroll $S_T0->$S_T1 (allowed near edges)" >&2
    fi

    # Gesture scrolling still works (swipe stays above the raised IME).
    S_G0=$(last_scroll)
    read -r w h <<< "$(screen_wh)"
    inp swipe $((w / 2)) $((h * 45 / 100)) $((w / 2)) $((h * 20 / 100)) 200
    sleep 1
    S_G1=$(wait_scroll_stable)
    inp swipe $((w / 2)) $((h * 20 / 100)) $((w / 2)) $((h * 45 / 100)) 200
    sleep 1
    S_G2=$(wait_scroll_stable)
    dump_trace "$LEG-$WANT-scrolling"
    if [ -z "$S_G1" ] || [ "$S_G1" = "$S_G0" ]; then FAIL="$FAIL; gesture scroll had no effect"; fi
    [ -n "$S_G2" ] || FAIL="$FAIL; gesture scroll trace vanished"
    capture "$LEG-$WANT-3-scrolled"

    if adb_e shell "logcat -d" 2>/dev/null | tr -d '\r' | grep -q "FATAL EXCEPTION"; then
        FAIL="$FAIL; FATAL EXCEPTION in logcat"
    fi

    if [ -n "$FAIL" ]; then
        fail "$WANT" "$FAIL"
    fi
    echo "e2e: leg=$WANT PASS (fd S0=S1=$S0 nosel S0=S1=$S0N, driverCaret=appliedCaret=$APPLIEDN)"
    dump_trace "$LEG-$WANT-insert"

    LEG=$((LEG+1))
    # Fold AVD: second posture. Phone AVD: done.
    [ "$IS_FOLD" = "1" ] || break
done

echo "e2e: dictate-scroll PASSED"
