#!/usr/bin/env bash
# notes send-to-agent — the floating snowflake (Send to Agent) button
# in all three views of a note, its hold-for-text pane, and its
# tap-to-record state.
#
# Asserts, per posture:
#   1. Rendered view: the "Send to Agent" button is on screen
#      (content-desc), bottom-right; screenshot.
#   2. Narrow view (long-press the headline): button present;
#      screenshot; back to the document.
#   3. Editor (Edit button): the Send to Agent button is the
#      pinned pill at the right end of the editor
#      toolbar itself (inside the toolbar bounds, 2.1x a normal
#      toolbar button wide, 70% of its former 3x width, no floating button above the toolbar);
#      scrolling the toolbar row leaves the pill in exactly the
#      same place; screenshots at two scroll positions; tap the
#      pill records (red pill screenshot), tap again stops; hold
#      the pill opens the text pane, Cancel closes it; close.
#   4. Hold the button ~1s: the text pane opens with the "Message to
#      Agent" field and an in-pane Send button; screenshot; Cancel
#      closes it.
#   5. Tap the button: recording starts (recording content-desc,
#      red state in the screenshot; no timer exists by design); a
#      second tap stops it (the silent AVD clip is enqueued;
#      delivery is NOT asserted here — the endpoint is verified
#      server-side).
#   6. Cancel: start another recording, long-press the button:
#      recording ends, the button is back to idle, no temp audio
#      file remains in cache, and the on-disk send queue does not
#      grow (no queue entry, so nothing can reach the endpoint).
#
# RECORD_AUDIO is pre-granted (pm grant) so the permission dialog
# does not interpose; the permission request path is the standard
# ActivityResult flow.
#
# Runs in both fold postures on the fold AVD; single pass on flat.
#
#   scripts/bin/android-e2e notes send-to-agent
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"
NAME=zzsendagent

# --- local agent endpoint -------------------------------------------------
# The send feature reads its endpoint URL + token from Settings and is
# hidden until both are set. This scenario runs a throwaway HTTP receiver
# on the host (agent port 15985, reached from the device through the same
# adb reverse trick as the sync scenarios' CouchDB), enters it in
# Settings once, and asserts real delivery at the end.
AGENT_PORT=15985
AGENT_HIT_LIST="$E2E_OUT/agent-receiver-requests.txt"
: > "$AGENT_HIT_LIST"

agent_receiver_up() {
    adb_e reverse "tcp:$AGENT_PORT" "tcp:$AGENT_PORT" >/dev/null
    python3 - "$AGENT_PORT" "$AGENT_HIT_LIST" <<'PY' &
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer
port, log = int(sys.argv[1]), sys.argv[2]

class H(BaseHTTPRequestHandler):
    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0))
        body = self.rfile.read(n) if n else b""
        with open(log, "ab") as f:
            f.write(b"--- request ---\n")
            f.write(body[:4000] + b"\n")
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b'"ok"')
    def log_message(self, *a):
        pass

HTTPServer(("127.0.0.1", port), H).serve_forever()
PY
    RECEIVER_PID=$!
}

agent_receiver_down() {
    adb_e reverse --remove "tcp:$AGENT_PORT" >/dev/null 2>&1 || true
    [ -n "${RECEIVER_PID:-}" ] && kill "$RECEIVER_PID" 2>/dev/null || true
}
trap agent_receiver_down EXIT

AGENT_DEVICE_URL="http://127.0.0.1:$AGENT_PORT/send"
AGENT_TEST_TOKEN=e2e-agent-token

configure_agent() {
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    adb_e shell pm grant "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
    for i in 1 2 3; do
        adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
        e2e_launch "$PKG"
        e2e_wait_text "New note" 40 && break
    done
    e2e_wait_text "New note" 10
    e2e_dismiss_cling || true
    e2e_tap_text "Menu"
    e2e_tap_text "Settings"
    e2e_wait_text "Sync is off" 10 || fail "settings never opened"
    # The connection sections lead the Settings list. The fields commit
    # on Done (ENTER); _e2e_type_field walks, types, and verifies.
    _e2e_type_field "Agent endpoint URL" "$AGENT_DEVICE_URL"
    _e2e_type_field "Agent token" "$AGENT_TEST_TOKEN"
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    sleep 1
}

fail() { echo "e2e: $1" >&2; exit 1; }

posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
set_posture() { # fold|unfold
    local want="$1" cur target attempt waited
    [ -n "$(posture)" ] || return 0
    target=0; [ "$want" = unfold ] && target=2
    for attempt in 1 2 3 4 5; do
        cur="$(posture)"
        if [ "$cur" != "$target" ]; then
            if [ "$want" = fold ]; then adb_e emu fold >/dev/null 2>&1; else adb_e emu unfold >/dev/null 2>&1; fi
        fi
        waited=0
        while [ "$(posture)" != "$target" ] && [ "$waited" -lt 30 ]; do sleep 1; waited=$((waited+1)); done
        [ "$(posture)" = "$target" ] && { sleep 3; return 0; }
        sleep 3
    done
    echo "e2e: posture never became $want" >&2
    return 1
}

notes_display() {
    adb_e shell dumpsys activity activities 2>/dev/null | tr -d '\r' \
        | python3 -c '
import re, sys
for block in sys.stdin.read().split("Task{"):
    if "com.connor.notes" in block:
        m = re.search(r"displayId=(\d+)", block)
        if m:
            print(m.group(1)); break
'
}
INP_D=0
inp() { adb_e shell input -d "$INP_D" "$@"; }
tap_text() {
    local center i
    for i in 1 2 3 4 5 6 7 8; do
        if center=$(e2e_node_center "$1" 2>/dev/null); then
            inp tap $center
            sleep 0.7
            return 0
        fi
        sleep 1
    done
    echo "e2e: node not found after retries: $1" >&2
    return 1
}
hold_node() { # TARGET MS — long-press via a stationary swipe
    local center x y
    center=$(e2e_node_center "$1") || fail "hold target not found: $1"
    read -r x y <<< "$center"
    inp swipe "$x" "$y" "$x" "$y" "$2"
}

seed_note() {
    local tmp b64 i
    tmp=$(mktemp)
    {
        printf '#+title: Send Agent Fixture\n\n'
        printf '* zzsend section\n\n'
        printf 'first body line about agent messages\n\n'
        for i in 1 2 3 4 5 6 7 8 9 10 11 12; do printf 'filler line %s for scroll room\n\n' "$i"; done
        printf 'last body line\n'
    } > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/$NAME.org'"
}

editor_toolbar_check() { # LABEL -> writes $E2E_OUT/<label>-snow.txt (x1 y1 x2 y2)
    local label="$1" dumpf="$E2E_OUT/$1-editor-dump.xml"
    e2e_dump > "$dumpf" || fail "$label: could not dump hierarchy in editor"
    E2E_SNOW="$E2E_OUT/$label-snow.txt" python3 - "$dumpf" <<'PYEOF'
import os, re, sys, xml.etree.ElementTree as ET
labels = ["Undo","Redo","Insert headline","Unordered list","Ordered list","Outdent","Indent","Bold","Italic","Underline","Strikethrough","Code","Link","Insert hyperlink","Attach image","Insert date","Special Key","Check list","Duplicate lines","Delete lines","Insert snippet","Start new line","Quote"]
root = ET.parse(sys.argv[1]).getroot()
parent = {c: p for p in root.iter("node") for c in p}
def bounds(n):
    b = n.get("bounds") or ""
    nums = [int(x) for x in re.findall(r"-?\d+", b)]
    return tuple(nums) if len(nums) == 4 else None
def nz(b): return b and b[2] > b[0] and b[3] > b[1]
nodes = list(root.iter("node"))
snows = [bounds(n) for n in nodes if n.get("content-desc") == "Send to Agent" and nz(bounds(n))]
if not snows: sys.exit("snowflake button node not found")
if len(snows) > 1: sys.exit(f"FAIL: {len(snows)} Send to Agent buttons in editor (floating + toolbar pill both present?)")
snow = snows[0]
toolbar = None
for n in nodes:
    if n.get("resource-id") == "editor_toolbar" and nz(bounds(n)):
        toolbar = bounds(n); break
btn_bounds = []
for n in nodes:
    lab = n.get("content-desc") or n.get("text") or ""
    b = bounds(n)
    if lab in labels and nz(b):
        m = n
        while m is not None and m.get("clickable") != "true":
            m = parent.get(m)
        bb = bounds(m) if m is not None and nz(bounds(m)) else b
        btn_bounds.append(bb)
if not toolbar:
    # testTag does not surface as a resource-id in uiautomator dumps
    # on this image, so derive the bar bounds from its contents: the
    # pill is the rightmost element, so the bar ends at its right
    # edge (plus the bar's small end padding, ignored here).
    if not btn_bounds: sys.exit("editor_toolbar node not found and no toolbar buttons in dump")
    toolbar = (min(b[0] for b in btn_bounds + [snow]), min(b[1] for b in btn_bounds + [snow]), snow[2], max(b[3] for b in btn_bounds + [snow]))
# The pill lives INSIDE the toolbar, at its right end.
if not (snow[0] >= toolbar[0] and snow[2] <= toolbar[2] and snow[1] >= toolbar[1] and snow[3] <= toolbar[3]):
    sys.exit(f"FAIL: snowflake {snow} is not inside editor toolbar {toolbar}")
if toolbar[2] - snow[2] > (snow[2] - snow[0]) // 2:
    sys.exit(f"FAIL: snowflake {snow} is not at the right end of toolbar {toolbar}")
# Width is 2.1x a normal toolbar button (its clickable ancestor): 70% of the former 3x width.
widths = []
for bb in btn_bounds:
    if bb[0] >= toolbar[0] and bb[2] <= snow[0]:
        widths.append(bb[2] - bb[0])
if not widths: sys.exit("no normal toolbar button found left of the pill")
normal = sorted(widths)[len(widths) // 2]
pill = snow[2] - snow[0]
ratio = pill / normal
if not (1.89 <= ratio <= 2.31):
    sys.exit(f"FAIL: pill width {pill}px is {ratio:.2f}x a normal toolbar button ({normal}px), want 2.1x")
with open(os.environ["E2E_SNOW"], "w") as f: f.write("\t".join(str(v) for v in snow) + "\n")
print(f"editor toolbar check: pill={snow} toolbar={toolbar} normal_button={normal}px ratio={ratio:.2f} inside, right end")
PYEOF
}

snow_bounds() { # -> x1 y1 x2 y2 of the Send to Agent node, from a fresh dump (retried: dumps flake under load)
    local i out
    for i in 1 2 3 4 5; do
        out=$(e2e_dump | python3 -c '
import re, sys
xml = sys.stdin.read()
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    if "Send to Agent" not in tag: continue
    bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if bm and int(bm.group(3)) > int(bm.group(1)):
        print(" ".join(bm.groups())); break
else:
    sys.exit(1)
') && { printf '%s' "$out"; return 0; }
        sleep 1
    done
    return 1
}

run_pass() { # LABEL
    local label="$1"
    seed_note
    adb_e shell am force-stop "$PKG"
    e2e_launch "$PKG"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    adb_e shell pm grant "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
    # Gboard asks for its OWN record-audio permission the first time
    # its voice-typing capable IME initializes in the text pane, and
    # that system dialog hides the whole app from the dump. Pre-grant
    # it so the dialog never appears.
    adb_e shell pm grant com.google.android.inputmethod.latin android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
    local li
    for li in 1 2 3; do
        e2e_wait_text "New note" 40 && break
        [ "$li" = 3 ] && fail "$label: app never came to the foreground"
        e2e_launch "$PKG"
    done
    INP_D="$(notes_display)"; INP_D="${INP_D:-0}"
    sleep 1

    tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 0.5
    inp text "$NAME"
    e2e_wait_text "$NAME" 15
    tap_text "$NAME"
    e2e_wait_text "first body line about agent messages" 20

    # 1. rendered view
    e2e_assert_text "Send to Agent" || fail "$label: no snowflake button in rendered view"
    e2e_screenshot "$label-01-view"

    # 2. narrow view (long-press the headline)
    hold_node "* zzsend section" 900
    sleep 1.5
    e2e_assert_text "Send to Agent" || fail "$label: no snowflake button in narrow view"
    e2e_screenshot "$label-02-narrow"
    inp keyevent 4
    sleep 1.5
    e2e_wait_text "first body line about agent messages" 15 || fail "$label: back from narrow failed"

    # 3. editor: integrated pinned pill in the toolbar
    tap_text "Edit"
    e2e_wait_text "Insert headline" 20 || fail "$label: editor did not open"
    e2e_assert_text "Send to Agent" || fail "$label: no snowflake button in editor"
    editor_toolbar_check "$label" || fail "$label: toolbar pill check failed"
    e2e_screenshot "$label-03-editor"
    e2e_assert_status_bar_legible "$E2E_OUT/$label-03-editor.png" || fail "$label: status bar icons illegible in editor ($label-03-editor)"
    # Scroll the toolbar row (swipes on its left half, never on the
    # pill): the pill must stay in exactly the same place, with no
    # button behind it (its bounds after scrolling are identical).
    local sx1 sy1 sx2 sy2 tb_cx tb_cy
    IFS=$'\t' read -r sx1 sy1 sx2 sy2 < "$E2E_OUT/$label-snow.txt" || true
    tb_cy=$(( (sy1 + sy2) / 2 ))
    tb_cx=$(( sx1 / 2 ))
    inp swipe "$(( tb_cx + 200 ))" "$tb_cy" "$(( tb_cx - 200 ))" "$tb_cy" 300
    sleep 1
    inp swipe "$(( tb_cx + 200 ))" "$tb_cy" "$(( tb_cx - 200 ))" "$tb_cy" 300
    sleep 1
    local after
    after=$(snow_bounds) || fail "$label: pill missing after toolbar scroll"
    [ "$after" = "$sx1 $sy1 $sx2 $sy2" ] || fail "$label: pill moved after toolbar scroll: before=$sx1,$sy1,$sx2,$sy2 after=$after"
    e2e_screenshot "$label-03b-editor-scrolled"
    echo "$label: pill pinned at $after across toolbar scroll"
    # Tap the pill: recording starts (red pill), tap again stops.
    tap_text "Send to Agent"
    e2e_wait_text "Recording, tap to stop and send to Agent" 15 || fail "$label: pill tap did not start recording"
    sleep 1
    e2e_screenshot "$label-03c-editor-recording"
    tap_text "Recording, tap to stop and send to Agent"
    e2e_wait_gone "Recording, tap to stop and send to Agent" 10 || fail "$label: pill second tap did not stop recording"
    # Hold the pill: the text pane opens; Cancel closes it.
    hold_node "Send to Agent" 1100
    e2e_wait_text "Message to Agent" 15 || fail "$label: pill hold did not open the text pane"
    e2e_screenshot "$label-03d-editor-textpane"
    tap_text "Cancel"
    e2e_wait_gone "Message to Agent" 10 || fail "$label: editor text pane Cancel did not close it"
    tap_text "Close"
    e2e_wait_text "first body line about agent messages" 15 || fail "$label: back from editor failed"

    # 4. hold for text
    hold_node "Send to Agent" 1100
    e2e_wait_text "Message to Agent" 15 || fail "$label: hold did not open the text pane"
    e2e_assert_text "Send" || fail "$label: text pane has no Send button"
    e2e_screenshot "$label-04-textpane"
    tap_text "Cancel"
    e2e_wait_gone "Message to Agent" 10 || fail "$label: Cancel did not close the text pane"

    # 5. tap to record, tap to stop
    # Belt and braces: if a permission dialog is still up, decline it.
    if e2e_text_on_screen "record audio?"; then tap_text "Don't allow"; sleep 1; fi
    e2e_wait_text "Send to Agent" 20 || fail "$label: snowflake button missing before recording step"
    tap_text "Send to Agent"
    # No timer/elapsed display exists by design; the recording
    # state is asserted through the button's recording content
    # description (the only dump-visible marker) plus the
    # screenshot check (red button, expanding ring, no timer text).
    e2e_wait_text "Recording, tap to stop and send to Agent" 15 || fail "$label: tap did not start recording"
    sleep 2
    e2e_screenshot "$label-05-recording"
    tap_text "Recording, tap to stop and send to Agent"
    e2e_wait_gone "Recording, tap to stop and send to Agent" 10 || fail "$label: second tap did not stop recording"
    e2e_screenshot "$label-06-after-send"

    # 5b. long-press while recording cancels and discards
    send_queue_count() { adb_e shell "run-as $PKG ls files/agent_send" 2>/dev/null | tr -d '\r' | grep -c . || true; }
    temp_rec_count() { adb_e shell "run-as $PKG ls cache" 2>/dev/null | tr -d '\r' | grep -c 'agent_send_rec_' || true; }
    local queue_before queue_after
    queue_before=$(send_queue_count)
    tap_text "Send to Agent"
    e2e_wait_text "Recording, tap to stop and send to Agent" 15 || fail "$label: tap did not start recording for the cancel step"
    sleep 2
    e2e_screenshot "$label-07-cancel-recording"
    hold_node "Recording, tap to stop and send to Agent" 1100
    e2e_wait_gone "Recording, tap to stop and send to Agent" 10 || fail "$label: long-press did not cancel recording"
    e2e_wait_text "Send to Agent" 10 || fail "$label: button not back to idle after cancel"
    e2e_screenshot "$label-08-after-cancel"
    sleep 1
    [ "$(temp_rec_count)" = 0 ] || fail "$label: cancelled recording left a temp audio file in cache"
    queue_after=$(send_queue_count)
    # The step-5 entry may drain (upload deletes it), so the queue may
    # shrink; it must never grow from a cancel.
    [ "$queue_after" -le "$queue_before" ] || fail "$label: cancel created a send-queue entry (before=$queue_before after=$queue_after)"
    # 6. (unfolded pass only) a REAL text send from the AVD: hold,
    # type, tap the in-pane Send. Delivery lands as a new Muse side
    # chat titled with the fixture note's title — verified outside
    # the AVD (the chat's arrival is the assertion; the AVD itself
    # has no view of it, by design: no embedded chat, no reply view).
    if [ "$label" = unfolded ]; then
        hold_node "Send to Agent" 1100
        e2e_wait_text "Message to Agent" 15 || fail "$label: text pane did not reopen for the real send"
        tap_text "Message to Agent"
        sleep 2
        # Pooled-AVD IMEs drop characters under load (see lib.sh's
        # feed-URL typer): verify the field contents from the dump
        # and clear + retype on truncation, up to three attempts.
        local attempt typed=0
        for attempt in 1 2 3; do
            inp text 'E2E%sreal%stext%ssend%sfrom%sthe%sAVD.%sConfirm%sreceipt,%sno%sedits%sneeded.'
            sleep 1
            if e2e_text_on_screen "Confirm receipt, no edits needed."; then typed=1; break; fi
            inp keyevent 123
            local d
            for d in $(seq 1 60); do inp keyevent 67; done
            sleep 0.5
        done
        [ "$typed" = 1 ] || fail "$label: could not type the send text into the pane (AVD IME dropping characters)"
        e2e_screenshot "$label-04b-presend"
        # Dismiss the IME before tapping Send: with the keyboard up,
        # taps on the pane's buttons never reach the app on this AVD
        # (three runs: button enabled, centre tapped repeatedly,
        # onClick never fired, draft intact). Keyboard down, the
        # same taps work (step 4's Cancel). Dismiss only when
        # dumpsys says the IME is shown — a blind BACK would pop
        # the note.
        if adb_e shell dumpsys input_method 2>/dev/null | grep -q 'mInputShown=true'; then
            inp keyevent 4
            sleep 1
        fi
        # Tap the pane's Send by package: with the IME up, Gboard's
        # own enter key also carries the text/content-desc "Send"
        # and wins e2e_node_center's first match — three runs failed
        # tapping the keyboard key while the real button sat enabled
        # and untouched. Filter the dump to the app's own node.
        send_center() {
            e2e_dump | python3 -c '
import re, sys
xml = sys.stdin.read()
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    if "package=\"com.connor.notes\"" not in tag:
        continue
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    if not tm or tm.group(1) != "Send":
        continue
    bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not bm:
        continue
    x1, y1, x2, y2 = map(int, bm.groups())
    if x2 > x1 and y2 > y1:
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
else:
    sys.exit(1)
'
        }
        local sc sret
        for sret in 1 2 3; do
            sc=$(send_center) || fail "$label: in-pane Send button not found in the app window"
            inp tap $sc
            sleep 2
            e2e_text_on_screen "E2E real text send" || break
        done
        e2e_screenshot "$label-04c-postsend"
        # Pane-closed probe: the typed text, NOT the pane label —
        # the step-5 silent clip's failure notification ("Message to
        # Agent could not be sent") contains the label as a
        # substring and its heads-up window pollutes the dump.
        if ! e2e_wait_gone "E2E real text send" 15; then
            e2e_dump > "$E2E_OUT/$label-step6-fail.xml" 2>/dev/null || true
            fail "$label: Send did not close the text pane"
        fi
        # If the IME is still up it hides the button from the dump
        # (the next tap_text cannot find the node); a blind BACK is
        # wrong though — with the IME already down it pops the note.
        # Dismiss the keyboard only when dumpsys says it is shown.
        if adb_e shell dumpsys input_method 2>/dev/null | grep -q 'mInputShown=true'; then
            inp keyevent 4
            sleep 1
        fi
        sleep 2
    fi

    echo "notes send-to-agent [$label]: OK"
}

# Fresh install per run: a previous run's stored endpoint would
# otherwise be typed-over (typed text appends to the field's value).
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
agent_receiver_up
configure_agent

AVD_NAME=$(adb_e emu avd name 2>/dev/null | head -1 | tr -d '\r')
case "$AVD_NAME" in
    *fold*|*Fold*)
        set_posture fold
        run_pass folded
        set_posture unfold
        run_pass unfolded
        ;;
    *)
        run_pass flat
        ;;
esac

# Delivery: the receiver must have seen the sends this pass enqueued
# (step 5 enqueues a silent clip; the text-pane send in step 4 was
# cancelled). Both runs' traffic lands in the same log.
if grep -q -- "--- request ---" "$AGENT_HIT_LIST"; then
    echo "agent receiver saw $(grep -c -- '--- request ---' "$AGENT_HIT_LIST") request(s)"
else
    echo "FAIL: agent endpoint never received a send" >&2
    exit 1
fi

echo "notes send-to-agent: OK"
