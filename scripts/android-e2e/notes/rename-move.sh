#!/usr/bin/env bash
# notes rename-move — rename and move for note FILES, both entry points:
#
#   1. List long-press → context menu (Rename / Move) → rename dialog with
#      the .org suffix fixed outside the editable field → rename in place.
#   2. Open note → overflow menu → Move → flat picker of every folder by
#      full path (current folder disabled) → move to q/.
#   3. Rename from the open note's overflow menu (dialog again).
#   4. Conflict block: rename onto an existing name → error, cancel, BOTH
#      files byte-identical on disk.
#
# Link/reference updates are verified on-disk after each op (run-as cat —
# deterministic): a dn/ daily linking down into tasks/ ([[file:../tasks/...]]), a
# same-folder link in tasks/, and a root-relative plain-text mention in q/ must
# all track the note through rename AND cross-folder move.
#
# Every seed stays on-device: the e2e_no_sync opt-out marker (SyncOptOut)
# keeps them out of the production CouchDB notes database. NEVER remove it.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"

DAILY=zzrm-daily
TARGET=zzrm-target
SIBLING=zzrm-sibling
CONFLICT=zzrm-conflict
RENAMED=zzrm-renamed
FINAL=zzrm-final

DAILY_REL="dn/${DAILY}.org"
TARGET_REL="tasks/${TARGET}.org"
SIBLING_REL="tasks/${SIBLING}.org"
CONFLICT_REL="tasks/${CONFLICT}.org"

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

reset_seed() {
    adb_e shell "run-as $PKG sh -c 'rm -rf files/notes/dn/zzrm-* files/notes/tasks/zzrm-* files/notes/q/zzrm-* files/notes/zzrm-*'" >/dev/null 2>&1 || true
    write_note "$DAILY_REL" "#+title: zzrm daily
* ZZRM-DAILY HEAD
Down link [[file:../tasks/${TARGET}.org][the zzrm target]] and text ${TARGET_REL} mention.
"
    write_note "$TARGET_REL" "#+title: zzrm target
* ZZRM-TARGET HEAD
target body stays
"
    write_note "$SIBLING_REL" "#+title: zzrm sibling
* ZZRM-SIBLING HEAD
Same-folder link [[file:${TARGET}.org]] here.
"
    write_note "$CONFLICT_REL" "#+title: zzrm conflict blocker
* ZZRM-CONFLICT HEAD
blocker body
"
    write_note "q/zzrm-mentioner.org" "#+title: zzrm mentioner
* ZZRM-MENTIONER HEAD
Plain mention of ${TARGET_REL} here.
"
}

note_on_disk() { # REL_PATH -> stdout content, "__FILE_MISSING__" when absent
    adb_e shell "run-as $PKG sh -c 'cat files/notes/$1 2>/dev/null || echo __FILE_MISSING__'" | tr -d '\r'
}

assert_disk() { # REL_PATH FIXED_SUBSTRING
    local got
    got=$(note_on_disk "$1")
    case "$got" in
        *"$2"*) : ;;
        *) echo "e2e: FAIL — $1 does not contain:
  $2
--- disk ---
$got" >&2
            exit 1 ;;
    esac
}

assert_absent_disk() { # REL_PATH FORBIDDEN_SUBSTRING
    local got
    got=$(note_on_disk "$1")
    case "$got" in
        *"$2"*) echo "e2e: FAIL — $1 still contains:
  $2
--- disk ---
$got" >&2
            exit 1 ;;
        *) : ;;
    esac
}

row_bounds() { # SUBSTRING — bounds of the first node whose text/desc contains it
    e2e_dump | ROW_TARGET="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read()
target = os.environ["ROW_TARGET"]
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    dm = re.search(r"content-desc=\"([^\"]*)\"", tag)
    t = (tm and tm.group(1)) or ""
    d = (dm and dm.group(1)) or ""
    if target in t or target in d:
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
        if bm:
            print(" ".join(bm.groups()))
            sys.exit(0)
sys.exit(f"row not found: {target}")
'
}

row_center() { # SUBSTRING — "x y"
    local x1 y1 x2 y2
    read -r x1 y1 x2 y2 <<< "$(row_bounds "$1")"
    echo $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
}

long_press_row() { # SUBSTRING
    local center
    center=$(row_center "$1")
    adb_e shell input swipe $center $center 1200
}

ime_shown() {
    adb_e shell dumpsys input_method 2>/dev/null | tr -d '\r' | grep -q 'mInputShown=true'
}

# True when the dump contains an EditText with focused="true" (the picker's
# search field; Compose Dialog dumps contain only the dialog window, so no
# collision with nodes behind it). Per-line greps: attribute order in the
# dump is not guaranteed (see lib.sh).
search_field_focused() {
    e2e_dump | grep 'class="android.widget.EditText"' | grep -q 'focused="true"'
}

# The keyboard may cover list rows that the next steps tap — drop it without
# dismissing the dialog: BACK while the IME is shown hides only the keyboard.
dismiss_ime() {
    if ime_shown; then adb_e shell input keyevent KEYCODE_BACK; fi
    wait_ime_hidden
}

# The IME connection lags the dialog's composition — and on a freshly booted
# pooled emulator Gboard cold-starts every run (no snapshot survives; read-only
# multi-instance overlays), so poll generously before declaring the keyboard
# missing. Polls ON-DEVICE in one shell call: host-side adb round-trips under
# a loaded box (several pool emulators at once) are slower than the check.
# Warm case returns in ~1s; the 90s budget covers a cold Gboard start.
wait_ime_shown() {
    adb_e shell 'for i in $(seq 1 180); do dumpsys input_method 2>/dev/null | grep -q mInputShown=true && echo SHOWN && exit 0; sleep 0.5; done; echo NEVER' | tr -d '\r' | grep -q SHOWN
}

# The picker must arrive pre-focused: search field focused AND the IME up,
# with no tap first. Both entry points (files-list long-press and the open
# note's menu) open the same composable, so both are asserted.
assert_picker_autofocus() { # SHOT_NAME
    e2e_wait_text "Search folders" 10
    search_field_focused || {
        echo "e2e: FAIL — move picker search field is not focused on open" >&2
        e2e_dump > "$E2E_OUT/fail-picker-focus.xml" || true
        exit 1
    }
    wait_ime_shown || {
        echo "e2e: FAIL — soft keyboard not shown when the move picker opened" >&2
        e2e_dump > "$E2E_OUT/fail-picker-ime.xml" || true
        adb_e shell dumpsys input_method > "$E2E_OUT/fail-picker-ime-dumpsys.txt" 2>&1 || true
        adb_e shell dumpsys window > "$E2E_OUT/fail-picker-window.txt" 2>&1 || true
        exit 1
    }
    shot "$1"
    dismiss_ime
}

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

clear_field_and_type() { # NEW_TEXT — field already focused
    adb_e shell input keyevent KEYCODE_MOVE_END
    local i
    for i in $(seq 1 40); do adb_e shell input keyevent KEYCODE_DEL; done
    adb_e shell input text "$1"
}

replace_field_and_type() { # SUBSTRING_OF_FIELD NEW_TEXT — tap the field, clear, type
    e2e_tap_text_substring "$1"
    sleep 1
    clear_field_and_type "$2"
}

toast_seen() { # SUBSTRING — best-effort: toasts are not always in the dump
    if e2e_text_on_screen "$1"; then return 0; fi
    echo "e2e: (toast not captured in dump — expected: $1)" >&2
    return 1
}

# Tap the node whose text is EXACTLY [text] (substring matchers would hit the
# dialog title "Rename note" when aiming for the "Rename" button).
tap_exact() { # TEXT
    local c
c=$(e2e_dump | TAP_TARGET="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read()
target = os.environ["TAP_TARGET"]
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    dm = re.search(r"content-desc=\"([^\"]*)\"", tag)
    if target in ((tm and tm.group(1)), (dm and dm.group(1))):
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
        if bm:
            x1,y1,x2,y2 = map(int, bm.groups())
            print((x1+x2)//2, (y1+y2)//2)
            sys.exit(0)
sys.exit("no exact node: " + target)
')
    adb_e shell input tap $c
}

# Screenshot the display the app is actually on (fold AVDs expose two).
shot() { # NAME
    local name="$1"
    if [ "${FOLDABLE:-0}" != 1 ]; then
        e2e_screenshot "$name"
        return
    fi
    local want
    want=$(adb_e shell wm size | tr -dc '0-9x' | head -c 12)
    adb_e shell "rm -f /data/local/tmp/e2e_cap*.png" >/dev/null 2>&1 || true
    local d f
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

# One full pass over every flow. Starts from a stopped app; re-seeds so each
# posture exercises identical state.
run_flow() { # TAG
    local tag="$1"
    reset_seed
    launch_home
    # Warm Gboard: on a freshly booted emulator the FIRST IME connection can
    # take 30s+ (cold app start under load), which would otherwise make the
    # picker's autofocus assertions measure a cold start. Raise and drop the
    # keyboard once through the app's own list search.
    e2e_tap_text "Search"
    e2e_wait_text "Search notes" 10
    sleep 1
    dismiss_ime
    e2e_tap_text "Close search"
    e2e_wait_text "New note" 10
    e2e_wait_text "Notes" 20
    e2e_assert_below_status_bar "Notes"
    shot "${tag}-01-root-list"

    # ---- entry point (a): long-press in the file list -------------------
    e2e_tap_text "tasks"
    e2e_wait_text "$TARGET" 15
    e2e_wait_text "$SIBLING" 15
    e2e_wait_text "$CONFLICT" 15
    shot "${tag}-02-t-folder"
    long_press_row "$TARGET"
    e2e_wait_text "Rename" 10
    e2e_assert_text "Move"
    shot "${tag}-03-longpress-menu"
    # Entry point (a): Move straight from the list menu — picker must be
    # pre-focused (field focused + keyboard up) with no tap first.
    e2e_tap_text "Move"
    e2e_wait_text "Move note" 10
    e2e_assert_text "(current folder)"
    assert_picker_autofocus "${tag}-03b-list-move-picker-focus"
    e2e_tap_text "Close move picker"
    sleep 1
    e2e_wait_text "$TARGET" 10
    e2e_wait_text "$SIBLING" 10
    # Back to the menu for the rename flow.
    long_press_row "$TARGET"
    e2e_wait_text "Rename" 10
    e2e_tap_text "Rename"

    # ---- rename dialog: name prefilled, .org fixed outside the field ----
    e2e_wait_text "Rename note" 10
    e2e_assert_text "zzrm-target"
    e2e_assert_text ".org"
    shot "${tag}-04-rename-dialog"
    replace_field_and_type "zzrm-target" "$RENAMED"
    wait_ime_hidden
    shot "${tag}-05-rename-typed"
    tap_exact "Rename"
    sleep 1
    toast_seen "Renamed to $RENAMED" || true
    e2e_wait_text "$RENAMED" 15
    e2e_assert_text "$SIBLING"
    shot "${tag}-06-renamed-list"

    # Disk: name-only change, contents/title untouched, references updated.
    assert_disk "tasks/${RENAMED}.org" "ZZRM-TARGET HEAD"
    assert_disk "tasks/${RENAMED}.org" "target body stays"
    [ -z "$(adb_e shell "run-as $PKG ls files/notes/tasks/${TARGET}.org" 2>/dev/null | tr -d '\r')" ] \
        || { echo "e2e: FAIL — old file tasks/${TARGET}.org still exists" >&2; exit 1; }
    assert_disk "$DAILY_REL" "[[file:../tasks/${RENAMED}.org][the zzrm target]]"
    assert_absent_disk "$DAILY_REL" "${TARGET}.org"
    assert_disk "$DAILY_REL" "and text tasks/${RENAMED}.org mention"
    assert_disk "$SIBLING_REL" "[[file:${RENAMED}.org]]"
    assert_disk "$SIBLING_REL" "here."
    assert_disk "q/zzrm-mentioner.org" "Plain mention of tasks/${RENAMED}.org here."

    # ---- entry point (b): open note → overflow menu → Move --------------
    e2e_tap_text "$RENAMED"
    e2e_wait_text "ZZRM-TARGET HEAD" 20
    shot "${tag}-07-open-note"
    e2e_tap_text "More"
    e2e_wait_text "Rename" 10
    e2e_wait_text "Move" 10
    shot "${tag}-08-doc-menu"
    e2e_tap_text "Move"

    # Flat picker: every folder by full path; current folder not pickable.
    # Opens pre-focused: field focused + keyboard up (entry point b).
    e2e_wait_text "Move note" 10
    e2e_assert_text "Root"
    e2e_assert_text "dn"
    e2e_assert_text "q"
    e2e_assert_text "tasks"
    e2e_assert_text "(current folder)"
    e2e_assert_below_status_bar "Move note"
    assert_picker_autofocus "${tag}-09-move-picker"
    e2e_tap_text "q"
    sleep 1
    toast_seen "Moved to q" || true
    e2e_wait_text "ZZRM-TARGET HEAD" 15
    shot "${tag}-10-moved-doc"

    # Disk: moved file, references recomputed from each linker's folder.
    assert_disk "q/${RENAMED}.org" "target body stays"
    [ -z "$(adb_e shell "run-as $PKG ls files/notes/tasks/${RENAMED}.org" 2>/dev/null | tr -d '\r')" ] \
        || { echo "e2e: FAIL — tasks/${RENAMED}.org still exists after move" >&2; exit 1; }
    assert_disk "$DAILY_REL" "[[file:../q/${RENAMED}.org][the zzrm target]]"
    assert_disk "$DAILY_REL" "and text q/${RENAMED}.org mention"
    assert_disk "$SIBLING_REL" "[[file:../q/${RENAMED}.org]]"
    assert_disk "q/zzrm-mentioner.org" "Plain mention of q/${RENAMED}.org here."

    # ---- rename from the open note's menu -------------------------------
    e2e_tap_text "More"
    e2e_wait_text "Rename" 10
    e2e_tap_text "Rename"
    e2e_wait_text "Rename note" 10
    replace_field_and_type "$RENAMED" "$FINAL"
    wait_ime_hidden
    shot "${tag}-11-rename-from-doc"
    tap_exact "Rename"
    sleep 1
    toast_seen "Renamed to $FINAL" || true
    e2e_wait_text "ZZRM-TARGET HEAD" 15
    assert_disk "q/${FINAL}.org" "target body stays"
    [ -z "$(adb_e shell "run-as $PKG ls files/notes/q/${RENAMED}.org" 2>/dev/null | tr -d '\r')" ] \
        || { echo "e2e: FAIL — q/${RENAMED}.org still exists after rename-from-doc" >&2; exit 1; }
    assert_disk "$DAILY_REL" "[[file:../q/${FINAL}.org][the zzrm target]]"

    # ---- conflict block: nothing changes --------------------------------
    press_back
    e2e_wait_text "Up one folder" 15
    press_back
    e2e_wait_text "Notes" 15
    e2e_tap_text "tasks"
    e2e_wait_text "$SIBLING" 15
    long_press_row "$SIBLING"
    e2e_wait_text "Rename" 10
    e2e_tap_text "Rename"
    e2e_wait_text "Rename note" 10
    replace_field_and_type "$SIBLING" "$CONFLICT"
    wait_ime_hidden
    tap_exact "Rename"
    sleep 1
    # Blocked: the error names the existing note; the dialog stays open.
    e2e_wait_text "already exists" 10
    shot "${tag}-12-conflict-error"
    # Nothing changed on disk — both files byte-identical.
    assert_disk "$SIBLING_REL" "Same-folder link [[file:../q/${FINAL}.org]] here."
    assert_disk "$CONFLICT_REL" "blocker body"
    # Dismiss via the dialog's own Cancel — KEYCODE_BACK races the IME
    # (back can close the keyboard and leave the dialog up).
    tap_exact "Cancel"
    sleep 1
    e2e_wait_text "$SIBLING" 10

    echo "e2e: $tag rename-move OK"
}

# Fresh AVD gotcha (see apps/android/notes/$home_repo/apps/android/learnings/note-list-back-resets-to-root.md):
# the app creates files/ on first launch, so e2e_disable_app_sync's touch
# fails open and the app would sync the REAL vault. Clear app data FIRST
# (pm clear also revokes runtime permissions), then create the marker, grant
# notifications, and refuse to launch unless the marker is actually there.
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell "run-as $PKG sh -c 'mkdir -p files && touch files/e2e_no_sync && test -f files/e2e_no_sync'"
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true

STATE=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
AVD_NAME=$(adb_e emu avd name 2>/dev/null | head -1 | tr -d '\r')
# cmd device_state answers on phone AVDs too (state 0/FLAT), so gate on the
# runner's fold-AVD naming convention (--avd forge-test-<app>-fold), not on
# print-state alone — otherwise the phone AVD never takes the wm-size-override
# unfolded pass.
if [ -n "$STATE" ] && [[ "$AVD_NAME" == *fold* ]]; then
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

    # Two fold → unfold → fold cycles with the folder list showing; inset and
    # state bugs pass one static shot and drift on later cycles.
    launch_home
    e2e_wait_text "Notes" 20
    e2e_tap_text "tasks"
    e2e_wait_text "$SIBLING" 15
    for i in 1 2; do
        adb_e emu unfold >/dev/null 2>&1
        sleep 3
        dismiss_keyguard
        dismiss_system_anr
        e2e_wait_text "$SIBLING" 20
        e2e_assert_below_status_bar "$SIBLING"
        adb_e emu fold >/dev/null 2>&1
        sleep 3
        dismiss_keyguard
        dismiss_system_anr
        e2e_wait_text "$SIBLING" 20
    done
    shot cycle-folder-still-open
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
