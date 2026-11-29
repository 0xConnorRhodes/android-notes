#!/usr/bin/env bash
# notes visibility-folded - a heading with :VISIBILITY: folded in its
# PROPERTIES drawer starts folded on open; everything else starts unfolded.
#
# Against the SCRATCH notes-e2e CouchDB (e2e build, -Papp.e2e=true), so a
# real sync refresh can land while the note is open:
#   1. On open, the folded heading's body and child are hidden; the plain
#      headings show their bodies.
#   2. Tap the folded heading to unfold it manually, then update the note
#      on the server (a plain body changes). The sync reload lands (the new
#      plain body appears) and the heading STAYS unfolded: the property
#      does not re-assert while the note stays open.
#   3. Close and reopen the note: it starts folded again.
#   4. The on-disk / server file still carries the raw drawer, unchanged
#      by folding (fold state is never written back).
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

NAME=zzvis
DOC=zzid-vis
BODY_V1='#+title: zzvis
* Plain heading
PLAIN-BODY-VISIBLE
* Folded heading
:PROPERTIES:
:VISIBILITY: folded
:END:
FOLDED-BODY-MARKER
** Folded child
CHILD-BODY-MARKER
* Tail heading
TAIL-BODY-VISIBLE
'
BODY_V2='#+title: zzvis
* Plain heading
PLAIN-BODY-REMOTE
* Folded heading
:PROPERTIES:
:VISIBILITY: folded
:END:
FOLDED-BODY-MARKER
** Folded child
CHILD-BODY-MARKER
* Tail heading
TAIL-BODY-VISIBLE
'

couch() {
    local method="$1" path="$2" body="${3:-}"
    python3 - "$COUCH_BASE" "$COUCH_PASS" "$method" "$path" "$body" <<'PY'
import base64, sys, urllib.request, urllib.error
base, password, method, path, body = sys.argv[1:6]
auth = "Basic " + base64.b64encode(f"connor:{password}".encode()).decode()
req = urllib.request.Request(base + path, method=method,
                             headers={"Authorization": auth, "Content-Type": "application/json",
                                      "User-Agent": "notes-e2e-visibility/1"},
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
    couch PUT "/$DOC" "{\"_id\":\"$DOC\"$rev_json,\"type\":\"note\",\"path\":\"$NAME.org\",\"content\":$(json_escape "$1"),\"content_hash\":\"$(sha "$1")\",\"deleted\":false,\"updated_at\":\"2026-01-01T00:00:00Z\",\"edited_by\":\"e2e-visibility\"}" >/dev/null
}
rev_of() { couch GET "/$DOC" | python3 -c 'import json,sys; print(json.load(sys.stdin)["_rev"])'; }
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
    # Matching-display capture is for the fold AVD (two displays). On a flat
    # AVD it keys off the physical wm size line and misses after a wm-size
    # override, so use the plain capture there.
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
tap_contains() { # SUBSTRING - tap first node whose text/desc contains it (a folded headline renders with a trailing ellipsis, so exact match fails)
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
open_note() {
    local i
    for i in 1 2 3; do
        adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
        e2e_launch "$PKG"
        if e2e_wait_text "New note" 30; then
            dismiss_system_anr
            e2e_tap_text "$NAME"
            e2e_wait_text "Plain heading" 20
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
    put_note "$BODY_V1"

    open_note
    # 1. Initial state: folded body + subtree hidden, plain bodies shown.
    e2e_wait_text "PLAIN-BODY-VISIBLE" 20
    e2e_assert_text "TAIL-BODY-VISIBLE"
    e2e_assert_text "Folded heading"
    assert_absent "FOLDED-BODY-MARKER"
    assert_absent "CHILD-BODY-MARKER"
    assert_absent "Folded child"
    shot "${tag}-01-initial-folded"
    echo "e2e: $tag initial fold OK"

    # 2. Manual unfold, then a sync refresh lands: stays unfolded.
    tap_contains "Folded heading"
    e2e_wait_text "FOLDED-BODY-MARKER" 15
    put_note "$BODY_V2" "$(rev_of)"
    e2e_wait_text "PLAIN-BODY-REMOTE" 60
    e2e_assert_text "FOLDED-BODY-MARKER"
    shot "${tag}-02-unfolded-after-sync"
    echo "e2e: $tag manual unfold survived sync refresh"

    # 4. Server file unchanged by folding: raw drawer still there.
    case "$(content_of)" in
        *":VISIBILITY: folded"*) : ;;
        *) echo "e2e: FAIL - server content lost VISIBILITY drawer" >&2; exit 1 ;;
    esac

    # 3. Close and reopen: starts folded again.
    e2e_tap_text "Back"
    e2e_wait_text "New note" 20
    e2e_tap_text "$NAME"
    e2e_wait_text "PLAIN-BODY-REMOTE" 20
    assert_absent "FOLDED-BODY-MARKER"
    assert_absent "Folded child"
    shot "${tag}-03-reopened-folded"
    echo "e2e: $tag reopen refolds OK"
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
echo "notes visibility-folded: OK"
