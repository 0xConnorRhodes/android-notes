#!/usr/bin/env bash
# notes agenda-double-tap-edit — double-tapping the note body in the
# Agenda split view's reader pane opens the note in edit mode with the
# caret at the tapped location (Connor, 2026-11-28). Same mechanism and
# tap->source-offset mapping as view mode (OrgDocumentView's
# sourceText + onDoubleTapEdit, v108); the pane previously passed
# neither, so a double tap there did nothing.
#
# Seeds a note whose first TODO heading is on source line 0 (24 bytes
# with the newline) and whose body paragraph is
# "body alpha bravo charlie delta echo" (source line 1). "charlie"
# starts at rendered offset 17 of the paragraph, so a double tap at the
# left quarter of its "c" must open the editor at caret 24 + 17 = 41.
# Asserts:
#   1. A single tap on the pane body does NOT open the editor.
#   2. Single taps on the pane heading still fold / unfold the section
#      (the heading tap is held for the double-tap window, as in view
#      mode, then fires).
#   3. A double tap on the body at "charlie" opens the editor with
#      caret=41 (NotesEditorScroll trace), and typing "Z" lands there:
#      the autosaved file gains "bravo Zcharlie delta echo".
#
# The double tap is synthesized with the harness's MT.java injector
# (see double-tap-edit.sh / $home_repo/apps/android/learnings/e2e-double-tap-needs-mt-injector.md:
# `input tap` cannot land both presses inside the 300ms window).
#
# Runs in both fold postures on the fold AVD; single pass on a flat AVD.
#
#   scripts/bin/android-e2e notes agenda-double-tap-edit
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"
NAME=zzagendadtap
BODY="body alpha bravo charlie delta echo"
EXPECTED_CARET=41

fail() { echo "e2e: $1" >&2; exit 1; }

absent() { # SUBSTRING — fail if it is on screen
    if e2e_text_on_screen "$1"; then
        echo "e2e: '$1' should not be on screen" >&2
        e2e_dump > "$E2E_OUT/fail-present.xml" || true
        return 1
    fi
}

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
        sleep 3
    done
    echo "e2e: posture never became $want" >&2
    return 1
}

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

shot() { # NAME — screenshot + status-bar legibility
    e2e_screenshot_matching_display "$1"
    e2e_assert_status_bar_legible "$E2E_OUT/$1.png" "$1" || fail "status bar illegible in $1"
}

# Tap the center of the node whose text EXACTLY equals $1 (the Agenda
# list row title is a substring of the reader heading's rendered text,
# so a contains-match cannot tell the heading from the row).
tap_exact() { # TEXT
    local bounds x1 y1 x2 y2 i
    for i in 1 2 3 4 5 6 7 8; do
        if bounds=$(e2e_dump | EXACT_TARGET="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read()
target = os.environ["EXACT_TARGET"]
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    if tm and tm.group(1) == target:
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
        if bm:
            print(" ".join(bm.groups())); sys.exit(0)
sys.exit(1)
' 2>/dev/null); then
            read -r x1 y1 x2 y2 <<< "$bounds"
            inp tap $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 ))
            sleep 0.7
            return 0
        fi
        sleep 1
    done
    echo "e2e: exact node not found after retries: $1" >&2
    return 1
}

seed_note() {
    local tmp b64
    tmp=$(mktemp)
    {
        printf '* TODO Agenda dtap task\n'
        printf 'body alpha bravo charlie delta echo\n'
        printf '* TODO Second agenda task\n'
        printf 'second body marker\n'
    } > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/$NAME.org'"
}

MT_SH="CLASSPATH=/data/local/tmp/mtinject.dex app_process /system/bin MT"
build_mt() {
    : "${ANDROID_HOME:?ANDROID_HOME not set}"
    local w jar d8
    w=$(mktemp -d)
    jar="$ANDROID_HOME/platforms/android-35/android.jar"
    d8=$(ls "$ANDROID_HOME"/build-tools/*/d8 | sort -V | tail -1)
    javac --release 11 -cp "$jar" -d "$w" "$(dirname "${BASH_SOURCE[0]}")/../movie_player/MT.java" || return 1
    "$d8" --lib "$jar" --release "$w"/MT.class --output "$w" || return 1
    adb_e push "$w/classes.dex" /data/local/tmp/mtinject.dex >/dev/null || return 1
}
build_mt || fail "mt injector build failed"

double_tap() { # X Y — 60ms press, 80ms gap, 60ms press
    adb_e shell "$MT_SH dtap $1 $2 60 80 60"
}

open_caret() {
    adb_e shell "logcat -d -s NotesEditorScroll:v" 2>/dev/null | tr -d '\r' | \
        { grep -o 'open caret=[0-9-]*' || true; } | tail -1 | cut -d= -f2
}

run_pass() { # LABEL
    local label="$1"
    seed_note
    adb_e shell am force-stop "$PKG"
    e2e_launch "$PKG"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    local li
    for li in 1 2 3; do
        e2e_wait_text "New note" 40 && break
        [ "$li" = 3 ] && fail "$label: app never came to the foreground"
        e2e_launch "$PKG"
    done
    INP_D="$(notes_display)"; INP_D="${INP_D:-0}"
    sleep 1

    # Open the Agenda tab and tap the task: the split reader pane opens.
    tap_text "Agenda"
    e2e_wait_text "Agenda dtap task" 20 || fail "$label: agenda task did not appear"
    tap_text "Agenda dtap task"
    e2e_wait_text "Close split" 20 || fail "$label: reader split did not open"
    e2e_wait_text "$BODY" 20 || fail "$label: note body not rendered in the reader pane"
    shot "$label-01-reader-pane"

    # --- 1. single tap on the body: no editor ------------------------------
    tap_text "$BODY"
    sleep 1
    absent "Insert headline" || fail "$label: single tap on the pane body opened the editor"
    e2e_wait_text "$BODY" 10 || fail "$label: body vanished after a single tap"

    # --- 2. single taps on the pane heading still fold / unfold ------------
    tap_exact "* TODO Agenda dtap task"
    sleep 1
    absent "$BODY" || fail "$label: single tap did not fold the pane heading"
    absent "Insert headline" || fail "$label: heading single tap opened the editor"
    tap_exact "* TODO Agenda dtap task..."
    sleep 1
    e2e_wait_text "$BODY" 10 || fail "$label: second single tap did not unfold the pane heading"
    shot "$label-02-single-taps"

    # --- 3. double tap the body at "charlie": editor at caret 41 -----------
    local bounds x1 y1 x2 y2 tx ty caret
    bounds=$(e2e_node_bounds "$BODY") || fail "$label: body node not found"
    read -r x1 y1 x2 y2 <<< "$bounds"
    # Left quarter of the "c" of charlie: rendered char index 17. The
    # paragraph node spans the full row width, so a width fraction does
    # not map to a character (double-tap-edit.sh step 5 found the same);
    # at this AVD's density and the app's body font one character is
    # ~22.5px, so aim 17.3 characters in from the node's left edge.
    tx=$(python3 -c "print(int($x1 + 17.3 * 22.5))")
    ty=$(( (y1 + y2) / 2 ))
    adb_e shell logcat -c >/dev/null 2>&1 || true
    double_tap "$tx" "$ty"
    e2e_wait_text "Insert headline" 20 || fail "$label: double tap in the reader pane did not open the editor"
    sleep 1
    caret="$(open_caret)"
    [ "$caret" = "$EXPECTED_CARET" ] || fail "$label: editor opened with caret=$caret, expected $EXPECTED_CARET"
    shot "$label-03-editor"

    # --- 4. typing lands at the caret ---------------------------------------
    inp text Z
    local i ok=0
    for i in $(seq 1 20); do
        sleep 1
        if adb_e shell "run-as $PKG cat files/notes/$NAME.org" 2>/dev/null | grep -q "bravo Zcharlie delta echo"; then
            ok=1; break
        fi
    done
    [ "$ok" = 1 ] || fail "$label: typed Z did not land at the double-tap caret in the saved file"
    tap_text "Close"
    e2e_wait_text "Zcharlie delta echo" 15 || fail "$label: back in view mode after close, edited text not rendered"
    shot "$label-04-view-after"
    echo "notes agenda-double-tap-edit [$label]: OK (caret=$caret)"
}

AVD_NAME=$(adb_e emu avd name 2>/dev/null | head -1 | tr -d '\r')
case "$AVD_NAME" in
    *fold*|*Fold*)
        set_posture fold
        run_pass folded
        set_posture unfold
        run_pass unfolded
        ;;
    *)
        run_pass flat
        ;;
esac

echo "notes agenda-double-tap-edit: OK"
