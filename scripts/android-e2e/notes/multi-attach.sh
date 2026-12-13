#!/usr/bin/env bash
# notes multi-attach - the editor's Attach image button opens the system
# photo picker in MULTI-select: pick two seeded images, confirm with
# Add (2), and both upload through the configured endpoint and land in
# the note as [[url]] links, one after the other, through the same path a single attach uses.
# A second leg reopens the picker and backs out: nothing new attaches.
#
# lib.sh runs scenarios under set -euo pipefail, so every command
# substitution that can legitimately come back empty (a uiautomator
# dump retrying, a grep counting zero links) is guarded with || true:
# an unguarded empty result would kill the scenario silently.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
NOTE=zzmultiattach
fail() { # NAME MSG
    e2e_dump > "$E2E_OUT/fail-$1.xml" 2>/dev/null || true
    e2e_screenshot "fail-$1" >/dev/null 2>&1 || true
    echo "e2e: FAIL at $1: $2" >&2
    exit 1
}

e2e_disable_app_sync "$PKG"
adb_e logcat -c 2>/dev/null || true

# --- local upload endpoint --------------------------------------------------
# Attach image is hidden until an upload endpoint + key are configured.
# A throwaway HTTP receiver on the host (port 15986, reached from the
# device through the adb reverse) answers every POST with a synthetic
# https image URL; the scenario enters it in Settings once.
ATTACH_PORT=15986
ATTACH_HIT_LIST="$E2E_OUT/attach-receiver-requests.txt"
: > "$ATTACH_HIT_LIST"

attach_receiver_up() {
    adb_e reverse "tcp:$ATTACH_PORT" "tcp:$ATTACH_PORT" >/dev/null
    python3 - "$ATTACH_PORT" "$ATTACH_HIT_LIST" <<'PY' &
import sys, threading
from http.server import BaseHTTPRequestHandler, HTTPServer
port, log = int(sys.argv[1]), sys.argv[2]
counter = {"n": 0}
lock = threading.Lock()

class H(BaseHTTPRequestHandler):
    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0))
        body = self.rfile.read(n) if n else b""
        with lock:
            counter["n"] += 1
            i = counter["n"]
        with open(log, "ab") as f:
            f.write(f"--- request {i} ({n} bytes) ---\n".encode())
        self.send_response(200)
        self.end_headers()
        self.wfile.write(f'"https://files.example.com/e2e-attach-{i}.png"'.encode())
    def log_message(self, *a):
        pass

HTTPServer(("127.0.0.1", port), H).serve_forever()
PY
    RECEIVER_PID=$!
}

attach_receiver_down() {
    adb_e reverse --remove "tcp:$ATTACH_PORT" >/dev/null 2>&1 || true
    [ -n "${RECEIVER_PID:-}" ] && kill "$RECEIVER_PID" 2>/dev/null || true
}
trap attach_receiver_down EXIT

ATTACH_DEVICE_URL="http://127.0.0.1:$ATTACH_PORT/upload"

configure_attach() {
    local i
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    for i in 1 2 3; do
        adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
        e2e_launch "$PKG"
        e2e_wait_text "New note" 40 && break
    done
    e2e_wait_text "New note" 10
    e2e_dismiss_cling || true
    e2e_tap_text "Menu"
    e2e_tap_text "Settings"
    e2e_wait_text "Sync is off" 10 || fail "config" "settings never opened"
    # The connection sections lead the Settings list; the section
    # header is stable across configured/not-configured states.
    # The connection sections lead the Settings list. The fields commit
    # on Done (ENTER); _e2e_type_field walks, types, and verifies.
    _e2e_type_field "Upload endpoint URL" "$ATTACH_DEVICE_URL"
    _e2e_type_field "Upload key" "e2e-attach-key"
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    sleep 1
}

# ---------------------------------------------------------------- helpers
notes_display() {
    adb_e shell dumpsys activity activities 2>/dev/null | tr -d '\r' | python3 -c '
import re, sys
for block in sys.stdin.read().split("Task{"):
    if "com.connor.notes" in block:
        m = re.search(r"displayId=(\d+)", block)
        if m: print(m.group(1)); break
'
}
picker_display() {
    adb_e shell dumpsys activity activities 2>/dev/null | tr -d '\r' | python3 -c '
import re, sys
for block in sys.stdin.read().split("Task{"):
    if "photopicker" in block:
        m = re.search(r"displayId=(\d+)", block)
        if m: print(m.group(1)); break
'
}
INP_D=0
onscreen_desc_center() {
    local W; W=$(adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | head -1 | cut -d x -f1)
    e2e_dump | E2E_D="$1" E2E_W="$W" python3 -c '
import os, re, sys
want, W = os.environ["E2E_D"], int(os.environ["E2E_W"])
q = chr(34)
needle = "content-desc=" + q + want + q
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    tag = node.group(0)
    if needle not in tag: continue
    seg = tag.split("bounds=", 1)[-1]
    nums = [int(x) for x in re.findall(r"\d+", seg)[:4]]
    if len(nums) < 4: continue
    x1, y1, x2, y2 = nums
    if x1 >= 0 and x2 <= W and y2 > y1: print((x1+x2)//2, (y1+y2)//2); break
'
}
# Scroll the horizontal toolbar until DESC is fully on screen and stable, tap it.
tap_toolbar() {
    local desc="$1" i c p="" y x
    INP_D=$(notes_display || true); INP_D=${INP_D:-0}
    for i in $(seq 1 30); do
        c=$(onscreen_desc_center "$desc" || true)
        if [ -n "$c" ]; then
            if [ "$c" = "$p" ]; then
                read -r x y <<< "$c"
                adb_e shell input -d "$INP_D" tap "$x" "$y"; sleep 2; return 0
            fi
            p="$c"; sleep 0.5; continue
        fi
        p=""
        y=""
        for d in Undo Bold Italic Code; do
            c=$(e2e_node_center "$d" 2>/dev/null || true); y=${c##* }
            [ -n "$y" ] && [ "$y" != "$c" ] && break
            y=""
        done
        [ -n "$y" ] || y=2100
        adb_e shell input -d "$INP_D" swipe 700 "$y" 200 "$y" 300 >/dev/null 2>&1 || true
        sleep 1
    done
    fail "toolbar-$desc" "toolbar button not reachable"
}
link_count() {
    adb_e shell "run-as $PKG cat files/notes/${NOTE}.org 2>/dev/null" \
        | { grep -oF '[[https://files.example.com/' || true; } | wc -l
}
wait_links() { # N — poll until the note on disk holds at least N image links
    local want="$1" i n
    for i in $(seq 1 60); do
        n=$(link_count)
        [ "$n" -ge "$want" ] && return 0
        sleep 2
    done
    e2e_dump > "$E2E_OUT/fail-links-$want.xml" 2>/dev/null || true
    e2e_screenshot "fail-links-$want" >/dev/null 2>&1 || true
    adb_e shell "run-as $PKG sh -c 'ls -la files/agent_send files/cache 2>/dev/null'" > "$E2E_OUT/fail-links-dirs.txt" 2>&1 || true
    fail "links-$want" "note holds $n image link(s), expected $want"
}

# ---------------------------------------------------------------- setup
seed_note() {
    local tmp b64 rc=1 i
    tmp=$(mktemp)
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'cd files/notes && rm -f zz*.org'" 2>/dev/null || true
    printf '* Multi attach test\n' > "$tmp"
    b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
    for i in 1 2 3 4 5; do
        if adb_e shell "run-as $PKG mkdir -p files/notes" \
           && adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NOTE}.org'"; then
            rc=0; break
        fi
        sleep 3
    done
    [ "$rc" = 0 ] || fail "seed" "seed_note failed"
}
seed_images() {
    # Two distinct images into the media store (newest first in picker).
    ffmpeg -v error -f lavfi -i color=c=red:s=480x360 -frames:v 1 "$E2E_OUT/ma-red.jpg" -y
    ffmpeg -v error -f lavfi -i color=c=blue:s=480x360 -frames:v 1 "$E2E_OUT/ma-blue.jpg" -y
    adb_e push "$E2E_OUT/ma-red.jpg" /sdcard/Pictures/ma-red.jpg >/dev/null
    adb_e push "$E2E_OUT/ma-blue.jpg" /sdcard/Pictures/ma-blue.jpg >/dev/null
    local i n=0
    for i in $(seq 1 15); do
        n="$(adb_e shell content query --uri content://media/external/images/media --projection _display_name 2>/dev/null | { grep -o 'ma-[a-z]*\.jpg' || true; } | sort -u | wc -l)"
        [ "$n" = 2 ] && break
        # The legacy MEDIA_SCANNER_SCAN_FILE broadcast inserts rows stuck
        # is_pending=1 on API 35 (invisible to the photo picker forever);
        # the content-provider scan_file call is the working scan path.
        for f in ma-red.jpg ma-blue.jpg; do
            adb_e shell content call --uri content://media/ --method scan_file \
                --arg "/sdcard/Pictures/$f" >/dev/null 2>&1 || true
        done
        sleep 2
    done
    [ "$n" = 2 ] || fail "mediastore" "media store never indexed both seeded images (saw $n)"
    for f in ma-red.jpg ma-blue.jpg; do
        adb_e shell content call --uri content://media/ --method scan_file \
            --arg "/sdcard/Pictures/$f" >/dev/null 2>&1 || true
    done
    sleep 1
}
open_editor() {
    adb_e shell am force-stop "$PKG" 2>/dev/null || true
    e2e_launch "$PKG"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    e2e_wait_text "New note" 60 || fail "home" "home screen never appeared"
    e2e_tap_text "Search" || fail "search" "Search not tappable"
    e2e_wait_text "Search notes" 15 || fail "search" "search overlay never opened"
    sleep 0.5
    INP_D=$(notes_display || true); INP_D=${INP_D:-0}
    adb_e shell input -d "$INP_D" text "$NOTE"
    sleep 2
    e2e_wait_text "$NOTE" 15 || fail "search" "seeded note never appeared in search"
    e2e_tap_text "$NOTE" || fail "open" "note row not tappable"
    e2e_wait_text "Multi attach test" 20 || fail "open" "document screen never appeared"
    sleep 1
    e2e_tap_text "Edit" || fail "edit" "Edit not tappable"
    e2e_wait_text "Insert headline" 20 || fail "edit" "editor toolbar never appeared"
    INP_D=$(notes_display || true); INP_D=${INP_D:-0}
    sleep 1
}

# Tap the first N selectable photo cells in the system photo picker,
# then the Add/Done confirm button (same technique as
# muse_assistant_proxy/reel-attach.sh, plus display targeting: on the
# fold AVD a bare input tap injects on display 0, which is not
# necessarily the display the picker is on).
cat > "$E2E_OUT/pick.py" <<'PY'
import os, re, sys
xml = sys.stdin.read()
want = int(os.environ["E2E_WANT"])
out = []
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    dm = re.search(r'content-desc="([^"]*)"', tag)
    desc = dm.group(1) if dm else ""
    if not (desc.startswith("Photo") or desc.startswith("Image")):
        continue
    bm = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
    if not bm: continue
    x1, y1, x2, y2 = map(int, bm.groups())
    if x2 - x1 < 40 or y2 - y1 < 40: continue
    out.append(((x1 + x2) // 2, (y1 + y2) // 2))
    if len(out) >= want: break
for x, y in out: print(x, y)
PY
cat > "$E2E_OUT/addtap.py" <<'PY'
import re, sys
xml = sys.stdin.read()
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r'text="([^"]*)"', tag)
    text = tm.group(1) if tm else ""
    if not (text.startswith("Add") or text == "Done"):
        continue
    bm = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
    if not bm:
        continue
    x1, y1, x2, y2 = map(int, bm.groups())
    print((x1 + x2) // 2, (y1 + y2) // 2)
    break
PY
pick_first_n() { # N
    local want="$1" picked=0 i centers="" pd c x y
    pd=$(picker_display || true); pd=${pd:-$INP_D}
    for i in $(seq 1 10); do
        centers="$(e2e_dump | tee "$E2E_OUT/picker-dump.xml" | E2E_WANT="$want" python3 "$E2E_OUT/pick.py" || true)"
        [ "$(printf '%s\n' "$centers" | grep -c '[0-9]' || true)" = "$want" ] && break
        sleep 2
    done
    [ -n "$centers" ] || fail "picker" "no photo cells found in picker"
    while read -r x y; do
        adb_e shell input -d "$pd" tap "$x" "$y" </dev/null
        picked=$((picked + 1))
        sleep 1
    done <<< "$centers"
    [ "$picked" = "$want" ] || fail "picker" "picked $picked of $want"
    e2e_dump > "$E2E_OUT/picker-after-taps.xml" 2>/dev/null || true
    e2e_screenshot picker-selected >/dev/null 2>&1 || true
    c=""
    for i in $(seq 1 10); do
        c="$(e2e_dump | python3 "$E2E_OUT/addtap.py" || true)"
        [ -n "$c" ] && break
        sleep 1
    done
    [ -n "$c" ] || fail "picker" "no Add/Done confirm in picker after selecting"
    read -r x y <<< "$c"; adb_e shell input -d "$pd" tap "$x" "$y"
}
open_picker() {
    tap_toolbar "Attach image"
    sleep 2.5
    if ! adb_e shell dumpsys activity activities 2>/dev/null | grep -qi "photopicker"; then
        fail "picker-open" "photo picker did not open"
    fi
    # The picker can open on the Albums tab (it remembers the last tab);
    # the grid of photo cells only exists on the Photos tab.
    e2e_tap_text "Photos" >/dev/null 2>&1 || true
    sleep 2
}

# ---------------------------------------------------------------- the pass
seed_note
seed_images
attach_receiver_up
configure_attach
open_editor

# Leg 1: pick two, both attach.
open_picker
e2e_screenshot 01-picker
pick_first_n 2
wait_links 2
# The batch finished: the uploading status must clear.
if e2e_text_on_screen "Uploading image"; then
    sleep 5
    e2e_text_on_screen "Uploading image" && fail "status" "uploading status never cleared"
fi
e2e_screenshot 02-two-attached
e2e_assert_status_bar_legible "$E2E_OUT/02-two-attached.png" "two-attached" || fail "statusbar" "status bar icons illegible"

# Leg 2: reopen the picker and back out; nothing new attaches.
open_picker
adb_e shell input -d "$INP_D" keyevent 4; sleep 2
sleep 3
[ "$(link_count)" = 2 ] || fail "cancel" "backing out of the picker changed the link count ($(link_count))"

echo "e2e: PASS, multi-attach (two picked images attached in one batch; picker cancel is a no-op)"
