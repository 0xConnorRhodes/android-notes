#!/usr/bin/env bash
# notes search-back-dismiss — one back closes search opened FROM A NOTE:
#
#   1. open a note, pull down -> note-search overlay, keyboard up.
#      ONE back: overlay gone AND keyboard gone, the note is on screen.
#   2. from the home list, open search, keyboard up.
#      ONE back: keyboard gone, search still open (unchanged behavior).
#      SECOND back: search gone, plain home list.
#
# The overlay (NoteSearchOverlay) only opens over a note; the home list's
# search is SyncedNotesScreen's inline search, a separate composable.
# Both postures on a fold AVD; on a phone AVD the second pass uses the
# unfolded wm size override (same pattern as back-nav).
#
# Sync stays off (e2e_no_sync) so the seeded notes never reach CouchDB.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"

prepare_local_vault() {
    adb_e shell pm clear "$PKG" >/dev/null
    adb_e shell "run-as $PKG sh -c 'mkdir -p files && touch files/e2e_no_sync && test -f files/e2e_no_sync'"
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
}

write_note() { # RELATIVE_PATH CONTENTS
    local rel="$1" contents="$2" tmp b64 dir
    tmp=$(mktemp)
    printf '%s' "$contents" > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    dir=$(dirname "$rel")
    adb_e shell "run-as $PKG mkdir -p 'files/notes/$dir'"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${rel}'"
}

ime_shown() {
    adb_e shell dumpsys input_method 2>/dev/null | tr -d '\r' | grep -q 'mInputShown=true'
}

# Polls run ON-DEVICE in one shell call: host-side adb round-trips are
# slow under load, and on a freshly booted pooled emulator Gboard
# cold-starts every run (rename-move's 90s budget is the precedent).
wait_ime_shown() {
    if adb_e shell 'for i in $(seq 1 180); do dumpsys input_method 2>/dev/null | grep -q mInputShown=true && echo SHOWN && exit 0; sleep 0.5; done; echo NEVER' | tr -d '\r' | grep -q SHOWN; then
        return 0
    fi
    echo "e2e: FAIL - IME never showed" >&2
    e2e_dump > "$E2E_OUT/fail-ime-never.xml" || true
    e2e_screenshot fail-ime-never || true
    exit 1
}

wait_ime_hidden() {
    if adb_e shell 'for i in $(seq 1 40); do dumpsys input_method 2>/dev/null | grep -q mInputShown=true || { echo HIDDEN; exit 0; }; sleep 0.5; done; echo STILL' | tr -d '\r' | grep -q HIDDEN; then
        return 0
    fi
    echo "e2e: FAIL - IME still up" >&2
    exit 1
}

assert_absent() { # TEXT
    if e2e_text_on_screen "$1"; then
        echo "e2e: FAIL - unexpected text on screen: $1" >&2
        e2e_dump > "$E2E_OUT/fail-present.xml" || true
        exit 1
    fi
}

launch_home() {
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG"
    e2e_wait_text "New note" 60
    sleep 2
}

run_flow() { # TAG
    local tag="$1"
    local W H
    read -r W H <<<"$(e2e_disp_size)"
    W=$((W / 2))
    launch_home

    # --- case 1: search opened from a note, ONE back closes both ---------
    e2e_tap_text "zzrootback"
    e2e_wait_text "E2E-ROOTBACK-DOC" 30
    # Pull down at the top of the note -> note-search overlay.
    adb_e shell input swipe "$W" 700 "$W" 1900 1600
    e2e_wait_text "Search notes" 15 || e2e_wait_text "Close search" 5
    wait_ime_shown
    e2e_screenshot "${tag}-01-overlay-open"
    adb_e shell input keyevent KEYCODE_BACK
    e2e_wait_gone "Search notes" 15
    e2e_wait_gone "Close search" 15
    wait_ime_hidden
    e2e_assert_text "E2E-ROOTBACK-DOC"   # the note, scroll/edit state intact
    e2e_screenshot "${tag}-02-one-back-to-note"
    echo "e2e: $tag case 1 OK (one back from note search -> note, no IME)"

    # --- back to the home list -------------------------------------------
    adb_e shell input keyevent KEYCODE_BACK
    e2e_wait_text "New note" 15

    # --- case 2: search opened from the home list, two backs as before ---
    e2e_tap_text "Search"
    e2e_wait_text "Search notes" 15
    wait_ime_shown
    e2e_screenshot "${tag}-03-home-search-open"
    adb_e shell input keyevent KEYCODE_BACK
    wait_ime_hidden                      # first back hides ONLY the keyboard
    sleep 1
    e2e_assert_text "Search notes"       # search still open
    assert_absent "New note"
    e2e_screenshot "${tag}-04-home-search-after-one-back"
    adb_e shell input keyevent KEYCODE_BACK
    e2e_wait_gone "Search notes" 15      # second back closes the search
    e2e_wait_text "New note" 15
    e2e_screenshot "${tag}-05-home-list"
    echo "e2e: $tag case 2 OK (home search keeps two-back behavior)"
}

prepare_local_vault
write_note "zzrootback.org" "#+title: Root Back
* E2E-ROOTBACK-DOC
"
write_note "zzotherback.org" "#+title: Other Back
* E2E-OTHERBACK-DOC
"

adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true

STATE=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
if [ -n "$STATE" ]; then
    adb_e emu unfold >/dev/null 2>&1 || true
    sleep 4
    run_flow unfolded
    adb_e emu fold >/dev/null 2>&1
    sleep 4
    FOLDED=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
    [ "$FOLDED" = "0" ] || { echo "e2e: FAIL - device did not fold (state=${FOLDED:-none})" >&2; exit 1; }
    run_flow folded
    adb_e emu unfold >/dev/null 2>&1 || true
else
    run_flow phone
    adb_e shell wm size 2076x2152 >/dev/null
    adb_e shell wm density 480 >/dev/null
    sleep 2
    run_flow unfolded
    adb_e shell wm size reset >/dev/null 2>&1 || true
    adb_e shell wm density reset >/dev/null 2>&1 || true
fi

echo "notes search-back-dismiss: OK"
