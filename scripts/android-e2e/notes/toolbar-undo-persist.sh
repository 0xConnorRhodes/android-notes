#!/usr/bin/env bash
# notes toolbar-undo-persist — undo/redo changes must reach autosave.
#
# The old bug: undo()/redo() never called onChange, so an undo (or redo) as
# the LAST action before closing a note was silently lost — the host screen
# persisted only what had streamed through onChange, leaving the PRE-undo
# text on disk. This scenario types an edit, undoes it, and checks the file
# on disk directly (run-as cat) at each step, then reopens the note and
# verifies the editor shows the undone state.
#   scripts/bin/android-e2e notes toolbar-undo-persist
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
NOTE=zzundopersist
fail() {
    e2e_dump > "$E2E_OUT/fail-$1.xml" 2>/dev/null || true
    e2e_screenshot "fail-$1" >/dev/null 2>&1 || true
    echo "e2e: FAIL at $1: $2" >&2
    exit 1
}
settle() { sleep 0.8; }
buf() {
    e2e_dump | python3 -c '
import re, sys, html
xml = sys.stdin.read()
best = ""
for node in re.finditer(r"<node [^>]*>", xml):
    t = re.search(r" text=\"([^\"]*)\"", node.group(0))
    if t and len(t.group(1)) > len(best):
        best = t.group(1)
sys.stdout.write(html.unescape(best))
'
}
buf_has() { local i b; for i in $(seq 1 8); do b=$(buf) || return 1; if printf '%s' "$b" | grep -qF -- "$1"; then return 0; fi; sleep 0.4; done; echo "e2e: buffer missing: $1" >&2; return 1; }
buf_lacks() { local i b; for i in $(seq 1 8); do b=$(buf) || return 1; if printf '%s' "$b" | grep -qF -- "$1"; then sleep 0.4; else return 0; fi; done; echo "e2e: buffer should NOT contain: $1" >&2; return 1; }
buf_count_ge() { local i b n; for i in $(seq 1 8); do b=$(buf) || return 1; n=$(printf '%s' "$b" | grep -oF -- "$1" | wc -l); [ "$n" -ge "$2" ] && { echo "$n"; return 0; }; sleep 0.4; done; echo "e2e: buffer count $2 not reached for: $1" >&2; return 1; }
buf_matches() { local i b; for i in $(seq 1 8); do b=$(buf) || return 1; if printf '%s' "$b" | grep -qE -- "$1"; then return 0; fi; sleep 0.4; done; echo "e2e: buffer does not match: $1" >&2; return 1; }

screen_w() { adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | head -1 | cut -d x -f1; }
onscreen_desc_center() {
    local W; W=$(screen_w)
    e2e_dump | DESCS="$1" E2E_W="$W" python3 -c '
import os, re, sys
want, W = os.environ["DESCS"], int(os.environ["E2E_W"])
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    tag = node.group(0)
    m = re.search(r"content-desc=\"([^\"]*)\"", tag)
    if not m or m.group(1) != want: continue
    b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not b: continue
    x1, y1, x2, y2 = map(int, b.groups())
    if x1 >= 0 and x2 <= W and y2 > y1:
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
'
}
tap_desc() {
    local c="" i
    for i in $(seq 1 6); do
        c=$(onscreen_desc_center "$1") && break
        sleep 0.7
    done
    [ -n "$c" ] || fail "tap-desc" "node not reachable: $1"
    read -r x y <<< "$c"
    adb_e shell input tap "$x" "$y"
    settle
}
on_disk() { adb_e shell "run-as $PKG cat files/notes/${NOTE}.org" 2>/dev/null | tr -d '\r'; }
wait_disk_has() { # TEXT BUDGET_MS
    local start end
    start=$(date +%s%3N)
    while :; do
        if on_disk | grep -qF "$1"; then
            end=$(date +%s%3N)
            echo "e2e: on-disk $1 after $((end - start))ms"
            return 0
        fi
        now=$(date +%s%3N)
        [ $((now - start)) -ge "$2" ] && return 1
        sleep 0.1
    done
}
wait_disk_lacks() { # TEXT BUDGET_MS — wait until TEXT is gone from disk
    local start now
    start=$(date +%s%3N)
    while :; do
        if ! on_disk | grep -qF "$1"; then return 0; fi
        now=$(date +%s%3N)
        [ $((now - start)) -ge "$2" ] && return 1
        sleep 0.1
    done
}

open_editor() {
    adb_e shell am force-stop "$PKG"
    e2e_launch "$PKG"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    e2e_wait_text "New note" 60
    e2e_tap_text "$NOTE"   # direct home-list row tap (no typing — see note above)
    e2e_wait_text "undo persist seed" 20
    e2e_tap_text "Edit"
    e2e_wait_text "Undo" 20
    settle
    # Focus the field (taps near the field bottom → caret at the buffer end).
    b=$(e2e_dump | python3 -c '
import re, sys
xml = sys.stdin.read()
best = None; bestlen = 0
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    if "class=\"android.widget.EditText\"" not in tag: continue
    m = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not m: continue
    t = re.search(r" text=\"([^\"]*)\"", tag)
    l = len(t.group(1)) if t else 0
    if l >= bestlen: bestlen = l; best = m.groups()
if best: print(" ".join(best))
')
    read -r fx1 fy1 fx2 fy2 <<< "$b"
    adb_e shell input tap $(((fx1 + fx2) / 2)) $((fy2 - 40))
    sleep 0.4
    adb_e shell input keyevent 123   # MOVE_END
    sleep 0.3
}

# ---------------------------------------------------------------- setup
e2e_disable_app_sync "$PKG"
adb_e logcat -c 2>/dev/null || true

# Wipe scratch notes from earlier scenarios BEFORE seeding, so the home
# list's exact-match row tap can only hit this note.
adb_e shell "run-as $PKG mkdir -p files/notes"
adb_e shell "run-as $PKG sh -c 'cd files/notes && rm -f zz*.org'" 2>/dev/null || true
tmp=$(mktemp)
printf '* undo persist seed\nsecond line\n' > "$tmp"
b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
adb_e shell "run-as $PKG mkdir -p files/notes"
adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NOTE}.org'"

# --- Type → disk has the edit (plain autosave baseline).
open_editor
adb_e shell input text "TYPEDXX"
# Let the emulator's slow per-char injection fully settle before interacting:
# taps fired mid-delivery corrupt the buffer (replayed fragments, verified).
sleep 2.5
buf_has "TYPEDXX" || fail "type" "typed text missing from the editor"
wait_disk_has "TYPEDXX" 5000 || { on_disk >&2; fail "autosave" "typed edit never reached disk"; }

# --- Undo as the last action: disk must converge to the undone state.
# `input text` delivers per-char key events, so the undo stack may hold one
# entry per char — tap Undo until the marker is gone from the editor.
for _ in $(seq 1 10); do tap_desc "Undo"; buf_lacks "TYPEDXX" 2>/dev/null && break; done
buf_lacks "TYPEDXX" || fail "undo" "undo did not remove TYPEDXX from the editor"
wait_disk_lacks "TYPEDXX" 5000 || { on_disk >&2; fail "undo-persist" "UNDO did not reach disk (pre-fix behavior)"; }
e2e_screenshot 01-after-undo

# --- Close (flush) and reopen: editor must show the undone state.
adb_e shell input keyevent 4; settle   # editor → document
adb_e shell input keyevent 4; settle   # document → home
open_editor
buf_lacks "TYPEDXX" || fail "reopen" "reopened note still shows the undone edit"
e2e_screenshot 02-reopened-undone

# --- Redo is impossible across reopen (fresh stack) — redo persistence is
# proven in-session: type, undo, redo, close fast, disk must hold the REDONE text.
adb_e shell input text "REDOXX"
sleep 2.5
buf_has "REDOXX" || fail "type2" "REDOXX missing"
for _ in $(seq 1 10); do tap_desc "Undo"; buf_lacks "REDOXX" 2>/dev/null && break; done
buf_lacks "REDOXX" || fail "undo2" "undo did not remove REDOXX"
for _ in $(seq 1 10); do tap_desc "Redo"; buf_has "REDOXX" 2>/dev/null && break; done
buf_has "REDOXX" || fail "redo" "redo did not restore REDOXX"
wait_disk_has "REDOXX" 5000 || { on_disk >&2; fail "redo-persist" "REDO did not reach disk"; }
adb_e shell input keyevent 4; settle   # editor → document (flush)
adb_e shell input keyevent 4; settle   # → home
on_disk | grep -qF "REDOXX" || { on_disk >&2; fail "redo-flush" "redone text lost on close"; }
e2e_screenshot 03-redo-persisted

sleep 1
if adb_e logcat -d 2>/dev/null | grep -q "FATAL EXCEPTION"; then
    adb_e logcat -d | grep -A 30 "FATAL EXCEPTION" | head -60 >&2
    fail "logcat" "FATAL EXCEPTION in logcat"
fi

echo "e2e: toolbar-undo-persist PASSED"
