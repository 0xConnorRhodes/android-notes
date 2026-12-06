#!/usr/bin/env bash
# notes edit-fold - heading folding in EDIT mode (concept A: right-edge
# chevron, zero reserved width, ellipsis-only fold marker).
#
# Against the SCRATCH notes-e2e CouchDB (e2e build, -Papp.e2e=true):
#   1. View mode: the :VISIBILITY: folded heading starts folded.
#   2. Open the editor: the fold carries over (body + child hidden), the
#      plain headings show, a long heading is present, and chevron nodes
#      ("Fold heading" / "Unfold heading") exist.
#   3. Tap the folded heading's chevron (the only "Unfold heading"): its
#      body and child appear in the editor.
#   4. Tap the first "Fold heading" chevron (Warm-up's): its body hides
#      in the editor.
#   4b. Typing leg: caret at the start of the first line after the
#      folded Warm-up section, BACKSPACE. The fold guard must drop the
#      keystroke and unfold Warm-up instead of deleting the hidden
#      section; the saved file must keep every hidden line intact.
#   5. Close the editor: view mode shows BOTH editor-made changes
#      (Warm-up folded, Starts folded unfolded) - fold state carries
#      edit -> view.
#   6. The server file still contains every hidden line byte-for-byte:
#      saving with sections folded never drops hidden text, and no fold
#      state is written to the file.
# Runs in both postures on the fold AVD; phone + wm-size pass otherwise.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
set -E
trap 'rc=$?; echo "e2e: ERR at line=$LINENO cmd=$BASH_COMMAND rc=$rc" >&2' ERR

PKG="${E2E_PKG:-com.connor.notes}"
FORGE_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
COUCH_BASE="https://db.example.com/notes-e2e"
export COUCH_PASS
COUCH_PASS=$(sops -d --extract '["couchdb"]["adminPassword"]' "$FORGE_ROOT/secrets.yaml" 2>/dev/null) \
    || { echo "e2e: FAIL - cannot decrypt couchdb/adminPassword" >&2; exit 1; }

NAME=zzeditfold
DOC=zzid-editfold
BODY='#+title: zzeditfold
* Warm-up
WARM-BODY
* Accessory work and conditioning finisher
LONG-BODY
** Nested child
NESTED-BODY
* Starts folded
:PROPERTIES:
:VISIBILITY: folded
:END:
SECRET-BODY
** Folded child
CHILD-SECRET
* Tail heading
TAIL-BODY
'

couch() {
    local method="$1" path="$2" body="${3:-}"
    python3 - "$COUCH_BASE" "$COUCH_PASS" "$method" "$path" "$body" <<'PY'
import base64, sys, urllib.request, urllib.error
base, password, method, path, body = sys.argv[1:6]
auth = "Basic " + base64.b64encode(f"connor:{password}".encode()).decode()
req = urllib.request.Request(base + path, method=method,
                             headers={"Authorization": auth, "Content-Type": "application/json",
                                      "User-Agent": "notes-e2e-editfold/1"},
                             data=(body.encode() if body else None))
try:
    with urllib.request.urlopen(req, timeout=30) as r:
        print(r.read().decode())
except urllib.error.HTTPError as e:
    if e.code == 404:
        sys.exit(2)
    print(e.read().decode(), file=sys.stderr)
    sys.exit(1)
PY
}
json_escape() { python3 -c 'import json,sys; print(json.dumps(sys.argv[1]))' "$1"; }
sha() { python3 -c 'import hashlib,sys; print(hashlib.sha256(sys.argv[1].encode()).hexdigest())' "$1"; }
put_note() { # CONTENT [REV]
    local rev_json=""
    [ -n "${2:-}" ] && rev_json=",\"_rev\":\"$2\""
    couch PUT "/$DOC" "{\"_id\":\"$DOC\"$rev_json,\"type\":\"note\",\"path\":\"$NAME.org\",\"content\":$(json_escape "$1"),\"content_hash\":\"$(sha "$1")\",\"deleted\":false,\"updated_at\":\"2026-01-01T00:00:00Z\",\"edited_by\":\"e2e-editfold\"}" >/dev/null
}
content_of() { couch GET "/$DOC" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("content",""))'; }
reset_couch() {
    couch DELETE "" >/dev/null 2>&1 || true
    couch PUT "" >/dev/null
    couch PUT "/_design/notes" '{"views":{"by_path":{"map":"function(doc) { if (doc.type === \"note\") emit(doc.path, {_id: doc._id}); }"}}}' >/dev/null
}

assert_absent() {
    if e2e_text_on_screen "$1"; then
        echo "e2e: FAIL - unexpected text on screen: $1" >&2
        e2e_dump > "$E2E_OUT/fail-present.xml" || true
        exit 1
    fi
}
shot() {
    if [ "${FOLDABLE:-0}" = "1" ]; then e2e_screenshot_matching_display "$1"; else e2e_screenshot "$1"; fi
    e2e_assert_status_bar_legible "$E2E_OUT/$1.png" "$1" || {
        echo "e2e: FAIL - status bar illegible in $1" >&2; exit 1; }
}
dismiss_system_anr() {
    local i
    for i in 1 2 3 4 5 6; do
        e2e_text_on_screen "isn't responding" || return 0
        e2e_tap_text "Wait" || true
        sleep 2
    done
    echo "e2e: FAIL - System UI ANR dialog stayed up" >&2; exit 1
}
posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
set_posture() {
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
    echo "e2e: FAIL - posture never became $want" >&2; return 1
}
tap_contains() { # SUBSTRING - tap first node whose text/desc contains it
    local c i
    for i in 1 2 3 4 5 6 7 8; do
        if c=$(e2e_dump | TAP_TARGET="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read()
target = os.environ["TAP_TARGET"]
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    dm = re.search(r"content-desc=\"([^\"]*)\"", tag)
    if target in (tm and tm.group(1) or "") or target in (dm and dm.group(1) or ""):
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
        if bm:
            x1, y1, x2, y2 = map(int, bm.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
sys.exit(1)
'); then
            adb_e shell input tap $c
            sleep 0.7
            return 0
        fi
        sleep 1
    done
    echo "e2e: FAIL - no node containing: $1" >&2; exit 1
}
field_bounds() {
    e2e_dump | python3 -c '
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
'
}
# Focus the editor and put the caret at the very start of the buffer:
# tap the first line's left edge, then MOVE_HOME. Approaching the target
# line from the top keeps the line count exact — the only lines above
# the Accessory heading are the title and Warm-up lines, both too short
# to wrap at any posture width. (Counting up from the buffer end is not
# reliable: the long Accessory heading itself may wrap, and DPAD moves
# by visual line.)
focus_caret_start() {
    local b
    b=$(field_bounds)
    [ -z "$b" ] && { echo "e2e: FAIL - editor field not found" >&2; exit 1; }
    read -r x1 y1 x2 y2 <<< "$b"
    adb_e shell input tap $((x1 + 16)) $((y1 + 16))
    sleep 0.5
    adb_e shell input keyevent 122 # MOVE_HOME
    sleep 0.3
}
down_lines() { local i; for i in $(seq 1 "$1"); do adb_e shell input keyevent 20; sleep 0.15; done; } # DPAD_DOWN

open_note() {
    local i
    for i in 1 2 3; do
        adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
        e2e_launch "$PKG"
        if e2e_wait_text "New note" 30; then
            dismiss_system_anr
            e2e_tap_text "$NAME"
            e2e_wait_text "Warm-up" 20
            return 0
        fi
        dismiss_system_anr
    done
    echo "e2e: FAIL - notes home never appeared" >&2; exit 1
}

run_flow() { # TAG
    local tag="$1"
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    adb_e shell pm clear "$PKG" >/dev/null
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    reset_couch
    put_note "$BODY"

    open_note
    # 1. View mode initial state.
    e2e_wait_text "WARM-BODY" 20
    e2e_assert_text "Starts folded"
    assert_absent "SECRET-BODY"
    assert_absent "Folded child"
    shot "${tag}-01-view-folded"
    echo "e2e: $tag view initial fold OK"

    # 2. Editor: the fold carries over.
    e2e_tap_text "Edit"
    e2e_wait_text "Accessory work and conditioning finisher" 20
    e2e_assert_text "WARM-BODY"
    e2e_assert_text "LONG-BODY"
    assert_absent "SECRET-BODY"
    assert_absent "CHILD-SECRET"
    assert_absent "Folded child"
    # Chevron nodes: the folded heading offers Unfold, others offer Fold.
    e2e_dump | grep -q "Unfold heading" || { echo "e2e: FAIL - no Unfold heading chevron in editor" >&2; exit 1; }
    e2e_dump | grep -q "Fold heading" || { echo "e2e: FAIL - no Fold heading chevron in editor" >&2; exit 1; }
    shot "${tag}-02-editor-folded"
    echo "e2e: $tag editor carried fold OK"

    # 3. Unfold Starts folded from its chevron.
    tap_contains "Unfold heading"
    e2e_wait_text "SECRET-BODY" 15
    e2e_assert_text "Folded child"
    e2e_assert_text "CHILD-SECRET"
    echo "e2e: $tag editor chevron unfold OK"

    # 4. Fold Warm-up from its chevron (first Fold heading node).
    tap_contains "Fold heading"
    sleep 1
    assert_absent "WARM-BODY"
    shot "${tag}-03-editor-refolded"
    echo "e2e: $tag editor chevron fold OK"

    # 4b. Typing leg (fold guard): caret at the START of the Accessory
    # heading line — the first visible line after the folded Warm-up
    # section — then BACKSPACE. Without the guard this keystroke deletes
    # a source range spanning the whole hidden section (the seam
    # mapping is many-to-one) and WARM-BODY is silently lost. With the
    # guard the keystroke is dropped and the section unfolds instead:
    # WARM-BODY must appear, intact, and the saved file (step 6) must
    # still hold it on its own line.
    focus_caret_start
    down_lines 2 # title -> Warm-up -> Accessory heading (first visual line)
    adb_e shell input keyevent 122 # MOVE_HOME: start of the Accessory line
    sleep 0.3
    adb_e shell input keyevent 67 # KEYCODE_DEL (backspace)
    sleep 1
    e2e_dump > "$E2E_OUT/${tag}-03b-after-backspace.xml" || true
    e2e_assert_text "WARM-BODY"
    shot "${tag}-03b-guard-backspace"
    echo "e2e: $tag fold guard backspace OK"

    # 4c. Re-fold Warm-up (first Fold heading node again) so step 5 sees
    # the same state step 4 produced.
    tap_contains "Fold heading"
    sleep 1
    assert_absent "WARM-BODY"
    echo "e2e: $tag editor re-fold after guard OK"

    # 5. Close the editor: both changes carry back to view mode.
    tap_contains "Close"
    e2e_wait_text "SECRET-BODY" 20
    assert_absent "WARM-BODY"
    shot "${tag}-04-view-after-edit"
    echo "e2e: $tag edit folds carried to view OK"

    # 6. Server file intact: every hidden line still there, drawer raw.
    local content
    content="$(content_of)"
    for marker in "WARM-BODY" "LONG-BODY" "NESTED-BODY" "SECRET-BODY" "CHILD-SECRET" "TAIL-BODY" ":VISIBILITY: folded"; do
        case "$content" in
            *"$marker"*) : ;;
            *) echo "e2e: FAIL - server content lost: $marker" >&2; exit 1 ;;
        esac
    done
    # The step-4b backspace must not have merged the hidden body into
    # the following heading: WARM-BODY still ends its own line.
    printf '%s' "$content" | python3 -c '
import sys
c = sys.stdin.read()
if "WARM-BODY\n* Accessory work and conditioning finisher" not in c:
    print("e2e: FAIL - backspace at the fold seam merged or lost hidden lines", file=sys.stderr)
    sys.exit(1)
' || exit 1
    echo "e2e: $tag server content intact OK"
}

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
IS_FOLD=$(adb_e emu avd name 2>/dev/null | tr -d '\r' | head -1 | grep -c fold || true)
if [ "$IS_FOLD" = "1" ]; then
    FOLDABLE=1
    set_posture unfold || exit 1
    run_flow unfolded
    set_posture fold || exit 1
    run_flow folded
    set_posture unfold || true
else
    run_flow phone
    adb_e shell wm size 2076x2152 >/dev/null
    adb_e shell wm density 480 >/dev/null
    sleep 2
    run_flow unfolded
    adb_e shell wm size reset >/dev/null 2>&1 || true
    adb_e shell wm density reset >/dev/null 2>&1 || true
fi
echo "notes edit-fold: OK"
