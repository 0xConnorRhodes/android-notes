#!/usr/bin/env bash
# notes edit-view-scroll — toggling edit/view keeps the same text on screen.
# Seeds a long note (TOPMARKER at the top, DEEPMARKER at the bottom) and:
#   1. opens it, edits, scrolls the buffer to the bottom, closes → view
#      shows DEEPMARKER and not TOPMARKER
#   2. scrolls the rendered note back to the top, then down to DEEPMARKER,
#      opens the editor, closes without scrolling → still on DEEPMARKER
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
# Seed notes must stay local: disable sync before the first launch.
e2e_disable_app_sync "$PKG"
W=540
NAME=zzscrollanchor

absent() { # SUBSTRING — fail if it is on screen
    if e2e_text_on_screen "$1"; then
        echo "e2e: '$1' should not be on screen" >&2
        e2e_dump > "$E2E_OUT/fail-present.xml" || true
        return 1
    fi
}

# Finger-up swipes reveal content below. Stop once NEEDLE is showing.
scroll_until() { # NEEDLE [MAX]
    local needle="$1" max="${2:-24}" i
    for i in $(seq 1 "$max"); do
        e2e_text_on_screen "$needle" && return 0
        adb_e shell input swipe $W 1700 $W 500 80
        sleep 0.35
    done
    e2e_text_on_screen "$needle"
}

# Finger-down swipes reveal content above.
scroll_up_until() { # NEEDLE [MAX]
    local needle="$1" max="${2:-24}" i
    for i in $(seq 1 "$max"); do
        e2e_text_on_screen "$needle" && return 0
        adb_e shell input swipe $W 500 $W 1700 80
        sleep 0.35
    done
    e2e_text_on_screen "$needle"
}

seed_note() {
    # The device shell re-parses `adb shell` arguments, so a quoted script
    # with redirects never survives as one `sh -c` string. Ship the note as
    # one base64 blob instead (no spaces, no redirects on the device shell).
    local tmp b64
    tmp=$(mktemp)
    {
        printf 'TOPMARKER alpha\n\n'
        local i
        for i in $(seq 1 70); do
            printf 'filler line %s of the scroll anchor note\n\n' "$i"
        done
        printf 'DEEPMARKER omega\n\n'
    } > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/zzscrollanchor.org'"
    adb_e shell "run-as $PKG wc -c files/notes/zzscrollanchor.org"
}

e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
e2e_wait_text "New note" 60

seed_note
adb_e shell am force-stop "$PKG"
e2e_launch "$PKG"
e2e_wait_text "New note" 30
sleep 1

# Search finds the seeded note even when folders fill the root list.
e2e_tap_text "Search"
e2e_wait_text "Search notes" 15
sleep 0.5
adb_e shell input text "$NAME"
e2e_wait_text "$NAME" 15
e2e_tap_text "$NAME"
e2e_wait_text "TOPMARKER alpha" 20
e2e_screenshot 01-view-top
absent "DEEPMARKER omega"

# --- edit, scroll the buffer to the bottom, close --------------------------------
e2e_tap_text "Edit"
e2e_wait_text "Insert headline" 15
sleep 0.8
for _ in 1 2 3 4 5 6 7 8 9 10 11 12; do
    adb_e shell input swipe $W 1500 $W 450 60
    sleep 0.25
done
e2e_screenshot 02-editor-scrolled
e2e_tap_text "Close"
e2e_wait_text "DEEPMARKER omega" 15
absent "TOPMARKER alpha"
e2e_screenshot 03-view-after-editor-scroll

# --- view scrolled to the marker, editor opened and closed without moving --------
scroll_up_until "TOPMARKER alpha" 24 || {
    echo "e2e: could not scroll view back to the top" >&2
    exit 1
}
absent "DEEPMARKER omega"
scroll_until "DEEPMARKER omega" 24 || {
    echo "e2e: could not scroll view to DEEPMARKER" >&2
    exit 1
}
absent "TOPMARKER alpha"
e2e_screenshot 04-view-scrolled
e2e_tap_text "Edit"
e2e_wait_text "Insert headline" 15
# Let the restored scroll land before we close.
sleep 1.5
e2e_screenshot 05-editor-restored
e2e_tap_text "Close"
e2e_wait_text "DEEPMARKER omega" 15
absent "TOPMARKER alpha"
e2e_screenshot 06-view-after-round-trip

echo "notes edit-view-scroll: OK"
