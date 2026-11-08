#!/usr/bin/env bash
# notes checkbox-instant-save — a view-mode checkbox tap is on disk before
# Edit can open. Seeds a one-checkbox note, taps the box, and opens the
# editor with no pause. The editor (which re-reads the file) and the file
# itself must already show [X]. The old bug was a 3s coalesce, so the whole
# tap → editor-shows-[X] round trip has to finish well under that.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
# Seed notes must stay local: disable sync before the first launch.
e2e_disable_app_sync "$PKG"
NAME=zzcheckinstant
MARKER="walk one marker"

seed_note() {
    local tmp b64
    tmp=$(mktemp)
    printf '* Check\n- [ ] %s\n' "$MARKER" > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NAME}.org'"
}

# Tap the checkbox bullet ("- [ ] "), which is its own text node. Match on
# the substring so the trailing space the renderer appends does not matter.
tap_checkbox_off() {
    local center
    center=$(e2e_dump | python3 -c '
import re, sys
xml = sys.stdin.read()
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    if not tm or "[ ]" not in tm.group(1):
        continue
    bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not bm:
        continue
    x1, y1, x2, y2 = map(int, bm.groups())
    print((x1 + x2) // 2, (y1 + y2) // 2)
    sys.exit(0)
sys.exit("unchecked checkbox node not found")
')
    adb_e shell input tap $center
}

note_on_disk() {
    adb_e shell "run-as $PKG cat files/notes/${NAME}.org"
}

# Local file only: the sync opt-out marker (SyncOptOut) keeps the seeded
# note from ever being pushed to the real CouchDB notes database.
e2e_disable_app_sync "$PKG"

# Drop any restored editor task from a previous run. monkey brings the
# existing task forward, which would skip the notes list.
adb_e shell am force-stop "$PKG"
e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
e2e_wait_text "New note" 60

seed_note
adb_e shell am force-stop "$PKG"
e2e_launch "$PKG"
e2e_wait_text "New note" 30
sleep 1

e2e_tap_text "Search"
e2e_wait_text "Search notes" 15
sleep 0.5
adb_e shell input text "$NAME"
e2e_wait_text "$NAME" 15
e2e_tap_text "$NAME"
e2e_wait_text "$MARKER" 20
e2e_screenshot 01-view-unchecked

# Tap the box. The old bug left the pre-tap file in place for 3s, so the
# write has to land within 1.5s — and Edit, opened as soon as that write is
# visible, must show [X] because it re-reads the file.
tap_checkbox_off
start_ms=$(date +%s%3N)
disk_ms=""
for _ in $(seq 1 15); do
    if note_on_disk | grep -q '\[X\]'; then
        disk_ms=$(($(date +%s%3N) - start_ms))
        break
    fi
    sleep 0.1
done
echo "e2e: on-disk [X] ${disk_ms:-timeout}ms after the tap"
if [ -z "$disk_ms" ] || [ "$disk_ms" -gt 1500 ]; then
    echo "e2e: checkbox save was not instant (${disk_ms:-timeout}, budget 1500ms)" >&2
    note_on_disk >&2 || true
    exit 1
fi
# Stay in view mode long enough for a snackbar to appear. Checkbox toggles
# must not post "Saved".
sleep 0.8
if e2e_text_on_screen "Saved"; then
    echo "e2e: checkbox toggle showed a Saved toast" >&2
    e2e_dump > "$E2E_OUT/fail-toast.xml" || true
    exit 1
fi
e2e_screenshot 02-view-checked-no-toast
e2e_tap_text "Edit"
e2e_wait_text "Insert headline" 15
e2e_wait_text "[X]" 10
e2e_wait_text "$MARKER" 10
e2e_screenshot 03-editor-checked

disk=$(note_on_disk)
printf '%s\n' "$disk"
case "$disk" in
    *"[X]"*"$MARKER"*) ;;
    *)
        echo "e2e: on-disk note does not contain the toggled checkbox" >&2
        exit 1
        ;;
esac
# The editor re-read the file. A stale load would still show the open box.
if e2e_text_on_screen "[ ]"; then
    echo "e2e: editor still shows an unchecked box" >&2
    e2e_dump > "$E2E_OUT/fail-unchecked.xml" || true
    exit 1
fi

echo "notes checkbox-instant-save: OK"
