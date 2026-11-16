#!/usr/bin/env bash
# notes zombie-tombstone — server-side deletions must never resurrect.
#
# Reproduces the 2026-11-15 example-note.org zombie end to end and pins the settled
# tombstone policy (2026-11-15):
#   (a) server delete → the phone consumes the tombstone and does NOT
#       resurrect the note (its stale local copy never flips deleted back).
#   (b) rename through the app UI (delete + create) → the old doc is
#       tombstoned and STAYS dead; no zombie, no forked live copy.
#   (c) explicit recreate of a previously deleted name (create note → type) →
#       the tombstone is superseded; the note comes back as genuinely new.
#   (d) offline edit racing a server delete → the delete wins, the losing
#       edit's content is preserved INSIDE the tombstone doc, and closing the
#       editor afterwards (the exact example-note.org mechanism) cannot resurrect.
#
# Everything runs against the SCRATCH `notes-e2e` CouchDB database (the e2e
# build points COUCH_DB there via -Papp.e2e=true), with zz-prefixed scratch
# paths. Production `notes` is never touched. The e2e_no_sync marker is
# deliberately NOT created: this scenario is ABOUT sync.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

# Debug: lib.sh runs set -euo pipefail, which turns any unprotected failing
# command into a silent exit — surface the exact failing line and code.
# set -E makes the ERR trap fire inside functions (and shows whether the
# emulator went offline, which adb reports as status 255).
set -E
trap 'rc=$?; echo "e2e: ERR at line=$LINENO cmd=$BASH_COMMAND rc=$rc" >&2; adb_e devices >> "$E2E_OUT/err-devices.log" 2>&1 || true' ERR
trap 'rc=$?; echo "e2e: scenario exit rc=$rc" >&2; exit $rc' EXIT

PKG="${E2E_PKG:-com.connor.notes}"
FORGE_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
COUCH_BASE="https://db.example.com/notes-e2e"
export COUCH_PASS
COUCH_PASS=$(sops -d --extract '["couchdb"]["adminPassword"]' "$FORGE_ROOT/secrets.yaml" 2>/dev/null) \
    || { echo "e2e: FAIL — cannot decrypt couchdb/adminPassword" >&2; exit 1; }

TOMB=zz-tomb
RACE=zz-race
REN=zz-renamer
RENN=zz-renamer-new
TOMB_BODY='#+title: zz-tomb
* ZOMBIE-A HEAD
original body alpha
'
RACE_BODY='#+title: zz-race
* RACE HEAD
race body original
'

# ---- CouchDB scratch-database helpers (python urllib; Cloudflare bans the
# default python UA, so send an app-like one) ----------------------------

couch() { # METHOD PATH [JSON_BODY] -> stdout body, rc via $? (2 = 404)
    local method="$1" path="$2" body="${3:-}"
    python3 - "$COUCH_BASE" "$COUCH_PASS" "$method" "$path" "$body" <<'PY'
import base64, sys, urllib.request, urllib.error
base, password, method, path, body = sys.argv[1:6]
auth = "Basic " + base64.b64encode(f"connor:{password}".encode()).decode()
req = urllib.request.Request(base + path, method=method,
                             headers={"Authorization": auth,
                                      "Content-Type": "application/json",
                                      "User-Agent": "notes-e2e-zombie/1"},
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

seed_note() { # DOC_ID PATH CONTENT — live server-side note
    couch PUT "/$1" "{\"_id\":\"$1\",\"type\":\"note\",\"path\":\"$2\",\"content\":$(json_escape "$3"),\"content_hash\":\"$(sha "$3")\",\"deleted\":false,\"updated_at\":\"2026-01-01T00:00:00Z\",\"edited_by\":\"e2e-zombie\"}" >/dev/null
}

tombstone_note() { # DOC_ID PATH CONTENT — soft-delete with preserved content
    local rev
    rev=$(couch GET "/$1" | python3 -c 'import json,sys; print(json.load(sys.stdin)["_rev"])')
    couch PUT "/$1" "{\"_id\":\"$1\",\"_rev\":\"$rev\",\"type\":\"note\",\"path\":\"$2\",\"content\":$(json_escape "$3"),\"content_hash\":\"$(sha "$3")\",\"deleted\":true,\"deleted_at\":\"now\",\"updated_at\":\"now\",\"edited_by\":\"e2e-zombie\"}" >/dev/null
}

doc_field() { # DOC_ID FIELD -> value or "__ABSENT__"
    couch GET "/$1" 2>/dev/null | python3 -c "import json,sys
try:
    d = json.load(sys.stdin)
    v = d.get(sys.argv[1], '')
    print(v if v is not None else '')
except Exception:
    print('__ABSENT__')" "$2"
}

reset_couch() {
    couch DELETE "" >/dev/null 2>&1 || true
    couch PUT "" >/dev/null
    couch PUT "/_design/notes" '{"views":{"by_path":{"map":"function(doc) { if (doc.type === \"note\") emit(doc.path, {_id: doc._id}); }"}}}' >/dev/null
}

assert_doc_deleted() { # DOC_ID — deleted:true (and stays that way)
    local v; v=$(doc_field "$1" deleted)
    case "$v" in
        True|true) : ;;
        *) echo "e2e: FAIL — doc $1 not tombstoned (deleted=$v) — RESURRECTION" >&2; exit 1 ;;
    esac
}

assert_doc_live() { # DOC_ID — deleted:false
    local v; v=$(doc_field "$1" deleted)
    case "$v" in
        False|false) : ;;
        *) echo "e2e: FAIL — doc $1 not live (deleted=$v)" >&2; exit 1 ;;
    esac
}

assert_doc_content_has() { # DOC_ID SUBSTRING
    local c; c=$(doc_field "$1" content)
    case "$c" in
        *"$2"*) : ;;
        *) echo "e2e: FAIL — doc $1 content missing: $2
--- content ---
$c" >&2; exit 1 ;;
    esac
}

assert_doc_content_lacks() { # DOC_ID FORBIDDEN_SUBSTRING
    local c; c=$(doc_field "$1" content)
    case "$c" in
        *"$2"*) echo "e2e: FAIL — doc $1 still contains: $2" >&2; exit 1 ;;
        *) : ;;
    esac
}

# The rename/move target is pushed with a minted id — resolve by PATH.
doc_path_deleted() { # REL_PATH -> True/False/__ABSENT__
    couch GET "/_design/notes/_view/by_path?key=%22$1%22&include_docs=true" 2>/dev/null | python3 -c 'import json,sys
try:
    rows = json.load(sys.stdin)["rows"]
    if not rows:
        print("__ABSENT__")
    else:
        print(rows[0]["doc"].get("deleted"))
except Exception:
    print("__ABSENT__")'
}

assert_path_deleted() { # REL_PATH
    case "$(doc_path_deleted "$1")" in
        True) : ;;
        *) echo "e2e: FAIL — path $1 not tombstoned — RESURRECTION/fork" >&2; exit 1 ;;
    esac
}

assert_path_live() { # REL_PATH
    case "$(doc_path_deleted "$1")" in
        False) : ;;
        *) echo "e2e: FAIL — path $1 not live" >&2; exit 1 ;;
    esac
}

wait_until() { # SECONDS CMD [ARGS...] — poll until the command exits 0
    local deadline=$((SECONDS + $1)); shift
    while [ "$SECONDS" -lt "$deadline" ]; do
        if "$@" >/dev/null 2>&1; then return 0; fi
        sleep 1
    done
    echo "e2e: FAIL — timed out (${1}s) waiting for: $*" >&2
    exit 1
}

doc_content_has() { # DOC_ID SUBSTRING — rc 0/1, retryable (for wait_until)
    local c; c=$(doc_field "$1" content)
    case "$c" in *"$2"*) return 0 ;; *) return 1 ;; esac
}

wait_file_gone() { # REL_PATH TIMEOUT — local file deleted on-device
    local deadline=$((SECONDS + $2))
    while [ "$SECONDS" -lt "$deadline" ]; do
        case "$(note_on_disk "$1")" in
            __FILE_MISSING__*) return 0 ;;
        esac
        sleep 1
    done
    echo "e2e: FAIL — $1 still on disk after ${2}s" >&2
    exit 1
}

assert_absent_couch() { # DOC_ID — helper for wait_until
    local v; v=$(doc_field "$1" deleted)
    case "$v" in True|true) return 0 ;; *) return 1 ;; esac
}

# ---- on-device helpers -------------------------------------------------

note_on_disk() { # REL_PATH -> content or "__FILE_MISSING__"
    adb_e shell "run-as $PKG sh -c 'cat files/notes/$1 2>/dev/null || echo __FILE_MISSING__'" | tr -d '\r'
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

row_center() { local x1 y1 x2 y2; read -r x1 y1 x2 y2 <<< "$(row_bounds "$1")"; echo $(((x1 + x2) / 2)) $(((y1 + y2) / 2)); }

long_press_row() { local center; center=$(row_center "$1"); adb_e shell input swipe $center $center 1200; }

ime_shown() { adb_e shell dumpsys input_method 2>/dev/null | tr -d '\r' | grep -q 'mInputShown=true'; }

wait_ime_hidden() {
    local i
    for i in 1 2 3 4 5 6 7 8; do
        ime_shown || return 0
        sleep 0.5
    done
    echo "e2e: FAIL — IME still up; refusing to count KEYCODE_BACK" >&2
    exit 1
}

press_back() { wait_ime_hidden; adb_e shell input keyevent KEYCODE_BACK; }

tap_exact() { # TEXT — node whose text/desc contains exactly [text]; retries
    # flaky/empty dumps (the list recomposes as async recency prefs land)
    local c ok=1
    for c in 1 2 3 4 5; do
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
') && { ok=0; break; }
        sleep 1
    done
    [ "$ok" = 0 ] || { echo "e2e: FAIL — no exact node after retries: $1" >&2; exit 1; }
    adb_e shell input tap $c || { echo "e2e: FAIL — tap failed for $1" >&2; exit 1; }
}

editor_open() { # true while an EditText (the EditorScreen) is on screen
    e2e_dump | grep -q 'class="android.widget.EditText"'
}

tap_edittext() { # focus the editor's text area (non-empty notes do not autofocus)
    local c
    c=$(e2e_dump | python3 -c '
import re, sys
xml = sys.stdin.read()
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    if "EditText" in tag:
        bm = re.search(r"bounds=.\[(\d+),(\d+)\]\[(\d+),(\d+)\]", tag)
        if bm:
            x1, y1, x2, y2 = map(int, bm.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
sys.exit("no EditText")
') && adb_e shell input tap $c
}

back_until_editor_closed() { # MAX_TRIES — BACK until the editor is gone
    local i
    for i in $(seq 1 "${1:-6}"); do
        editor_open || return 0
        adb_e shell input keyevent KEYCODE_BACK
        sleep 2
    done
    echo "e2e: FAIL — editor still open after $1 backs" >&2
    exit 1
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
        if ! e2e_text_on_screen "isn't responding"; then return 0; fi
        e2e_tap_text "Wait" || true
        sleep 2
    done
    echo "e2e: FAIL — System UI ANR dialog stayed up" >&2
    exit 1
}

app_reset() { # fresh app + fresh scratch DB + seed
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    adb_e shell pm clear "$PKG" >/dev/null
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    reset_couch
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
            return 0
        fi
        dismiss_system_anr
    done
    echo "e2e: FAIL — notes home never appeared" >&2
    exit 1
}

wait_row() { # NAME TIMEOUT
    e2e_wait_text "$1" "${2:-20}" || { echo "e2e: FAIL — row $1 never appeared" >&2; exit 1; }
}

wait_row_gone() { # NAME TIMEOUT — row no longer on screen
    local deadline=$((SECONDS + $1))
    while [ "$SECONDS" -lt "$deadline" ]; do
        e2e_text_on_screen "$2" || return 0
        sleep 1
    done
    echo "e2e: FAIL — row $2 still on screen after ${1}s" >&2
    exit 1
}

airplane() { # enable|disable — verify the state actually took
    # (cmd connectivity airplane-mode has no "query" subcommand on API 35;
    # read the setting instead — adb exit codes must be defused or set -e
    # kills the scenario silently.)
    local want got i
    case "$1" in enable) want=1 ;; disable) want=0 ;; esac
    for i in $(seq 1 20); do
        adb_e shell cmd connectivity airplane-mode "$1" >/dev/null 2>&1 || true
        sleep 1
        got=$(adb_e shell settings get global airplane_mode_on 2>/dev/null || true)
        got=$(echo "$got" | tr -dc '0-9')
        [ "$got" = "$want" ] && return 0
    done
    echo "e2e: FAIL — airplane mode did not $1" >&2
    exit 1
}

sync_logcat() { # NAME — dump CouchSync's logcat lines into the artifacts
    adb_e logcat -d -s CouchSync:* > "$E2E_OUT/couchsync-$1.log" 2>&1 || true
}

# ======================================================================
# One full pass over every scenario. Fresh app + DB each time.
# ======================================================================
run_flow() { # TAG
    local tag="$1"

    # ---------- seed + bootstrap ----------
    app_reset
    seed_note zzid-tomb "$TOMB.org" "$TOMB_BODY"
    seed_note zzid-race "$RACE.org" "$RACE_BODY"
    seed_note zzid-ren "$REN.org" "#+title: zz-renamer
* REN HEAD
rename me
"
    launch_home
    wait_row "$TOMB" 30      # bootstrap pull
    wait_row "$RACE" 15
    wait_row "$REN" 15
    e2e_assert_below_status_bar "Notes"
    shot "${tag}-01-seeded-list"

    # ---------- (a) server delete: tombstone consumed, NO resurrection ----
    tombstone_note zzid-tomb "$TOMB.org" "$TOMB_BODY"
    wait_row_gone 25 "$TOMB"
    shot "${tag}-02a-after-server-delete"
    # Give any zombie push every chance to fire (debounce 1s + margin).
    sleep 20
    assert_doc_deleted zzid-tomb
    # Restart: reconcile pass + catch-up must not bring it back either.
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    launch_home
    wait_row "$RACE" 20
    wait_row_gone 10 "$TOMB"
    assert_doc_deleted zzid-tomb
    echo "e2e: $tag (a) server delete consumed, no resurrection"

    # ---------- (b) rename via app UI: delete + create, old stays dead ----
    long_press_row "$REN"
    e2e_wait_text "Rename" 10
    tap_exact "Rename"
    e2e_wait_text "Rename note" 10
    tap_exact "$REN"
    sleep 1
    adb_e shell input keyevent KEYCODE_MOVE_END
    local i
    for i in $(seq 1 20); do adb_e shell input keyevent KEYCODE_DEL; done
    adb_e shell input text "$RENN"
    wait_ime_hidden
    tap_exact "Rename"
    wait_row "$RENN" 15
    shot "${tag}-02b-renamed-list"
    wait_until 30 assert_path_deleted "$REN.org"
    wait_until 30 assert_path_live "$RENN.org"
    sleep 20                      # resurrection watch
    assert_path_deleted "$REN.org"
    assert_path_live "$RENN.org"
    echo "e2e: $tag (b) rename tombstoned old doc, no zombie"

    # ---------- (c) explicit recreate of a deleted name -------------------
    # $TOMB was tombstoned in (a). Create it again through the app UI and
    # type into it — the tombstone must be superseded by the explicit create.
    # (Create opens the editor directly on the blank note; the editor
    # auto-focuses an empty new file.)
    tap_exact "New note"
    e2e_wait_text "File name" 10
    tap_exact "File name"
    sleep 1
    adb_e shell input text "$TOMB"
    wait_ime_hidden
    tap_exact "Create"
    sleep 3                       # editor opens directly on the blank note
    adb_e shell "input text '* RECREATED HEAD recreated body new'"
    sleep 2
    back_until_editor_closed 6       # editor close → flush + push (supersede)
    # Back lands on the document view; leave via its top-bar Back arrow
    # (content-desc "Back") to reach the home list. If the editor popped
    # straight home there is no Back arrow — just wait for the header.
    if e2e_wait_text "Back" 5; then
        tap_exact "Back"
    fi
    e2e_wait_text "Notes" 15
    wait_row "$TOMB" 10
    wait_until 30 assert_doc_live zzid-tomb
    assert_doc_content_has zzid-tomb "RECREATED HEAD"
    assert_doc_content_lacks zzid-tomb "ZOMBIE-A HEAD"
    shot "${tag}-02c-recreated"
    echo "e2e: $tag (c) explicit recreate superseded the tombstone"

    # ---------- (d) offline edit races a server delete --------------------
    # zz-race is synced. Open its editor, go offline, type (the push fails
    # and stays local), delete on the server, come back online: the
    # tombstone wins, the losing edit is preserved INSIDE the tombstone doc,
    # and closing the editor afterwards must not resurrect (the exact
    # example-note.org mechanism).
    tap_exact "$RACE"
    e2e_wait_text "RACE HEAD" 15
    tap_exact "Edit"
    e2e_wait_text "race body original" 15
    airplane enable
    sleep 2
    tap_edittext                     # focus the editor text area
    sleep 1
    adb_e shell "input text '* RACING EDIT offline'"
    sleep 4                          # editor autosave (500ms) writes the file; the push fails offline
    e2e_assert_text "RACING EDIT offline"   # the edit is in the editor buffer
    sync_logcat before-race
    tombstone_note zzid-race "$RACE.org" "$RACE_BODY"
    airplane disable
    # Tombstone consumed → losing edit preserved in the tombstone doc.
    wait_until 60 doc_content_has zzid-race "RACING EDIT offline"
    assert_doc_content_has zzid-race "RACING EDIT offline"
    assert_doc_deleted zzid-race
    sync_logcat after-race
    shot "${tag}-02d-race-consumed"
    # Close the editor: the close-flush rewrites the local file (the exact
    # pstack mechanism) — the push must be neutralized, not resurrect.
    back_until_editor_closed 6
    wait_file_gone "$RACE.org" 30
    assert_doc_deleted zzid-race
    assert_doc_content_has zzid-race "RACING EDIT offline"
    sleep 20                         # resurrection watch
    assert_doc_deleted zzid-race
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    launch_home
    wait_row_gone 15 "$RACE"
    assert_doc_deleted zzid-race
    shot "${tag}-03-final-list"
    echo "e2e: $tag (d) edit-vs-delete race: delete won, edit preserved in tombstone"

    echo "e2e: $tag zombie-tombstone OK"
}

# Fresh-AVD gotcha (note-list-back-resets-to-root.md): pm clear FIRST, then
# grant notifications. NO e2e_no_sync marker — this scenario is about sync.
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true

STATE=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
AVD_NAME=$(adb_e emu avd name 2>/dev/null | head -1 | tr -d '\r')
if [ -n "$STATE" ] && [[ "$AVD_NAME" == *fold* ]]; then
    FOLDABLE=1
    adb_e emu unfold >/dev/null 2>&1 || true
    sleep 4
    dismiss_keyguard
    run_flow unfolded
    adb_e emu fold >/dev/null 2>&1
    sleep 4
    dismiss_keyguard
    FOLDED=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
    [ "$FOLDED" = "0" ] || { echo "e2e: FAIL — device did not fold (state=${FOLDED:-none})" >&2; exit 1; }
    run_flow folded
    for i in 1 2; do
        adb_e emu unfold >/dev/null 2>&1
        sleep 3
        dismiss_keyguard
        dismiss_system_anr
        e2e_wait_text "New note" 20
        e2e_assert_below_status_bar "Notes"
        adb_e emu fold >/dev/null 2>&1
        sleep 3
        dismiss_keyguard
        dismiss_system_anr
        e2e_wait_text "New note" 20
    done
    adb_e emu unfold >/dev/null 2>&1 || true
    shot cycle-notes-home-after-fold-cycles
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
