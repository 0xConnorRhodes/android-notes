#!/usr/bin/env bash
# notes daily-note-shortcut — tapping Daily Note while another note is on
# screen must open today's daily note, not resume the last viewed one.
#
# Reproduces the singleTask + filterEquals miss: launch via the Daily Note
# intent (the shortcut's ACTION_VIEW), open a decoy note, Home, fire the
# same Daily Note intent again. Pre-fix, AMS brought the task forward
# without onNewIntent and the decoy stayed up. Post-fix, CLEAR_TOP + a
# unique orgnotes://quick/daily data URI delivers the intent and the daily
# note replaces the decoy.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
# Seed notes must stay local: disable sync before the first launch.
e2e_disable_app_sync "$PKG"
DECOY=zzdecoy
DAILY_MARKER="E2E-DAILY-MARKER"
DECOY_MARKER="E2E-DECOY-MARKER"

# Device-local %y%m%d — DailyNote.pathFor uses LocalDate.now() in the
# emulator timezone, which `date` also uses.
STAMP=$(adb_e shell date +%y%m%d | tr -d '\r')
DAILY_PATH="dn/${STAMP}.org"

write_note() { # RELATIVE_PATH CONTENTS
    local rel="$1" contents="$2" tmp b64
    tmp=$(mktemp)
    printf '%s' "$contents" > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes/dn"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${rel}'"
}

launch_daily() {
    # Same identity + flags as QuickActions.shortcutIntent(ACTION_DAILY).
    adb_e shell am start -n "$PKG/.MainActivity" \
        -a android.intent.action.VIEW \
        -d "orgnotes://quick/daily" \
        --es notes.quick_action daily \
        --activity-clear-top \
        --activity-single-top >/dev/null
}

# Local files only: the sync opt-out marker (SyncOptOut) means the app never
# creates its sync engine, so seeded notes cannot reach the production
# CouchDB notes database even if connectivity comes back mid-scenario.
e2e_disable_app_sync "$PKG"
adb_e shell am force-stop "$PKG"

write_note "$DAILY_PATH" "#+title: E2E Daily
* ${DAILY_MARKER}
"
write_note "${DECOY}.org" "#+title: E2E Decoy
* ${DECOY_MARKER}
"

adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# --- cold start from the Daily Note shortcut --------------------------------
launch_daily
e2e_wait_text "$DAILY_MARKER" 60
e2e_assert_text "E2E Daily"
e2e_screenshot 01-cold-daily

# --- open a different note, leave the app in recents ------------------------
e2e_tap_text "Back"
e2e_wait_text "New note" 20
sleep 1
e2e_tap_text "Search"
e2e_wait_text "Search notes" 15
sleep 0.5
adb_e shell input text "$DECOY"
e2e_wait_text "$DECOY" 15
e2e_tap_text "$DECOY"
e2e_wait_text "$DECOY_MARKER" 20
e2e_screenshot 02-decoy-open

adb_e shell input keyevent KEYCODE_HOME
sleep 1

# --- warm Daily Note: must replace the decoy, not resume it -----------------
launch_daily
e2e_wait_text "$DAILY_MARKER" 30
e2e_assert_text "E2E Daily"
if e2e_text_on_screen "$DECOY_MARKER"; then
    echo "e2e: Daily Note shortcut left the last viewed note on screen" >&2
    e2e_dump > "$E2E_OUT/fail-still-decoy.xml" || true
    e2e_screenshot fail-still-decoy
    exit 1
fi
e2e_screenshot 03-warm-daily

echo "notes daily-note-shortcut: OK"
