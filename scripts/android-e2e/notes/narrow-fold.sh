#!/usr/bin/env bash
# notes narrow-fold - fold toggles inside the NARROWED (sub-tree) view.
#
# Reported 2026-12-12: with a note narrowed to a mid-level heading, tapping
# a sub-heading's fold control did nothing - the same controls worked in
# the full document view.
#
# Against the SCRATCH notes-e2e CouchDB (e2e build, -Papp.e2e=true), per
# posture on the fold AVD (single pass + wm-size variants otherwise):
#   1. Full-view control leg: tapping "Info needed" folds its level-4
#      children and body; second tap shows the children (bodies of the
#      level-4 leaves still hidden); third tap shows everything. Proves
#      the build's full-view folds work before the narrow leg runs.
#   2. Long-press "complete info forms" (a mid-level heading) to narrow.
#      The narrowed view shows its subtree, fully expanded, and NOTHING
#      outside it (no "* Top", no "Tasks").
#   3. Tap "Info needed" (level 3, direct child of the narrowed root): its
#      body and all level-4 children hide; tap again: children return folded
#      (their own bodies stay hidden); tap a third time: everything shows.
#   4. Tap "Baptism" (level 4, nested - NOT a direct child of the root) while
#      fully unfolded: its body hides (fold); tap again: body returns. Fold
#      controls must work at every depth inside the narrowed tree.
#   5. The narrowed root's own body stays visible throughout (the root is
#      always expanded), and folding never writes to the server file.
# Screenshots each posture; checks logcat for FATAL EXCEPTION at the end.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
set -E
trap 'rc=$?; echo "e2e: ERR at line=$LINENO cmd=$BASH_COMMAND rc=$rc" >&2' ERR

PKG="${E2E_PKG:-com.connor.notes}"
FORGE_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
COUCH_BASE="https://db.example.com/notes-e2e"
export COUCH_PASS
COUCH_PASS=$(sops -d --extract '["couchdb"]["adminPassword"]' "$FORGE_ROOT/secrets.yaml" 2>/dev/null) \
    || { echo "e2e: FAIL - cannot decrypt couchdb/adminPassword" >&2; exit 1; }

NAME=zznarrowfold
DOC=zzid-narrowfold
BODY='#+title: zznarrowfold
* Top
TOP-BODY
* Tasks
** DONE example complete info :me:
INFO-FORMS-BODY
*** Info needed
INFO-NEEDED-BODY
**** Baptism
BAPTISM-BODY
**** Chrismation
CHRISMATION-BODY
** TODO personal essay :me:example:
SKETCH-BODY
'

couch() {
    local method="$1" path="$2" body="${3:-}"
    python3 - "$COUCH_BASE" "$COUCH_PASS" "$method" "$path" "$body" <<'PY'
import base64, sys, urllib.request, urllib.error
base, password, method, path, body = sys.argv[1:6]
auth = "Basic " + base64.b64encode(f"connor:{password}".encode()).decode()
req = urllib.request.Request(base + path, method=method,
                             headers={"Authorization": auth, "Content-Type": "application/json",
                                      "User-Agent": "notes-e2e-narrowfold/1"},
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
    couch PUT "/$DOC" "{\"_id\":\"$DOC\"$rev_json,\"type\":\"note\",\"path\":\"$NAME.org\",\"content\":$(json_escape "$1"),\"content_hash\":\"$(sha "$1")\",\"deleted\":false,\"updated_at\":\"2026-01-01T00:00:00Z\",\"edited_by\":\"e2e-narrowfold\"}" >/dev/null
}
content_of() { couch GET "/$DOC" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("content",""))'; }
reset_couch() {
    couch DELETE "" >/dev/null 2>&1 || true
    couch PUT "" >/dev/null
    couch PUT "/_design/notes" '{"views":{"by_path":{"map":"function(doc) { if (doc.type === \"note\") emit(doc.path, {_id: doc._id}); }"}}}' >/dev/null
}

fail() {
    e2e_dump > "$E2E_OUT/fail-$1.xml" 2>/dev/null || true
    shot "fail-$1" || true
    echo "e2e: FAIL at $1: $2" >&2
    exit 1
}
assert_absent() {
    if e2e_text_on_screen "$1"; then fail "unexpected-$1" "unexpected text on screen: $1"; fi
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
    echo "e2e: FAIL - System UI ANR dialog stayed up" >&2
    exit 1
}
posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
set_posture() { # fold|unfold — no-op on a flat AVD; retries the flip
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
    echo "e2e: FAIL - posture never became $want" >&2
    return 1
}

# Tap a HEADLINE ROW by exact rendered text (a11y text includes the leading
# stars/keyword/tags, e.g. "* Info needed"; a folded row renders a trailing
# "..."). Matches the FULL text so the top-bar title ("Info needed") and
# other rows never win, retries while the fold recomposition lands.
tap_row() { # EXACT-TEXT [EXACT-TEXT-FOLDED]
    local i c want="$1" folded="${2:-$1...}"
    for i in $(seq 1 10); do
        if c=$(e2e_dump | WANT="$want" FOLDED="$folded" python3 -c '
import os, re, sys
xml = sys.stdin.read()
wants = (os.environ["WANT"], os.environ["FOLDED"])
for node in re.finditer(r"<node [^>]*>", xml):
    tm = re.search(r"text=\"([^\"]*)\"", node.group(0))
    if tm and tm.group(1) in wants:
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
        if bm:
            x1, y1, x2, y2 = map(int, bm.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
sys.exit(1)
'); then
            adb_e shell input tap $c
            sleep 1
            return 0
        fi
        sleep 1
    done
    fail "tap-row-$1" "no headline row with text $1 (or folded form)"
}
row_center() { # EXACT-TEXT -> "x y" of the row's center (no tap)
    local c
    c=$(e2e_dump | WANT="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read()
for node in re.finditer(r"<node [^>]*>", xml):
    tm = re.search(r"text=\"([^\"]*)\"", node.group(0))
    if tm and tm.group(1) == os.environ["WANT"]:
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
        if bm:
            x1, y1, x2, y2 = map(int, bm.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
sys.exit(1)
') || fail "row-center-$1" "no row with text $1"
    echo "$c"
}
row_text_on_screen() { # EXACT-TEXT (including any trailing fold ellipsis)
    e2e_dump | WANT="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read()
for node in re.finditer(r"<node [^>]*>", xml):
    tm = re.search(r"text=\"([^\"]*)\"", node.group(0))
    if tm and tm.group(1) == os.environ["WANT"]:
        sys.exit(0)
sys.exit(1)
'
}
assert_row_folded() { # EXACT-TEXT — the row must render WITH the fold ellipsis
    local i
    for i in $(seq 1 8); do
        row_text_on_screen "$1..." && return 0
        sleep 1
    done
    e2e_dump > "$E2E_OUT/fail-foldmarker.xml" 2>/dev/null || true
    fail "fold-marker-$1" "row '$1' never rendered its folded ... marker"
}
assert_row_unfolded() { # EXACT-TEXT — the row must render WITHOUT the ellipsis
    local i
    for i in $(seq 1 8); do
        if row_text_on_screen "$1" && ! row_text_on_screen "$1..."; then return 0; fi
        sleep 1
    done
    e2e_dump > "$E2E_OUT/fail-nofoldmarker.xml" 2>/dev/null || true
    fail "unfold-marker-$1" "row '$1' kept its folded marker (or vanished)"
}
long_press_row() { # EXACT-TEXT
    local c; read -r x y <<< "$(row_center "$1")"
    adb_e shell input swipe "$x" "$y" "$x" "$y" 1200
    sleep 1.5
}
open_note() {
    local i
    for i in 1 2 3; do
        adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
        e2e_launch "$PKG"
        if e2e_wait_text "New note" 30; then
            dismiss_system_anr
            e2e_tap_text "$NAME"
            if e2e_wait_text "TOP-BODY" 20; then return 0; fi
        fi
        dismiss_system_anr
    done
    fail open-note "notes home never appeared / note never opened"
}

run_flow() { # TAG
    local tag="$1"
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    adb_e shell pm clear "$PKG" >/dev/null
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    reset_couch
    put_note "$BODY"

    open_note

    # ---- 1. Full-view control leg: fold toggles work here ------------------
    e2e_assert_text "BAPTISM-BODY"
    tap_row "*** Info needed"      # fully unfolded -> folds: body + children hide
    sleep 1
    assert_absent "Baptism"
    assert_absent "BAPTISM-BODY"
    assert_absent "INFO-NEEDED-BODY"
    shot "${tag}-01-fullview-folded"
    tap_row "*** Info needed"      # folded -> children: own body + child headings
    e2e_wait_text "Baptism" 10 || fail fullview "second tap did not re-show children"
    e2e_assert_text "INFO-NEEDED-BODY"
    assert_absent "BAPTISM-BODY"
    tap_row "*** Info needed"      # children -> subtree: everything visible
    e2e_wait_text "BAPTISM-BODY" 10 || fail fullview "third tap did not fully unfold"
    tap_row "**** Baptism"          # leaf: fully unfolded -> folds, body hides
    assert_absent "BAPTISM-BODY"
    tap_row "**** Baptism"          # folded leaf -> unfolds, body shows
    e2e_wait_text "BAPTISM-BODY" 10 || fail fullview "leaf unfold failed"
    echo "e2e: $tag full-view fold toggles OK"

    # ---- 2. Narrow to the mid-level heading --------------------------------
    long_press_row "** DONE example complete info :me:"
    e2e_wait_text "INFO-FORMS-BODY" 15 || fail narrow "narrow view did not open"
    assert_absent "TOP-BODY"         # nothing outside the narrowed subtree
    assert_absent "SKETCH-BODY"
    e2e_assert_text "Baptism"        # narrowed view starts fully expanded
    e2e_assert_text "BAPTISM-BODY"
    shot "${tag}-02-narrow-expanded"

    # ---- 3. Fold a DIRECT child of the narrowed root (level 3) -------------
    tap_row "*** Info needed"
    sleep 1
    assert_absent "Baptism"
    assert_absent "CHRISMATION-BODY"
    assert_absent "INFO-NEEDED-BODY"
    assert_row_folded "*** Info needed"   # the fold marker must appear
    e2e_assert_text "Info needed"    # the tapped heading itself stays
    e2e_assert_text "INFO-FORMS-BODY" # root body unaffected
    shot "${tag}-03-narrow-child-folded"
    tap_row "*** Info needed"
    e2e_wait_text "Baptism" 10 || fail narrow-child "unfold did not re-show children"
    assert_absent "BAPTISM-BODY"
    assert_row_unfolded "*** Info needed"  # marker gone in children posture
    assert_row_folded "**** Baptism"       # children come back folded
    echo "e2e: $tag narrow fold (direct child) OK"

    # ---- 4. Fold a NESTED heading (level 4, grandchild of the root) --------
    # Third tap on Info needed: children -> subtree, everything visible.
    tap_row "*** Info needed"
    e2e_wait_text "BAPTISM-BODY" 10 || fail narrow-grandchild "subtree tap did not show leaf bodies"
    # A fully-unfolded nested leaf folds on tap and its body hides.
    tap_row "**** Baptism"
    sleep 1
    assert_absent "BAPTISM-BODY"
    assert_row_folded "**** Baptism"
    shot "${tag}-04-narrow-grandchild-folded"
    # Folded leaf unfolds on tap: body returns, marker drops.
    tap_row "**** Baptism"
    e2e_wait_text "BAPTISM-BODY" 10 || fail narrow-grandchild "unfold did not re-show body"
    assert_row_unfolded "**** Baptism"
    echo "e2e: $tag narrow fold (nested grandchild) OK"

    # ---- 5. Folding never touches the file ---------------------------------
    case "$(content_of)" in
        *":VISIBILITY:"*) fail file "fold state leaked into the file" ;;
        *) : ;;
    esac

    # Widen back: the full view is intact.
    e2e_tap_text "Back"
    e2e_wait_text "TOP-BODY" 15 || fail widen "back did not return to the full view"
    echo "e2e: $tag widen-back OK"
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
fi
echo "notes narrow-fold: OK"
