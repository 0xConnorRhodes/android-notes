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
#   3. Editor (Edit button): button present (faded variant), and
#      ABOVE the editor toolbar: from the hierarchy, the button's
#      bounds do not intersect the toolbar's bounds, and the
#      toolbar's rightmost fully visible button is on screen,
#      clickable, and uncovered (a real tap on it must not hit the
#      snowflake and start a recording); screenshot; close.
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

editor_toolbar_check() { # LABEL -> writes $E2E_OUT/<label>-rightmost.txt (label x y)
    local label="$1" dumpf="$E2E_OUT/$1-editor-dump.xml"
    e2e_dump > "$dumpf" || fail "$label: could not dump hierarchy in editor"
    E2E_RIGHTMOST="$E2E_OUT/$label-rightmost.txt" python3 - "$dumpf" <<'PYEOF'
import os, re, sys, xml.etree.ElementTree as ET
labels = ["Undo","Redo","Insert headline","Unordered list","Ordered list","Outdent","Indent","Bold","Italic","Underline","Strikethrough","Code","Link","Insert hyperlink","Attach image","Insert date","Special Key","Check list","Duplicate lines","Delete lines","Insert snippet","Start new line","Quote"]
root = ET.parse(sys.argv[1]).getroot()
parent = {c: p for p in root.iter("node") for c in p}
def bounds(n):
    b = n.get("bounds") or ""
    nums = [int(x) for x in re.findall(r"-?\d+", b)]
    return tuple(nums) if len(nums) == 4 else None
def nz(b): return b and b[2] > b[0] and b[3] > b[1]
def inter(a, b): return a[0] < b[2] and b[0] < a[2] and a[1] < b[3] and b[1] < a[3]
def clickable_chain(n):
    while n is not None:
        if n.get("clickable") == "true": return True
        n = parent.get(n)
    return False
nodes = list(root.iter("node"))
rb = next((bounds(n) for n in nodes if nz(bounds(n))), (0, 0, 10 ** 9, 10 ** 9))
snow = None
for n in nodes:
    if n.get("content-desc") == "Send to Agent" and nz(bounds(n)):
        snow = bounds(n); break
if not snow: sys.exit("snowflake button node not found")
toolbar = None
for n in nodes:
    if n.get("resource-id") == "editor_toolbar" and nz(bounds(n)):
        toolbar = bounds(n); break
btns = []
for n in nodes:
    lab = n.get("content-desc") or n.get("text") or ""
    b = bounds(n)
    if lab in labels and nz(b):
        # The label node is the icon glyph; the tappable button is
        # its clickable ancestor, whose bounds are the real button
        # bounds (icon glyphs are narrower and offset).
        m = n
        while m is not None and m.get("clickable") != "true":
            m = parent.get(m)
        btns.append((lab, bounds(m) if m is not None and nz(bounds(m)) else b, n))
if not toolbar:
    if not btns: sys.exit("no toolbar nodes found (no editor_toolbar, no buttons)")
    toolbar = (min(b[0] for _, b, _ in btns), min(b[1] for _, b, _ in btns), max(b[2] for _, b, _ in btns), max(b[3] for _, b, _ in btns))
if inter(snow, toolbar):
    sys.exit(f"FAIL: snowflake bounds {snow} intersect editor toolbar bounds {toolbar}")
if snow[3] > toolbar[1]:
    sys.exit(f"FAIL: snowflake bottom {snow[3]} is below toolbar top {toolbar[1]} (button not above toolbar)")
fully = [(lab, b, n) for lab, b, n in btns if b[0] >= rb[0] and b[2] <= rb[2] and b[1] >= rb[1] and b[3] <= rb[3]]
if not fully: sys.exit("no fully visible toolbar button found")
lab, b, n = max(fully, key=lambda t: t[1][2])
if inter(snow, b):
    sys.exit(f"FAIL: rightmost toolbar button {lab} {b} is covered by snowflake {snow}")
if not clickable_chain(n):
    sys.exit(f"FAIL: rightmost toolbar button {lab} {b} has no clickable node/ancestor")
cx, cy = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2
with open(os.environ["E2E_RIGHTMOST"], "w") as f: f.write(f"{lab}\t{cx}\t{cy}\n")
print(f"editor toolbar check: snowflake={snow} toolbar={toolbar} rightmost={lab!r} bounds={b} centre=({cx},{cy}) clickable, uncovered")
PYEOF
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

    # 3. editor
    tap_text "Edit"
    e2e_wait_text "Insert headline" 20 || fail "$label: editor did not open"
    e2e_assert_text "Send to Agent" || fail "$label: no snowflake button in editor"
    # Above-the-toolbar check (see header): bounds must not
    # intersect, and the rightmost toolbar button stays tappable.
    editor_toolbar_check "$label" || fail "$label: snowflake overlaps the editor toolbar"
    local rlab rx ry
    IFS=$'\t' read -r rlab rx ry < "$E2E_OUT/$label-rightmost.txt"
    inp tap "$rx" "$ry"
    sleep 1
    if e2e_text_on_screen "Recording, tap to stop and send to Agent"; then
        fail "$label: tap on rightmost toolbar button ($rlab) hit the snowflake and started recording"
    fi
    # Dismiss any dialog/picker that button opened, then undo any
    # text transform it applied, so the pass continues clean.
    if ! e2e_text_on_screen "Insert headline"; then inp keyevent 4; sleep 1; fi
    if e2e_text_on_screen "Insert headline"; then tap_text "Undo"; sleep 0.5; fi
    e2e_screenshot "$label-03-editor"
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

echo "notes send-to-agent: OK"
