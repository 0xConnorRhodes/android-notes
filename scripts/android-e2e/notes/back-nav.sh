#!/usr/bin/env bash
# notes back-nav — the note-list stack survives opening a note.
#
#   root note → back → root list
#   folder → note in that folder → back → that folder → back → root
#   folder → nested folder → note → back one list at a time to root
#   search at the root for a note that lives in a folder → back → the
#   search results, not the note's parent folder
#
# Both fold postures, then two fold/unfold cycles while a folder is
# open (the list must still be that folder). On a phone AVD (no
# posture) the second pass uses the unfolded wm size override.
#
# Sync stays off (e2e_no_sync) so the seeded notes never reach CouchDB.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"

# On a fresh AVD, `files/` does not exist until the app (or run-as mkdir)
# creates it, so e2e_disable_app_sync's `touch` fails open and the app
# syncs the real vault. Clear app data, then create the marker and refuse
# to launch unless it is actually there.
prepare_local_vault() {
    adb_e shell pm clear "$PKG" >/dev/null
    adb_e shell "run-as $PKG sh -c 'mkdir -p files && touch files/e2e_no_sync && test -f files/e2e_no_sync'"
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
}

FOLDER=zzbacknav
SUB=zzsub
INSIDE=zzinside
DEEP=zzdeep
ROOTNOTE=zzrootnav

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

assert_absent() { # TEXT
    if e2e_text_on_screen "$1"; then
        echo "e2e: FAIL — unexpected text on screen: $1" >&2
        e2e_dump > "$E2E_OUT/fail-present.xml" || true
        exit 1
    fi
}

ime_shown() {
    adb_e shell dumpsys input_method 2>/dev/null | tr -d '\r' | grep -q 'mInputShown=true'
}

# KEYCODE_BACK while the IME is up can dismiss the keyboard and the
# screen together. Wait until the IME is gone.
wait_ime_hidden() {
    local i
    for i in 1 2 3 4 5 6 7 8; do
        ime_shown || return 0
        sleep 0.5
    done
    echo "e2e: FAIL — IME still up; refusing to count KEYCODE_BACK" >&2
    exit 1
}

press_back() {
    wait_ime_hidden
    adb_e shell input keyevent KEYCODE_BACK
}

# Screenshot the display the app is actually on. Folded, plain screencap
# grabs a stale inner-display buffer.
shot() { # NAME
    local name="$1"
    if [ "${FOLDABLE:-0}" != 1 ]; then
        e2e_screenshot "$name"
        return
    fi
    local want f
    want=$(adb_e shell wm size | tr -dc '0-9x' | head -c 12)
    adb_e shell "rm -f /data/local/tmp/e2e_cap*.png" >/dev/null 2>&1 || true
    for d in $(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null \
        | grep -oE 'Display [0-9]+' | grep -oE '[0-9]+'); do
        adb_e shell screencap -d "$d" -p "/data/local/tmp/e2e_cap-$d.png" >/dev/null 2>&1 || true
    done
    for f in $(adb_e shell "ls /data/local/tmp/e2e_cap*.png 2>/dev/null" | tr -d '\r'); do
        adb_e pull "$f" "$E2E_OUT/$(basename "$f")" >/dev/null 2>&1 || true
    done
    python3 - "$E2E_OUT" "$want" "$name" <<'PY'
import os, struct, sys
out, want, name = sys.argv[1], sys.argv[2], sys.argv[3]
wx, wy = map(int, want.split("x"))
match = None
for fn in sorted(os.listdir(out)):
    if not (fn.startswith("e2e_cap-") and fn.endswith(".png")):
        continue
    p = os.path.join(out, fn)
    with open(p, "rb") as fh:
        head = fh.read(24)
    if not head.startswith(b"\x89PNG"):
        continue
    w, h = struct.unpack(">II", head[16:24])
    if (w, h) == (wx, wy):
        match = p
        break
if not match:
    sys.exit(f"no display screenshot matches {want}")
os.replace(match, os.path.join(out, name + ".png"))
PY
    adb_e shell "rm -f /data/local/tmp/e2e_cap*.png" >/dev/null 2>&1 || true
    [ -f "$E2E_OUT/$name.png" ]
}

dismiss_keyguard() {
    if adb_e shell dumpsys window 2>/dev/null | grep -q 'isKeyguardShowing=true'; then
        adb_e shell wm dismiss-keyguard >/dev/null 2>&1 || true
        sleep 1
    fi
}

# Fold AVDs often throw "System UI isn't responding" right after boot or a
# posture change. The dialog covers the app and every dump assertion fails.
dismiss_system_anr() {
    local i
    for i in 1 2 3 4 5 6; do
        if ! e2e_text_on_screen "isn't responding"; then
            return 0
        fi
        e2e_tap_text "Wait" || true
        sleep 2
    done
    echo "e2e: FAIL — System UI ANR dialog stayed up" >&2
    exit 1
}

launch_home() {
    local i
    for i in 1 2 3; do
        dismiss_keyguard
        dismiss_system_anr
        adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
        e2e_launch "$PKG"
        if e2e_wait_text "New note" 25; then
            dismiss_system_anr
            e2e_wait_text "New note" 10
            return 0
        fi
        dismiss_system_anr
    done
    echo "e2e: FAIL — notes home never appeared" >&2
    exit 1
}

# One full pass. Starts from a stopped app so each posture is the same
# sequence, not leftover navigation.
run_flow() { # TAG
    local tag="$1"
    launch_home
    e2e_wait_text "$ROOTNOTE" 20
    e2e_wait_text "$FOLDER" 20
    e2e_assert_below_status_bar "Notes"
    assert_absent "Up one folder"
    assert_absent "$INSIDE"
    shot "${tag}-01-root"

    # Note opened from the root list → back → root.
    e2e_tap_text "$ROOTNOTE"
    e2e_wait_text "E2E-ROOT-DOC" 20
    shot "${tag}-02-root-note"
    press_back
    e2e_wait_text "New note" 15
    e2e_wait_text "$ROOTNOTE" 15
    e2e_assert_text "$FOLDER"
    assert_absent "E2E-ROOT-DOC"
    assert_absent "Up one folder"
    shot "${tag}-03-back-to-root"

    # Folder → note → back → that folder → back → root.
    e2e_tap_text "$FOLDER"
    e2e_wait_text "Up one folder" 15
    e2e_wait_text "$INSIDE" 15
    e2e_wait_text "$SUB" 15
    assert_absent "$ROOTNOTE"
    e2e_assert_below_status_bar "$FOLDER"
    shot "${tag}-04-folder"
    e2e_tap_text "$INSIDE"
    e2e_wait_text "E2E-INSIDE-DOC" 20
    shot "${tag}-05-folder-note"
    press_back
    e2e_wait_text "Up one folder" 15
    e2e_wait_text "$INSIDE" 15
    e2e_assert_text "$SUB"
    assert_absent "E2E-INSIDE-DOC"
    assert_absent "$ROOTNOTE"
    shot "${tag}-06-back-to-folder"
    press_back
    e2e_wait_text "New note" 15
    e2e_wait_text "$ROOTNOTE" 15
    assert_absent "Up one folder"
    assert_absent "$INSIDE"
    shot "${tag}-07-back-to-root-from-folder"

    # Nested folder: each back pops one list.
    e2e_tap_text "$FOLDER"
    e2e_wait_text "$SUB" 15
    e2e_tap_text "$SUB"
    e2e_wait_text "Up one folder" 15
    e2e_wait_text "$DEEP" 15
    assert_absent "$INSIDE"
    shot "${tag}-08-subfolder"
    e2e_tap_text "$DEEP"
    e2e_wait_text "E2E-DEEP-DOC" 20
    press_back
    e2e_wait_text "$DEEP" 15
    e2e_assert_text "Up one folder"
    assert_absent "E2E-DEEP-DOC"
    shot "${tag}-09-back-to-subfolder"
    press_back
    e2e_wait_text "$INSIDE" 15
    e2e_assert_text "$SUB"
    assert_absent "$DEEP"
    press_back
    e2e_wait_text "$ROOTNOTE" 15
    assert_absent "Up one folder"
    shot "${tag}-10-back-to-root-from-nested"

    # Search at the root opens a note that lives in a folder. Back must
    # return to the search results, not into that folder.
    e2e_tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 2
    adb_e shell input text "zzins"
    e2e_wait_text "$INSIDE" 15
    shot "${tag}-11-search"
    e2e_tap_text "$INSIDE"
    e2e_wait_text "E2E-INSIDE-DOC" 20
    press_back
    e2e_wait_text "Close search" 15
    e2e_wait_text "$INSIDE" 15
    assert_absent "Up one folder"
    assert_absent "E2E-INSIDE-DOC"
    assert_absent "New note"
    shot "${tag}-12-back-to-search"
    e2e_tap_text "Close search"
    e2e_wait_text "New note" 15
    e2e_wait_text "$ROOTNOTE" 15
    echo "e2e: $tag back-nav OK"
}

prepare_local_vault
write_note "$FOLDER/$INSIDE.org" "#+title: Inside Doc
* E2E-INSIDE-DOC
"
write_note "$FOLDER/$SUB/$DEEP.org" "#+title: Deep Doc
* E2E-DEEP-DOC
"
write_note "${ROOTNOTE}.org" "#+title: Root Doc
* E2E-ROOT-DOC
"

adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true

STATE=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
if [ -n "$STATE" ]; then
    FOLDABLE=1
    adb_e emu unfold >/dev/null 2>&1 || true
    sleep 4
    dismiss_keyguard
    dismiss_system_anr
    run_flow unfolded
    adb_e emu fold >/dev/null 2>&1
    sleep 4
    dismiss_keyguard
    dismiss_system_anr
    FOLDED=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
    [ "$FOLDED" = "0" ] || { echo "e2e: FAIL — device did not fold (state=${FOLDED:-none})" >&2; exit 1; }
    run_flow folded

    # Two fold → unfold → fold cycles while the folder list is showing.
    # Inset and saveable-state bugs pass one static shot and drift later.
    launch_home
    e2e_wait_text "$FOLDER" 20
    e2e_tap_text "$FOLDER"
    e2e_wait_text "Up one folder" 15
    e2e_wait_text "$INSIDE" 15
    for i in 1 2; do
        adb_e emu unfold >/dev/null 2>&1
        sleep 3
        dismiss_keyguard
        dismiss_system_anr
        e2e_wait_text "Up one folder" 20
        e2e_wait_text "$INSIDE" 15
        assert_absent "E2E-INSIDE-DOC"
        adb_e emu fold >/dev/null 2>&1
        sleep 3
        dismiss_keyguard
        dismiss_system_anr
        e2e_wait_text "Up one folder" 20
        e2e_wait_text "$INSIDE" 15
        assert_absent "$ROOTNOTE"
    done
    shot cycle-folder-still-open
    press_back
    e2e_wait_text "$ROOTNOTE" 15
    assert_absent "Up one folder"
    shot cycle-back-to-root
    adb_e emu unfold >/dev/null 2>&1 || true
else
    FOLDABLE=0
    run_flow phone
    adb_e shell wm size 2076x2152 >/dev/null
    adb_e shell wm density 480 >/dev/null
    sleep 2
    run_flow unfolded
    adb_e shell wm size reset >/dev/null 2>&1 || true
    adb_e shell wm density reset >/dev/null 2>&1 || true
fi
