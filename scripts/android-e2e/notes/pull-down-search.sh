#!/usr/bin/env bash
# notes pull-down-search — the note-switcher gesture:
#   1. open a note from the files list
#   2. overscroll-pull at the top of the note → note-search overlay opens
#      (with a search-pill affordance visible mid-pull)
#   3. type a fragment → results filter; tap a different note → it opens
#   4. pull again → the just-opened note is the top (most-recent) result
#   5. back closes the overlay and returns to the note
# A screenrecord video of the whole flow lands in $E2E_OUT for the
# smoothness check; screenshots feed the optional --vision pass.
#
# The scenario is read-only against the vault (opening notes only records a
# local recency pref), and sync is disabled entirely via the opt-out marker
# (e2e_disable_app_sync), so nothing is bootstrap-pushed to the real DB.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
# Read-only against the vault, but the app must never bootstrap-push or sync
# while under test: disable sync before the first launch.
e2e_disable_app_sync "$PKG"
W=540   # screen center x (1080x2340 AVD)

# Relative paths of every synced note on the device (debug build → run-as).
device_notes() {
    adb_e shell "run-as $PKG find files/notes -type f -name '*.org'" 2>/dev/null |
        tr -d '\r' | sed 's|^files/notes/||' | grep -v '\.conflict\.' | sort -u
}

# First visible note row from a uiautomator dump (note rows carry
# "path · date" as their supporting text): prints "path x y" for the first
# one, or nothing if no note row is visible. Finding + tapping share one dump
# so the row can't re-sort (recency) between the two steps.
first_visible_note() {
    e2e_dump | python3 -c '
import re, sys
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    t = re.search(r"text=\"([^\"]*)\"", node.group(0))
    if not t or " · " not in t.group(1):
        continue
    if not t.group(1).split(" · ")[0].endswith(".org"):
        continue
    b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
    if b:
        x1, y1, x2, y2 = map(int, b.groups())
        print(t.group(1).split(" · ")[0], (x1 + x2) // 2, (y1 + y2) // 2)
        break
'
}

# Tap the first folder row (supporting text "N notes") — used to descend into
# folders until a note row is visible.
tap_first_folder() {
    local center
    center=$(e2e_dump | python3 -c '
import re, sys
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    t = re.search(r"text=\"([^\"]*)\"", node.group(0))
    if t and re.fullmatch(r"\d+ notes?", t.group(1)):
        b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2); break
') || return 1
    [ -n "$center" ] || return 1
    adb_e shell input tap $center
}

e2e_launch "$PKG"

# API 33+ runtime notification permission (agenda reminders) pops a system
# dialog over the app on first launch — pre-grant so it never interferes.
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# Let the files list settle: the disk reload + async DataStore prefs (recency
# sort) both land after first composition and re-sort the rows — tapping a
# row found in an earlier dump can hit whatever re-sorted into its place.
e2e_wait_text "New note" 60
sleep 2

# --- bootstrap: wait until the sync engine has laid down >= 2 notes ---------
echo "e2e: waiting for CouchDB bootstrap (first run downloads the DB)…"
deadline=$(( $(date +%s) + 300 ))
while :; do
    mapfile -t ALL_NOTES < <(device_notes)
    [ "${#ALL_NOTES[@]}" -ge 2 ] && break
    if [ "$(date +%s)" -ge "$deadline" ]; then
        echo "e2e: fewer than 2 notes on device after 300s (got ${#ALL_NOTES[@]})" >&2
        exit 1
    fi
    sleep 5
done

# Record the gesture flow for the smoothness/lag check (started after
# bootstrap so the 45s cap covers the interaction, not the first-run sync).
adb_e shell screenrecord --time-limit 45 /sdcard/e2e-pullsearch.mp4 &
REC_PID=$!

# --- files screen: pull down → same search affordance + search opens ------
adb_e shell input swipe $W 700 $W 1900 1600 &
sleep 0.8
e2e_screenshot 00-files-pull-pill
wait $! 2>/dev/null || true
e2e_wait_text "Search notes" 15 || e2e_wait_text "Close search" 5
e2e_screenshot 00b-files-search-open
e2e_tap_text "Close search"
sleep 1
e2e_wait_text "New note" 15   # back on the files list

# --- open note A (first visible note; descend folders if the root has none) --
A=""
for _ in 1 2 3 4; do
    found=$(first_visible_note)
    if [ -n "$found" ]; then
        read -r A AX AY <<<"$found"
        break
    fi
    tap_first_folder || break
    sleep 1
done
if [ -z "$A" ]; then
    echo "e2e: no note row visible in the files list" >&2
    e2e_dump > "$E2E_OUT/fail-files-list.xml" || true
    exit 1
fi
echo "e2e: opening note A: $A"
adb_e shell input tap "$AX" "$AY"
e2e_wait_text "Back" 30   # document screen toolbar
e2e_screenshot 01-note-a

# --- pull down at the top → overlay ------------------------------------------
# Slow drag so the mid-pull affordance (search pill) is captured on screen.
adb_e shell input swipe $W 700 $W 1900 1600 &
sleep 0.8
e2e_screenshot 02-pull-indicator
wait $! 2>/dev/null || true
e2e_wait_text "Search notes" 15 || e2e_wait_text "Close search" 5
e2e_screenshot 03-overlay-open
e2e_assert_text "Close search"

# --- pick note B (distinct basename, typeable fragment) -----------------------
B=""
for cand in "${ALL_NOTES[@]}"; do
    base=$(basename "$cand" .org)
    frag=$(printf '%s' "$base" | grep -oE '[A-Za-z0-9]{3,}' | head -1 | tr 'A-Z' 'a-z')
    [ -n "$frag" ] && [ "$base" != "$(basename "$A" .org)" ] && { B="$cand"; break; }
done
[ -n "$B" ] || { echo "e2e: no second note with a typeable name found" >&2; exit 1; }
FRAG=$(basename "$B" .org | grep -oE '[A-Za-z0-9]{3,}' | head -1 | tr 'A-Z' 'a-z')
echo "e2e: searching for note B: $B (query: $FRAG)"

adb_e shell input text "$FRAG"
sleep 1
e2e_wait_text "$B" 15
e2e_dump > "$E2E_OUT/step-overlay-results.xml" || true
e2e_screenshot 04-results
# Find + tap B's row from a single dump (same anti-race rule as note A).
B_CENTER=$(e2e_dump | E2E_TARGET="$B" python3 -c '
import os, re, sys
xml = sys.stdin.read()
target = os.environ["E2E_TARGET"]
for node in re.finditer(r"<node [^>]*>", xml):
    t = re.search(r"text=\"([^\"]*)\"", node.group(0))
    if t and target in t.group(1):
        b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
sys.exit(f"result row not found: {target}")
') || { rc=$?; echo "e2e: B row vanished between wait and tap" >&2; exit $rc; }
echo "$B_CENTER" | { read -r BX BY; adb_e shell input tap "$BX" "$BY"; }

# --- note B opens -------------------------------------------------------------
e2e_wait_text "Back" 30
sleep 1
if e2e_text_on_screen "Search notes"; then
    echo "e2e: overlay still open after tapping result" >&2; exit 1
fi
e2e_screenshot 05-note-b

# --- pull again: B must now be the top (most-recent) result -------------------
adb_e shell input swipe $W 700 $W 1900 400
e2e_wait_text "Search notes" 15 || e2e_wait_text "Close search" 5
sleep 1.5
first=$(first_visible_note); FIRST=${first%% *}
e2e_dump > "$E2E_OUT/step-recency.xml" || true
e2e_screenshot 06-recency-top
if [ "$FIRST" != "$B" ]; then
    echo "e2e: expected $B as top result after opening it, got: $FIRST" >&2; exit 1
fi

# --- back dismisses the IME but keeps the overlay; the arrow closes it ----
adb_e shell input keyevent KEYCODE_BACK
sleep 1.5
if ! e2e_text_on_screen "Search notes"; then
    echo "e2e: note: back closed IME and overlay together (wanted IME only)" >&2
fi
e2e_tap_text "Close search"
sleep 1
if e2e_text_on_screen "Search notes"; then
    echo "e2e: close arrow did not dismiss the overlay" >&2
    e2e_dump > "$E2E_OUT/fail-after-close.xml" || true
    e2e_screenshot fail-after-close
    exit 1
fi
e2e_assert_text "Back"
e2e_screenshot 07-back-to-note

# --- wrap up: fetch the video --------------------------------------------------
kill $REC_PID 2>/dev/null || true
sleep 1
adb_e pull /sdcard/e2e-pullsearch.mp4 "$E2E_OUT/e2e-pullsearch.mp4" >/dev/null
adb_e shell rm -f /sdcard/e2e-pullsearch.mp4

echo "notes pull-down-search: OK"
