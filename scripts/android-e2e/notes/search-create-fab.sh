#!/usr/bin/env bash
# notes search-create-fab — the create-from-search FAB on the notes home:
#   1. search with ZERO results → FAB visible (candidate filename derived
#      from the query, circular, white plus, bottom-right above the IME,
#      outside the results list); tapping it creates the note through the
#      normal create path and opens it in the editor (empty on disk)
#   2. search with SOME results but no exact filename match → FAB visible
#   3. a note whose filename equals the candidate verbatim → FAB NOT shown
#
# Sync is disabled via the e2e_no_sync opt-out marker (e2e_disable_app_sync)
# BEFORE the first launch, so notes seeded/created here stay on the emulator
# and can never reach the production CouchDB database (see
# apps/android/notes/$home_repo/apps/android/learnings/e2e-seeded-daily-note-clobbered-prod.md).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"
W=540   # screen center x (1080x2340 AVD)

PARTIAL=casey-clarke.org   # matches query "casey", filename != candidate
EXACT=casey.org            # filename == candidate for query "casey"
NEW=zzquiz.org               # candidate for query "zzquiz" (no matches)

# Top edge of the IME window from dumpsys ("", if not reported this boot).
ime_top() {
    adb_e shell dumpsys window 2>/dev/null |
        grep -m1 -oE 'type=ime frame=\[0,[0-9]+\]' |
        sed -E 's/.*frame=\[0,([0-9]+)\]/\1/' | tr -d '\r'
}

# Assert the create FAB is right-aligned and above the IME. Skips the
# IME-leg (with a warning) when dumpsys gives no ime frame.
assert_fab_geometry() {
    local x1 y1 x2 y2 ime
    read -r x1 y1 x2 y2 <<< "$(e2e_node_bounds "Create note")"
    if [ "$x1" -lt 700 ]; then
        echo "e2e: FAIL — create FAB not right-aligned (x1=$x1)" >&2
        return 1
    fi
    ime="$(ime_top)"
    if [ -z "$ime" ]; then
        echo "e2e: WARN — no ime frame in dumpsys; skipping above-keyboard check" >&2
        return 0
    fi
    if [ "$y2" -gt "$ime" ]; then
        echo "e2e: FAIL — create FAB bottom y=$y2 is under the IME (top=$ime)" >&2
        return 1
    fi
}

write_note() { # RELATIVE_PATH CONTENTS  (same seeding idiom as daily-note-shortcut)
    local rel="$1" contents="$2" tmp b64
    tmp=$(mktemp)
    printf '%s' "$contents" > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG sh -c 'mkdir -p files/notes && echo $b64 | base64 -d > files/notes/${rel}'"
}

open_search() {
    e2e_tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 2   # let the focus/IME settle before input text
}

adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
# Idempotent re-runs: remove notes a previous run created.
adb_e shell "run-as $PKG rm -f files/notes/$NEW files/notes/$PARTIAL files/notes/$EXACT" >/dev/null 2>&1 || true
write_note "$PARTIAL" "#+title: Casey clarke
* E2E-PARTIAL-MARKER
"

e2e_launch "$PKG"

# API 33+ runtime notification permission (agenda reminders) pops a system
# dialog over the app on first launch — pre-grant so it never interferes.
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

e2e_wait_text "New note" 60
sleep 2

# --- state 1: zero results → FAB visible → tap creates + opens -------------
open_search
if e2e_text_on_screen "Create note"; then
    echo "e2e: FAIL — create FAB visible with an empty query" >&2
    e2e_dump > "$E2E_OUT/fail-empty-query.xml" || true
    exit 1
fi

adb_e shell input text "zzquiz"
sleep 2   # settle: uiautomator idle-wait fails while the IME animates/cursor blinks
e2e_assert_text "No notes match"          # zero-results empty state
e2e_assert_text "Create note"             # FAB present despite zero results
assert_fab_geometry
e2e_screenshot 01-empty-results-fab

e2e_tap_text "Create note"
e2e_wait_text "$NEW" 30                   # editor opens with the note's title
e2e_screenshot 02-editor-opened
# The note must exist on disk, created empty, through the app's create path.
BODY=$(adb_e shell "run-as $PKG cat files/notes/$NEW" | tr -d '\r')
if [ -n "$BODY" ]; then
    echo "e2e: FAIL — created note is not empty: '$BODY'" >&2
    exit 1
fi

# Back to the home list via explicit affordances (the IME is up in the
# editor, so back presses would only close the keyboard). onCreateAndEdit
# stacks document → editor, so closing the editor lands on the new note's
# document view; its Back gets home.
e2e_tap_text "Close"
e2e_wait_text "zzquiz.org" 15
e2e_tap_text "Back"
e2e_wait_text "New note" 30
sleep 2

# --- state 2: some results, no exact filename match → FAB visible ----------
open_search
adb_e shell input text "casey"
sleep 2   # settle: uiautomator idle-wait fails while the IME animates/cursor blinks
e2e_wait_text "$PARTIAL" 15               # a result row is on screen
e2e_assert_text "Create note"             # candidate casey.org not taken
assert_fab_geometry
e2e_screenshot 03-partial-results-fab

# Leave search (close arrow — never count back presses with the IME up).
e2e_tap_text "Close search"
sleep 2   # settle: uiautomator idle-wait fails while the IME animates/cursor blinks

# --- state 3: exact filename match exists → FAB must NOT appear -------------
adb_e shell am force-stop "$PKG"
write_note "$EXACT" "#+title: Casey
* E2E-EXACT-MARKER
"
e2e_launch "$PKG"
e2e_wait_text "New note" 60
sleep 2
open_search
adb_e shell input text "casey"
sleep 2   # settle: uiautomator idle-wait fails while the IME animates/cursor blinks
e2e_wait_text "$EXACT" 15                 # both notes match the query
if e2e_text_on_screen "Create note"; then
    echo "e2e: FAIL — create FAB visible despite exact filename match ($EXACT)" >&2
    e2e_dump > "$E2E_OUT/fail-exact-match.xml" || true
    e2e_screenshot fail-exact-match
    exit 1
fi
e2e_screenshot 04-exact-match-no-fab

echo "notes search-create-fab: OK"
