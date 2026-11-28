#!/usr/bin/env bash
# notes search-create-fab — create a note from search (option B design):
#   1. zero results -> a round "+" button inside the search field, at its
#      right end before the Clear (X) button, plus a Create note "<query>"
#      row under the "No notes match" text; tapping the BUTTON creates a
#      note named exactly <query>.org (empty, the existing new-note
#      content) in the notes root and opens it in the editor
#   2. partial matches only -> button visible; the results list is
#      unchanged (same rows, same order, no create row in the list)
#   3. exact filename match (query + .org) -> no button, no create row
#   4. zero results -> tapping the ROW creates + opens the note
#   5. query with a path separator -> no button, no create row
#   6. query with spaces (main page) -> file name hyphenates the spaces
#   7. same, from the search overlay opened from an open note -> the
#      overlay has the same button/row, creates the hyphenated file,
#      and opens it in the editor
#
# Sync is disabled via the e2e_no_sync opt-out marker (e2e_disable_app_sync)
# BEFORE the first launch, so notes seeded/created here stay on the emulator
# and can never reach the production CouchDB database (see
# apps/android/notes/$home_repo/apps/android/learnings/e2e-seeded-daily-note-clobbered-prod.md).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"

PARTIAL1=casey-lee.org     # matches query "casey", filename != candidate
PARTIAL2=casey-clarke.org  # same, seeded later so it sorts first (mtime)
EXACT=casey.org            # filename == candidate for query "casey"
NEW=zzquiz.org               # candidate for query "zzquiz" (no matches)
HYPH=zz-new-note.org         # candidate for query "zz new note" (spaces -> hyphens)
OVER=zz-overlay-note.org     # candidate for query "zz overlay note", created from an open note
ROWNEW=zzrow.org             # candidate for query "zzrow" (row scenario)

# Assert the "+" button sits inside the search field: small and round at
# the field's right end, BEFORE the Clear button, in the top bar band.
assert_button_geometry() {
    local bx1 by1 bx2 by2 cx1 cy1 cx2 cy2 w
    read -r bx1 by1 bx2 by2 <<< "$(e2e_node_bounds "Create note")"
    read -r cx1 cy1 cx2 cy2 <<< "$(e2e_node_bounds "Clear")"
    w=$((bx2 - bx1))
    if [ "$by2" -gt 400 ]; then
        echo "e2e: FAIL — create button not inside the search field (by2=$by2)" >&2; return 1
    fi
    if [ "$w" -lt 40 ] || [ "$w" -gt 150 ]; then
        echo "e2e: FAIL — create button size wrong (w=$w, bounds $bx1,$by1-$bx2,$by2)" >&2; return 1
    fi
    if [ "$bx2" -gt "$cx1" ]; then
        echo "e2e: FAIL — create button not before Clear (bx2=$bx2 cx1=$cx1)" >&2; return 1
    fi
}

write_note() { # RELATIVE_PATH CONTENTS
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

# Tap the no-results create row by its full text. The row text contains
# quotes (Create note "<query>"), which breaks lib.sh's regex node scan,
# so parse the dump as XML instead (see $home_repo/apps/android/learnings/e2e-popup-dumps...).
 tap_create_row() { # QUERY
    local center
    center=$(e2e_dump | E2E_Q="$1" python3 -c '
import os, re, sys
import xml.etree.ElementTree as ET
q = os.environ["E2E_Q"]
root = ET.fromstring(sys.stdin.read())
for node in root.iter("node"):
    t = node.get("text") or ""
    if t.startswith("Create note") and q in t:
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds") or "")
        x1, y1, x2, y2 = map(int, m.groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
else:
    sys.exit("create row not found")
') || return 1
    adb_e shell input tap $center
}

assert_note_empty_on_disk() { # FILENAME
    local body
    body=$(adb_e shell "run-as $PKG cat files/notes/$1" | tr -d '\r')
    if [ -n "$body" ]; then
        echo "e2e: FAIL — created note $1 is not empty: '$body'" >&2; exit 1
    fi
}

back_home_from_editor() { # TITLE_ON_EDITOR (the note's filename)
    e2e_tap_text "Close"
    e2e_wait_text "$1" 15
    e2e_tap_text "Back"
    sleep 2
    # Back lands on the home list with the search still open (its state
    # is saved on the back-stack entry); close it to reach the plain list.
    if e2e_text_on_screen "Close search"; then
        e2e_tap_text "Close search"
        sleep 2
    fi
    e2e_wait_text "New note" 30
    sleep 2
}

adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb_e shell "run-as $PKG rm -f files/notes/$NEW files/notes/$ROWNEW files/notes/$PARTIAL1 files/notes/$PARTIAL2 files/notes/$EXACT files/notes/$HYPH files/notes/$OVER" >/dev/null 2>&1 || true
write_note "$PARTIAL1" "#+title: Casey lee
* E2E-PARTIAL1-MARKER
"
sleep 1
write_note "$PARTIAL2" "#+title: Casey clarke
* E2E-PARTIAL2-MARKER
"

e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
e2e_wait_text "New note" 60
sleep 2

# --- state 1: zero results -> button in field + row; tap BUTTON ------------
open_search
if e2e_text_on_screen "Create note"; then
    echo "e2e: FAIL — create button visible with an empty query" >&2
    e2e_dump > "$E2E_OUT/fail-empty-query.xml" || true
    exit 1
fi
adb_e shell input text "zzquiz"
sleep 2
e2e_assert_text "No notes match"
e2e_assert_text 'Create note "zzquiz"'   # the no-results create row
e2e_assert_text "Create note"             # the in-field button
assert_button_geometry
e2e_screenshot 01-empty-results-button-and-row
e2e_assert_status_bar_legible "$E2E_OUT/01-empty-results-button-and-row.png" folded-search

e2e_tap_text "Create note"                # exact match = the button's desc
e2e_wait_text "$NEW" 30                   # editor opens on the new note
e2e_screenshot 02-editor-opened-from-button
assert_note_empty_on_disk "$NEW"
back_home_from_editor "$NEW"

# --- state 2: partial matches -> button visible, list unchanged -----------
open_search
adb_e shell input text "casey"
sleep 2
e2e_wait_text "$PARTIAL2" 15
read -r _ top2 _ _ <<< "$(e2e_node_bounds "casey-clarke")"
read -r _ top1 _ _ <<< "$(e2e_node_bounds "casey-lee")"
if [ "$top2" -ge "$top1" ]; then
    echo "e2e: FAIL — results order changed (clarke y=$top2, lee y=$top1)" >&2; exit 1
fi
if e2e_text_on_screen 'Create note "casey"'; then
    echo "e2e: FAIL — create row present in the results list" >&2; exit 1
fi
e2e_assert_text "Create note"             # button still offered
assert_button_geometry
e2e_screenshot 03-partial-results-button
e2e_tap_text "Close search"
sleep 2

# --- state 4: zero results -> tap the ROW ----------------------------------
open_search
adb_e shell input text "zzrow"
sleep 2
e2e_assert_text "No notes match"
e2e_assert_text 'Create note "zzrow"'
e2e_screenshot 04-no-results-row
tap_create_row "zzrow"
e2e_wait_text "$ROWNEW" 30
e2e_screenshot 05-editor-opened-from-row
assert_note_empty_on_disk "$ROWNEW"
back_home_from_editor "$ROWNEW"

# --- state 5: path separator in query -> nothing offered -------------------
open_search
adb_e shell input text "a"
adb_e shell input keyevent 76             # '/'
adb_e shell input text "b"
sleep 2
e2e_assert_text "No notes match"
if e2e_text_on_screen "Create note"; then
    echo "e2e: FAIL — create offered for a query with a path separator" >&2
    e2e_screenshot fail-separator-query
    exit 1
fi
e2e_screenshot 06-separator-query-no-create
e2e_tap_text "Close search"
sleep 2

# --- state 3: exact filename match -> no button, no row --------------------
adb_e shell am force-stop "$PKG"
write_note "$EXACT" "#+title: Casey
* E2E-EXACT-MARKER
"
e2e_launch "$PKG"
e2e_wait_text "New note" 60
sleep 2
open_search
adb_e shell input text "casey"
sleep 2
e2e_wait_text "$EXACT" 15
if e2e_text_on_screen "Create note"; then
    echo "e2e: FAIL — create offered despite exact filename match ($EXACT)" >&2
    e2e_dump > "$E2E_OUT/fail-exact-match.xml" || true
    e2e_screenshot fail-exact-match
    exit 1
fi
e2e_screenshot 07-exact-match-no-create
e2e_tap_text "Close search"
sleep 2

# --- spaces -> hyphens, main-page search ----------------------------------
open_search
adb_e shell input text "zz%snew%snote"
sleep 2
e2e_assert_text "No notes match"
e2e_assert_text 'Create note "zz new note"'
e2e_assert_text "Create note"
assert_button_geometry
e2e_screenshot 08-main-hyphen-button-and-row
e2e_tap_text "Create note"
e2e_wait_text "$HYPH" 30
e2e_screenshot 09-main-hyphen-editor-opened
assert_note_empty_on_disk "$HYPH"
if adb_e shell "run-as $PKG test -e 'files/notes/zz new note.org'" >/dev/null 2>&1; then
    echo "e2e: FAIL — spaced filename created instead of hyphenated" >&2; exit 1
fi
back_home_from_editor "$HYPH"

# --- create from search opened from an open note (overlay) -----------------
e2e_tap_text "casey-lee"
e2e_wait_text "Back" 30
sleep 2
adb_e shell input swipe 540 700 540 1900 1600 &
sleep 0.8
wait $! 2>/dev/null || true
e2e_wait_text "Search notes" 15 || e2e_wait_text "Close search" 5
e2e_screenshot 10-overlay-open-from-note
adb_e shell input text "zz%soverlay%snote"
sleep 2
e2e_assert_text "No notes match"
e2e_assert_text 'Create note "zz overlay note"'
e2e_assert_text "Create note"
assert_button_geometry
e2e_screenshot 11-overlay-hyphen-button-and-row
e2e_assert_status_bar_legible "$E2E_OUT/11-overlay-hyphen-button-and-row.png" overlay-search
e2e_tap_text "Create note"
e2e_wait_text "$OVER" 30
e2e_screenshot 12-overlay-hyphen-editor-opened
assert_note_empty_on_disk "$OVER"
if adb_e shell "run-as $PKG test -e 'files/notes/zz overlay note.org'" >/dev/null 2>&1; then
    echo "e2e: FAIL — spaced filename created from overlay" >&2; exit 1
fi

# --- second-posture leg (fold AVD only): core case in the other posture ------
# Probe by effect: `adb emu unfold` on a phone AVD changes no display size.
SZ_BEFORE=$(adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | head -1)
RESTORE=fold
adb_e emu unfold >/dev/null 2>&1 || true
sleep 3
SZ_AFTER=$(adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | head -1)
if [ "$SZ_AFTER" = "$SZ_BEFORE" ]; then
    # Already unfolded (the fold AVD boots unfolded): fold instead and
    # run the second leg in the folded posture, restoring after.
    RESTORE=unfold
    adb_e emu fold >/dev/null 2>&1 || true
    sleep 3
    SZ_AFTER=$(adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | head -1)
fi
if [ "$SZ_AFTER" != "$SZ_BEFORE" ]; then
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    adb_e shell "run-as $PKG rm -f files/notes/$NEW files/notes/$EXACT" >/dev/null 2>&1 || true
    e2e_launch "$PKG"
    e2e_wait_text "New note" 60
    sleep 2
    open_search
    adb_e shell input text "zzquiz"
    sleep 2
    e2e_assert_text "No notes match"
    e2e_assert_text 'Create note "zzquiz"'
    assert_button_geometry
    e2e_screenshot_matching_display 13-other-posture-button-and-row
    e2e_assert_status_bar_legible "$E2E_OUT/13-other-posture-button-and-row.png" other-posture-search
    e2e_tap_text "Create note"
    e2e_wait_text "$NEW" 30
    e2e_screenshot_matching_display 14-other-posture-editor-opened
    assert_note_empty_on_disk "$NEW"
    adb_e emu $RESTORE >/dev/null 2>&1 || true
    sleep 3
else
    echo "e2e: NOTE — non-fold AVD; second-posture leg skipped (run --device-class fold for it)"
fi

echo "notes search-create-fab: OK"
