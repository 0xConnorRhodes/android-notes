#!/usr/bin/env bash
# notes double-tap-edit — double-tapping the note body in view mode opens
# the editor with the caret at the second tap's position.
#
# Seeds a note with a headline, a body paragraph, and a list item whose
# content is "alpha bravo charlie delta echo" (source line 4, starting at
# source offset 50; "charlie" starts at source offset 64). Asserts:
#   1. Single taps keep working: one tap on the headline folds the section
#      (body paragraph disappears), a second single tap unfolds it. The
#      editor does NOT open.
#   2. A double tap on the list item content, aimed at the left quarter of
#      the "c" of "charlie" (rendered offset 12 of the content), opens the
#      editor. The debug build's open-caret trace (logcat tag
#      NotesEditorScroll) must read exactly caret=64: the item's source
#      slice start (50) + bullet prefix (2) + rendered offset (12).
#   3. Typing "Z" inserts it at that caret: the autosaved file gains
#      "bravo Zcharlie delta echo".
#   4. NO SHIFT: entering edit mode must not scroll. The tapped line's
#      screen top in edit mode (from the editor's anchor trace: the
#      initial scroll places the line at the exact screen Y it had in
#      view mode) must match its view-mode top within 12px. Asserted for
#      the list line (2) and again for the headline (below), where the
#      first visible line is also asserted: line 0 at the top in view
#      mode, line 0 at the top in edit mode.
#   5. A second seeded note carries a properties drawer: a double tap on
#      the drawer's rendered value ("some-id-123", a PropertiesCard row,
#      v112) opens the editor at the value's source offset (41-42), and a
#      double tap on "after" in the plain paragraph after the drawer
#      lands at caret 84. Headline double tap (4) plus these cover every
#      row type that carries the gesture after the v113 swipe refactor.
#
# The double tap is synthesized with the harness's MT.java injector
# (movie_player/MT.java, `dtap` command: one app_process process injects
# both presses with exact dwell/gap timing). `input tap` cannot do it:
# each invocation pays a full app_process startup (~300-500ms on this
# AVD), so the second tap's DOWN lands outside the 300ms double-tap
# window no matter how the calls are batched (verified: two batched
# `input tap`s, and an emulator-console `event send` batch, each
# produced exactly one single-tap callback in the app). Guest
# /dev/input/event* is root-only and this AVD's adbd cannot root.
#
# Runs in both fold postures on the fold AVD (real hinge state, never wm
# size overrides); single pass on a flat AVD.
#
#   scripts/bin/android-e2e notes double-tap-edit
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
# Seed notes must stay local: disable sync before the first launch.
e2e_disable_app_sync "$PKG"
NAME=zzdoubletap
NAME2=zzdtprops
CONTENT_TEXT="alpha bravo charlie delta echo"
EXPECTED_CARET=64

fail() { echo "e2e: $1" >&2; exit 1; }

absent() { # SUBSTRING — fail if it is on screen
    if e2e_text_on_screen "$1"; then
        echo "e2e: '$1' should not be on screen" >&2
        e2e_dump > "$E2E_OUT/fail-present.xml" || true
        return 1
    fi
}

# ---------------------------------------------------------------- fold posture
# Copied from dictate-scroll.sh: real hinge state only — with a wm size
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

seed_note() {
    # Ship the note as one base64 blob (the device shell re-parses quoted
    # strings; see edit-view-scroll.sh).
    local tmp b64
    tmp=$(mktemp)
    {
        printf '* zzfoldcheck section\n\n'
        printf 'foldbody marker paragraph\n\n'
        printf -- '- alpha bravo charlie delta echo\n\n'
        printf 'trailing line\n'
    } > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/$NAME.org'"
}

seed_note2() {
    # Properties drawer note. Source offsets: headline line 0 (18 bytes),
    # :PROPERTIES: at 18, ":ID: some-id-123" at 31 (value starts at 36),
    # :Owner: at 48, :END: at 63, body paragraph at 69 ("after" at +15).
    local tmp b64
    tmp=$(mktemp)
    {
        printf '* zzprops heading\n'
        printf ':PROPERTIES:\n'
        printf ':ID: some-id-123\n'
        printf ':Owner: connor\n'
        printf ':END:\n'
        printf 'body paragraph after drawer words\n'
    } > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/$NAME2.org'"
}

# --- build + push the MT touch injector (from movie_player's scenarios) ---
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

# True double tap at display pixel (X, Y): 60ms press, 80ms gap, 60ms press.
double_tap() { # X Y
    adb_e shell "$MT_SH dtap $1 $2 60 80 60"
}

open_caret() { # -> last "open caret=N" from the editor's debug trace
    adb_e shell "logcat -d -s NotesEditorScroll:v" 2>/dev/null | tr -d '\r' | \
        { grep -o 'open caret=[0-9-]*' || true; } | tail -1 | cut -d= -f2
}

trace_num() { # PATTERN — last "PATTERN=<int>" in the NotesEditorScroll trace
    adb_e shell "logcat -d -s NotesEditorScroll:v" 2>/dev/null | tr -d '\r' | \
        { grep -o "$1=[0-9-]*" || true; } | tail -1 | cut -d= -f2
}

# assert_no_shift VIEW_TOP LABEL — the editor's anchor trace must place
# the tapped line's top within 12px of its view-mode screen top.
assert_no_shift() { # VIEW_TOP WHAT
    local view_top="$1" what="$2" ed_y dy
    ed_y=$(trace_num 'anchor lineScreenY')
    [ -n "$ed_y" ] || fail "$label: no editor anchor trace for $what"
    dy=$(( ed_y - view_top )); [ $dy -lt 0 ] && dy=$(( -dy ))
    echo "notes double-tap-edit [$label]: $what line viewY=$view_top editorY=$ed_y shift=${dy}px"
    [ "$dy" -le 12 ] || fail "$label: $what line shifted ${dy}px entering edit mode (view top=$view_top, editor top=$ed_y)"
    LAST_SHIFT=$dy
}

run_pass() { # LABEL
    local label="$1"
    seed_note
    seed_note2
    adb_e shell am force-stop "$PKG"
    e2e_launch "$PKG"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    # The monkey launch occasionally never brings the app forward on a
    # busy pooled AVD; relaunch and retry before giving up.
    local li
    for li in 1 2 3; do
        e2e_wait_text "New note" 40 && break
        [ "$li" = 3 ] && fail "$label: app never came to the foreground"
        e2e_launch "$PKG"
    done
    INP_D="$(notes_display)"; INP_D="${INP_D:-0}"
    sleep 1

    # Open the seeded note via search.
    tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 0.5
    inp text "$NAME"
    e2e_wait_text "$NAME" 15
    tap_text "$NAME"
    e2e_wait_text "foldbody marker paragraph" 20
    e2e_wait_text "$CONTENT_TEXT" 10
    e2e_screenshot "$label-01-view"

    # --- 1. single taps still fold/unfold the headline ---------------------
    tap_text "* zzfoldcheck section"
    sleep 1   # headline clicks now resolve after the double-tap timeout
    absent "foldbody marker paragraph" || fail "$label: single tap did not fold the section"
    absent "Insert headline" || fail "$label: single tap opened the editor"
    # Folded headlines gain the org "..." ellipsis in their rendered text.
    tap_text "* zzfoldcheck section..."
    sleep 1
    e2e_wait_text "foldbody marker paragraph" 10 || fail "$label: second single tap did not unfold"
    e2e_screenshot "$label-02-single-taps"

    # --- 2. double tap the list item at "charlie" --------------------------
    local bounds x1 y1 x2 y2 tx ty
    bounds=$(e2e_node_bounds "$CONTENT_TEXT") || fail "$label: list content node not found"
    read -r x1 y1 x2 y2 <<< "$bounds"
    # Left quarter of the "c" of charlie: rendered char index 12 of 31.
    tx=$(python3 -c "print(int($x1 + ($x2-$x1) * 12.3 / 31))")
    ty=$(( (y1 + y2) / 2 ))
    double_tap "$tx" "$ty"
    sleep 2
    adb_e shell "logcat -d -s NotesEditorScroll:v" > "$E2E_OUT/$label-dt.log" 2>/dev/null || true
    e2e_wait_text "Insert headline" 20 || fail "$label: double tap did not open the editor"
    sleep 1
    local caret
    caret="$(open_caret)"
    [ "$caret" = "$EXPECTED_CARET" ] || fail "$label: editor opened with caret=$caret, expected $EXPECTED_CARET"
    # No shift: the list line's top (y1 from the view dump above) must be
    # the editor's line top too.
    assert_no_shift "$y1" "charlie"
    local shift1=$LAST_SHIFT
    e2e_screenshot "$label-03-editor"

    # --- 3. typing lands at the caret --------------------------------------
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
    e2e_screenshot "$label-04-view-after"

    # --- 4. double tap the headline: no shift, first line stays first ----
    local hbounds hx1 hy1 hx2 hy2 hcx hcy h_first h_top
    hbounds=$(e2e_node_bounds "* zzfoldcheck section") || fail "$label: headline node not found after close"
    read -r hx1 hy1 hx2 hy2 <<< "$hbounds"
    hcx=$(( (hx1 + hx2) / 2 )); hcy=$(( (hy1 + hy2) / 2 ))
    adb_e shell logcat -c >/dev/null 2>&1 || true
    double_tap "$hcx" "$hcy"
    e2e_wait_text "Insert headline" 20 || fail "$label: headline double tap did not open the editor"
    sleep 1
    assert_no_shift "$hy1" "headline"
    local shift2=$LAST_SHIFT
    h_first=$(trace_num 'firstLine')
    h_top=$(trace_num 'topLine')
    [ "$h_first" = "0" ] || fail "$label: view-mode first visible line was $h_first, expected 0"
    [ "$h_top" = "0" ] || fail "$label: editor first visible line is $h_top, expected 0 (same as view mode)"
    echo "notes double-tap-edit [$label]: first visible line view=0 editor=$h_top"
    e2e_screenshot "$label-05-editor-headline"
    tap_text "Close"
    e2e_wait_text "trailing line" 15 || fail "$label: back in view mode after headline edit close"
    echo "notes double-tap-edit [$label]: OK (caret=$caret, charlie shift=${shift1}px, headline shift=${shift2}px, first line 0 in both modes)"

    # --- 5. properties card value + paragraph after the drawer -------------
    # Relaunch rather than Back: the list reached via Back does not
    # reliably expose the same Search node as a cold start.
    adb_e shell am force-stop "$PKG"
    e2e_launch "$PKG"
    for li in 1 2 3; do
        e2e_wait_text "New note" 40 && break
        [ "$li" = 3 ] && fail "$label: relaunch for the properties note failed"
        e2e_launch "$PKG"
    done
    INP_D="$(notes_display)"; INP_D="${INP_D:-0}"
    sleep 1
    tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 0.5
    inp text "$NAME2"
    e2e_wait_text "$NAME2" 15
    tap_text "$NAME2"
    e2e_wait_text "body paragraph after drawer words" 20 || fail "$label: properties note did not open"
    # Double tap the property value: center of "some-id-123" is rendered
    # offset 5-6 into the value, which starts at source offset 36.
    local pb px1 py1 px2 py2 pcx pcy pcaret
    pb=$(e2e_node_bounds "some-id-123") || fail "$label: property value node not found"
    read -r px1 py1 px2 py2 <<< "$pb"
    pcx=$(( (px1 + px2) / 2 )); pcy=$(( (py1 + py2) / 2 ))
    adb_e shell logcat -c >/dev/null 2>&1 || true
    double_tap "$pcx" "$pcy"
    e2e_wait_text "Insert headline" 20 || fail "$label: property value double tap did not open the editor"
    sleep 1
    pcaret="$(open_caret)"
    { [ "$pcaret" -ge 41 ] && [ "$pcaret" -le 42 ]; } || fail "$label: property value caret=$pcaret, expected 41..42"
    echo "notes double-tap-edit [$label]: property value caret=$pcaret"
    tap_text "Close"
    e2e_wait_text "body paragraph after drawer words" 15 || fail "$label: back in view mode after property edit close"
    # Double tap "after" in the paragraph after the drawer: the paragraph
    # starts at source offset 69, "after" at rendered offset 15. The
    # paragraph node spans the full row width, so a width fraction does
    # not map to a character; at this AVD's density and the app's body
    # font one character is ~22.5px, so aim 15.5 characters in from the
    # node's left edge (measured: 428px landed at rendered offset 19).
    local gb gx1 gy1 gx2 gy2 gtx gty gcaret
    gb=$(e2e_node_bounds "body paragraph after drawer words") || fail "$label: paragraph node not found"
    read -r gx1 gy1 gx2 gy2 <<< "$gb"
    gtx=$(( gx1 + 349 ))
    gty=$(( (gy1 + gy2) / 2 ))
    adb_e shell logcat -c >/dev/null 2>&1 || true
    double_tap "$gtx" "$gty"
    e2e_wait_text "Insert headline" 20 || fail "$label: paragraph double tap did not open the editor"
    sleep 1
    gcaret="$(open_caret)"
    { [ "$gcaret" -ge 84 ] && [ "$gcaret" -le 86 ]; } || fail "$label: paragraph caret=$gcaret, expected 84..86 (inside 'after')"
    echo "notes double-tap-edit [$label]: paragraph-after-drawer caret=$gcaret"
    e2e_screenshot "$label-06-editor-paragraph"
    tap_text "Close"
    e2e_wait_text "body paragraph after drawer words" 15 || fail "$label: back in view mode after paragraph edit close"
}

# Fold postures only on a fold AVD (the runner's default notes device is
# the flat phone pool, whose device_state service answers but has no
# hinge to flip). On the fold AVD: folded pass, then unfolded pass.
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

echo "notes double-tap-edit: OK"
