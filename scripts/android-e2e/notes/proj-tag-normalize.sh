#!/usr/bin/env bash
# notes proj-tag-normalize — a heading captured with the phone shorthand
# `* TODO proj <title>` is stored in canonical org form
# `* TODO <title> :proj:` on save (org/ProjTag.kt, applied in
# FileDataSource.write). The editor buffer is never rewritten while
# typing; closing the editor flushes through the write choke point and
# hands the normalized text back to the view, so this scenario needs no
# IME input at all: open the seeded raw note in the editor, close it,
# and both the on-disk file and the re-rendered view must show the
# tagged form with the raw prefix gone.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
# Seed notes must stay local: disable sync before the first launch.
e2e_disable_app_sync "$PKG"
NAME=zzprojtagnorm
TITLE="e2e test title"

seed_note() {
    local tmp b64
    tmp=$(mktemp)
    printf '* TODO proj %s\nseed body line\n' "$TITLE" > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NAME}.org'"
}

note_on_disk() {
    adb_e shell "run-as $PKG cat files/notes/${NAME}.org"
}

open_seeded_note() {
    adb_e shell am force-stop "$PKG"
    e2e_launch "$PKG"
    e2e_wait_text "New note" 60
    sleep 1
    e2e_tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 0.5
    adb_e shell input text "$NAME"
    e2e_wait_text "$NAME" 15
    e2e_tap_text "$NAME"
}

# Local file only: the sync opt-out marker (SyncOptOut) keeps the seeded
# note from ever being pushed to the real CouchDB notes database.
e2e_disable_app_sync "$PKG"

adb_e shell am force-stop "$PKG"
e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
e2e_wait_text "New note" 60

seed_note
open_seeded_note
# View mode renders the raw shorthand as typed: proj is a title word.
e2e_wait_text "proj $TITLE" 20
e2e_screenshot 01-view-raw

# Open the editor and close it without typing. The close flush writes
# through FileDataSource.write, which normalizes the heading, and the
# hand-back to the view carries the normalized text.
e2e_tap_text "Edit"
e2e_wait_text "Insert headline" 15
e2e_screenshot 02-editor-raw
e2e_tap_text "Close"

# The stored file must be canonical well within the flush + push window.
disk=""
for _ in $(seq 1 20); do
    disk=$(note_on_disk)
    case "$disk" in
        *":proj:"*) break ;;
    esac
    sleep 0.5
done
printf '%s\n' "$disk"
case "$disk" in
    *"* TODO $TITLE :proj:"*) ;;
    *)
        echo "e2e: on-disk heading is not '* TODO $TITLE :proj:'" >&2
        exit 1
        ;;
esac
case "$disk" in
    *"TODO proj"*|*"TODO PROJ"*)
        echo "e2e: on-disk note still carries the raw proj prefix" >&2
        exit 1
        ;;
esac

# The view the editor handed back to must render the normalized form:
# the title without the prefix word in front of it.
e2e_wait_text "$TITLE" 20
if e2e_text_on_screen "proj $TITLE"; then
    echo "e2e: view still renders the raw 'proj $TITLE' heading" >&2
    e2e_dump > "$E2E_OUT/fail-view-raw.xml" || true
    exit 1
fi
e2e_screenshot 03-view-normalized

# Reopen in the editor: it re-reads the file, so the raw stored text it
# shows must be the tagged form.
e2e_tap_text "Edit"
e2e_wait_text "Insert headline" 15
e2e_wait_text ":proj:" 10
if e2e_text_on_screen "TODO proj"; then
    echo "e2e: editor still shows the raw proj prefix" >&2
    e2e_dump > "$E2E_OUT/fail-editor-raw.xml" || true
    exit 1
fi
e2e_screenshot 04-editor-normalized

echo "notes proj-tag-normalize: OK"
