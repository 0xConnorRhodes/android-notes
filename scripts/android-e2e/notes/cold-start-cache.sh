#!/usr/bin/env bash
# notes cold-start-cache — a cold start paints the cached tree first, and the
# sync landing later changes what is on screen in place.
#
#   1. Cold start with a populated cache and the sync HELD: the cached folder
#      and note tree is on screen (never the empty state), rows the server has
#      already changed or removed are still there, new ones are not invented.
#   2. From that state: into a folder, open a note; its cached content renders.
#      Rapid back / open / back / open while the sync is still held.
#   3. Release the sync: the open note stays open and shows the synced text;
#      the folder settles (a note gone, one moved, a new folder), with the user
#      still in the folder they chose.
#   4. Folder tree changing under the user: held again, the server adds and
#      removes notes; on release the list reflows in place, and a tap made as
#      it lands opens the note that was tapped.
#   5. Edit on a note while a sync is in flight. A checkbox toggled on the
#      cached text is saved and pushed, meets the server's newer revision,
#      and is 3-way merged:
#      - on a note already in the form the app itself writes, the merge is
#        clean (no markers; the edit never leaves the screen or the file) and
#        the stale pull batch does not roll it back;
#      - on a compact note (as other clients write it) the save's blank-line
#        normalization overlaps the remote append, and the existing conflict
#        behavior shows in the open note at once: markers holding both sides
#        plus a .conflict snapshot of the remote copy. Nothing is lost either way.
#   6. The open note deleted by the sync: a clear message replaces the note,
#      the view is not yanked away, nothing crashes.
#
# The sync window is made observable with the app's e2e sync gate: the
# `e2e_sync_hold` marker (held from process start) and SYNC_HOLD / SYNC_RELEASE
# broadcasts to the debug-set SyncTestReceiver (-Papp.e2e builds only). A held
# engine fetches nothing and applies nothing, so every "while the sync is in
# flight" assertion is read from a state the scenario controls, not from a
# race against a fast network. Runs against the SCRATCH `notes-e2e` CouchDB
# database with zz-prefixed paths; production `notes` is never touched. The
# e2e_no_sync marker is deliberately NOT created: this scenario is ABOUT sync.
#
# Both fold postures, status bar legibility on every screenshot, the app pid
# watched across each release (no crash, no restart), FATAL/ANR grepped.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

# Debug aid (zombie-tombstone.sh): lib.sh runs set -euo pipefail, which turns
# an unprotected failing command into a silent exit. Name the line instead.
set -E
trap 'rc=$?; echo "e2e: ERR at line=$LINENO cmd=$BASH_COMMAND rc=$rc" >&2' ERR

PKG="${E2E_PKG:-com.connor.notes}"
FORGE_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
COUCH_BASE="https://db.example.com/notes-e2e"
export COUCH_PASS
COUCH_PASS=$(sops -d --extract '["couchdb"]["adminPassword"]' "$FORGE_ROOT/secrets.yaml" 2>/dev/null) \
    || { echo "e2e: FAIL — cannot decrypt couchdb/adminPassword" >&2; exit 1; }

DIR=zzcold
A=csalpha
G=csgamma
D=csdelta
B=csbeta
L=cslate
C=cscompact
EARLY=zzearly
MOVED=zzmoved
REC="com.connor.notes.debugtools"
# Conflict markers as uiautomator's XML carries them: "<" is escaped, and the
# lib's text matcher greps the raw dump.
MARKERS='&lt;&lt;&lt;&lt;&lt;&lt;&lt; (ours)'

# csalpha is seeded in the form the app itself writes after any structural
# edit (keyword upcased, a blank line after each paragraph and at the end),
# so a checkbox toggled in view mode changes exactly its own line.
ALPHA_CACHED="#+TITLE: $A
* Alpha
CACHED-ALPHA

- [ ] cached todo
* Tail
unchanged tail

"
ALPHA_SYNCED="#+TITLE: $A
* Alpha
SYNCED-ALPHA

- [ ] cached todo
* Tail
unchanged tail

"
ALPHA_REMOTE="$ALPHA_SYNCED* Remote append
REMOTE-APPEND
"
# cscompact is never structurally edited on this device: compact, as another
# client wrote it. A view-mode toggle rewrites it through the serializer.
COMPACT_CACHED="#+title: $C
* Compact
COMPACT-CACHED
- [ ] compact todo
"
COMPACT_REMOTE="$COMPACT_CACHED* Remote tail
REMOTE-TAIL
"
GAMMA_CACHED="#+title: $G
* Gamma
CACHED-GAMMA
"
DELTA_CACHED="#+title: $D
* Delta
CACHED-DELTA
"
DELTA_MOVED="#+title: $D
* Delta
MOVED-DELTA
"
BETA_SYNCED="#+title: $B
* Beta
SYNCED-BETA
"
LATE_SYNCED="#+title: $L
* Late
SYNCED-LATE
"
TOP="#+title: cstop
* Top note
TOP-NOTE
"
filler() { printf '#+title: cs%02d\n* filler %02d\nFILLER-%02d\n' "$1" "$1" "$1"; }

# ---- CouchDB scratch-database helpers (zombie-tombstone.sh's; python urllib
# with an app-like User-Agent because Cloudflare bans the default one) -------

couch() { # METHOD PATH [JSON_BODY] -> stdout body, rc via $? (2 = 404)
    local method="$1" path="$2" body="${3:-}"
    python3 - "$COUCH_BASE" "$COUCH_PASS" "$method" "$path" "$body" <<'PY'
import base64, sys, urllib.request, urllib.error
base, password, method, path, body = sys.argv[1:6]
auth = "Basic " + base64.b64encode(f"connor:{password}".encode()).decode()
req = urllib.request.Request(base + path, method=method,
                             headers={"Authorization": auth,
                                      "Content-Type": "application/json",
                                      "User-Agent": "notes-e2e-cold-start/1"},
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

note_body() { # DOC_ID PATH CONTENT DELETED REV -> JSON document body
    local id="$1" path="$2" content="$3" deleted="$4" rev="${5:-}" revjson=""
    [ -n "$rev" ] && revjson="\"_rev\":\"$rev\","
    printf '{"_id":"%s",%s"type":"note","path":"%s","content":%s,"content_hash":"%s","deleted":%s,"updated_at":"2026-01-01T00:00:00Z","edited_by":"e2e-cold-start"}' \
        "$id" "$revjson" "$path" "$(json_escape "$content")" "$(sha "$content")" "$deleted"
}

seed_note() { # DOC_ID PATH CONTENT — a new live server-side note
    couch PUT "/$1" "$(note_body "$1" "$2" "$3" false)" >/dev/null
}

server_set() { # DOC_ID PATH CONTENT — replace the server's copy (new revision)
    local rev
    rev=$(couch GET "/$1" | python3 -c 'import json,sys; print(json.load(sys.stdin)["_rev"])')
    couch PUT "/$1" "$(note_body "$1" "$2" "$3" false "$rev")" >/dev/null
}

server_delete() { # DOC_ID PATH CONTENT — soft-delete tombstone (the desktop sync daemon schema)
    local rev
    rev=$(couch GET "/$1" | python3 -c 'import json,sys; print(json.load(sys.stdin)["_rev"])')
    couch PUT "/$1" "$(note_body "$1" "$2" "$3" true "$rev")" >/dev/null
}

doc_content() { # DOC_ID -> server content
    couch GET "/$1" | python3 -c 'import json,sys; print(json.load(sys.stdin)["content"], end="")'
}

reset_couch() {
    couch DELETE "" >/dev/null 2>&1 || true
    couch PUT "" >/dev/null
    couch PUT "/_design/notes" '{"views":{"by_path":{"map":"function(doc) { if (doc.type === \"note\") emit(doc.path, {_id: doc._id}); }"}}}' >/dev/null
}

content_has() { # HAYSTACK NEEDLE LABEL
    case "$1" in
        *"$2"*) : ;;
        *) echo "e2e: FAIL — $3 missing: $2
--- got ---
$1" >&2; exit 1 ;;
    esac
}

content_lacks() { # HAYSTACK FORBIDDEN LABEL
    case "$1" in
        *"$2"*) echo "e2e: FAIL — $3 must not contain: $2
--- got ---
$1" >&2; exit 1 ;;
        *) : ;;
    esac
}

# ---- on-device helpers ---------------------------------------------------

note_on_disk() { # REL_PATH -> content, or "__FILE_MISSING__"
    adb_e shell "run-as $PKG sh -c 'cat files/notes/$1 2>/dev/null || echo __FILE_MISSING__'" | tr -d '\r'
}

file_missing() { case "$(note_on_disk "$1")" in __FILE_MISSING__*) return 0 ;; *) return 1 ;; esac; }

sync_state() { # FIELD (last_seq | has:<path>) -> value
    adb_e shell "run-as $PKG sh -c 'cat files/notes/.sync_state.json 2>/dev/null'" | tr -d '\r' | \
        python3 -c '
import json, sys
field = sys.argv[1]
try:
    d = json.load(sys.stdin)
except Exception:
    print("__NO_STATE__"); sys.exit()
if field.startswith("has:"):
    print("yes" if field[4:] in d.get("files", {}) else "no")
else:
    print(d.get(field, "__MISSING__"))
' "$1"
}

wait_until() { # SECONDS CMD [ARGS...] — poll until the command exits 0
    local deadline=$((SECONDS + $1)); shift
    while [ "$SECONDS" -lt "$deadline" ]; do
        if "$@" >/dev/null 2>&1; then return 0; fi
        sleep 1
    done
    echo "e2e: FAIL — timed out waiting for: $*" >&2
    exit 1
}

state_has() { [ "$(sync_state "has:$1")" = "yes" ]; }
state_lacks() { [ "$(sync_state "has:$1")" = "no" ]; }
state_is() { [ "$(sync_state last_seq)" = "$1" ]; }
state_moved_past() { [ "$(sync_state last_seq)" != "$1" ]; }
# The home's own snapshot of the tree (what the next cold start paints first).
snapshot_has() { adb_e shell "run-as $PKG sh -c 'grep -q $1 files/notes-tree.snapshot'" >/dev/null 2>&1; }
# A merge that lands markers also writes <note>.conflict.<side>.<ts>.org next
# to the note (kept out of the list by listOrgFiles).
conflict_snapshot_exists() { # NOTE_PATH_WITHOUT_SUFFIX
    adb_e shell "run-as $PKG sh -c 'ls files/notes/$(dirname "$1") 2>/dev/null'" | tr -d '\r' | grep -qF "$(basename "$1").conflict.theirs."
}

sync_hold() {
    adb_e shell am broadcast -n "$PKG/.debugtools.SyncTestReceiver" -a "$REC.SYNC_HOLD" >/dev/null
}
sync_release() {
    adb_e shell "run-as $PKG rm -f files/e2e_sync_hold" >/dev/null 2>&1 || true
    adb_e shell am broadcast -n "$PKG/.debugtools.SyncTestReceiver" -a "$REC.SYNC_RELEASE" >/dev/null
}
# The marker is what keeps a cold start held: NotesApp reads it before the
# engine exists (same place as the e2e_no_sync marker).
hold_marker() {
    adb_e shell "run-as $PKG sh -c 'mkdir -p files && touch files/e2e_sync_hold && test -f files/e2e_sync_hold'"
}

app_pid() { adb_e shell pidof "$PKG" 2>/dev/null | tr -d '\r'; }

assert_absent() { # TEXT
    if e2e_text_on_screen "$1"; then
        echo "e2e: FAIL — unexpected text on screen: $1" >&2
        e2e_dump > "$E2E_OUT/fail-present.xml" || true
        exit 1
    fi
}

ime_shown() { adb_e shell dumpsys input_method 2>/dev/null | tr -d '\r' | grep -q 'mInputShown=true'; }

wait_ime_hidden() {
    local i
    for i in 1 2 3 4 5 6 7 8; do ime_shown || return 0; sleep 0.5; done
    echo "e2e: FAIL — IME still up; refusing to count KEYCODE_BACK" >&2
    exit 1
}

# Logcat is a ring buffer; under load it can roll past the cold start before
# the end of a flow. Keep every phase's slice on disk, and clear the buffer
# before each sync gate change so "the gate engaged" is a count since then,
# not a line left over from an earlier phase.
log_checkpoint() { adb_e logcat -d >> "$E2E_OUT/logcat-$1-all.txt" 2>&1 || true; }
log_reset() { log_checkpoint "$1"; adb_e logcat -c 2>/dev/null || true; }
sync_logged() { # TAG NEEDLE — the sync engine logged NEEDLE since the last log_reset
    local hits
    hits=$(adb_e logcat -d -s CouchSync:I 2>/dev/null | grep -F -- "$2" | head -3) || true
    [ -n "$hits" ] && printf '%s\n' "$hits" >> "$E2E_OUT/couchsync-$1.log"
    [ -n "$hits" ]
}

# KEYCODE_BACK while the IME is up can dismiss the keyboard and the screen
# together; only count a back once the keyboard is gone.
press_back() { wait_ime_hidden; adb_e shell input keyevent KEYCODE_BACK; }

dismiss_keyguard() {
    if adb_e shell dumpsys window 2>/dev/null | grep -q 'isKeyguardShowing=true'; then
        adb_e shell wm dismiss-keyguard >/dev/null 2>&1 || true
        sleep 1
    fi
}

# Fold AVDs often throw "System UI isn't responding" right after boot or a
# posture change; the dialog covers the app and every dump assertion fails.
# The app's own ANR is never dismissed: that is a failure of the app.
dismiss_system_anr() {
    local i
    if e2e_text_on_screen "Notes isn't responding"; then
        echo "e2e: FAIL — the app itself is not responding (ANR dialog on screen)" >&2
        e2e_dump > "$E2E_OUT/fail-app-anr.xml" || true
        exit 1
    fi
    for i in 1 2 3 4 5 6; do
        if e2e_text_on_screen "Notes isn't responding"; then
            echo "e2e: FAIL — the app itself is not responding (ANR dialog on screen)" >&2
            e2e_dump > "$E2E_OUT/fail-app-anr.xml" || true
            exit 1
        fi
        if ! e2e_text_on_screen "isn't responding"; then return 0; fi
        e2e_tap_text "Wait" || true
        sleep 2
    done
    echo "e2e: FAIL — System UI ANR dialog stayed up" >&2
    exit 1
}

# Screenshot the display the app is on (a folded fold AVD's display 0 is
# stale), then require the system status bar icons to contrast with it.
shot() { # NAME
    local name="$1"
    e2e_shot_active_display "$name"
    e2e_assert_status_bar_legible "$E2E_OUT/$name.png" "$name"
}

app_pid_unchanged() { # EXPECTED_PID LABEL
    local now; now=$(app_pid)
    [ -n "$now" ] || { echo "e2e: FAIL — app process gone ($2): crash or restart" >&2; exit 1; }
    [ "$now" = "$1" ] || { echo "e2e: FAIL — app process restarted ($2): $1 -> $now" >&2; exit 1; }
}

no_crash() { # TAG — nothing fatal in the whole flow's logcat
    log_checkpoint "$1"
    if grep -qE "FATAL EXCEPTION|ANR in $PKG|Force finishing activity.*$PKG" "$E2E_OUT/logcat-$1-all.txt"; then
        echo "e2e: FAIL — crash or ANR in logcat ($1): see $E2E_OUT/logcat-$1-all.txt" >&2
        grep -E "FATAL EXCEPTION|ANR in $PKG" "$E2E_OUT/logcat-$1-all.txt" | head -3 >&2
        exit 1
    fi
}

# The list body logs one line per composition (E2E builds only). A cold start
# over a populated cache must compose the whole tree the FIRST time the list
# is composed, and must never compose the empty state before a real listing
# has landed. Which side of the store supplied that first paint (the
# snapshot, or a directory walk that already finished) is timing: on a fast
# device the walk beats the first frame, on a slow one the snapshot does.
# NotesTree logs both durations; the scenario records them.
assert_tree_painted_first() { # TAG MIN_ROWS
    local log="$E2E_OUT/paint-$1.log" first rows
    adb_e logcat -d -s NotesHomePaint:D NotesTree:I > "$log" 2>&1 || true
    first=$(grep -m1 "NotesHomePaint: list " "$log" | sed 's/.*NotesHomePaint: //')
    if [ -z "$first" ]; then
        echo "e2e: FAIL — no NotesHomePaint line after launch (not an -Papp.e2e build?)" >&2
        exit 1
    fi
    echo "e2e: $1 first paint: $first"
    grep -E "NotesTree: cold start" "$log" | sed 's/.*NotesTree: /e2e: '"$1"' /' || true
    case "$first" in
        "list fresh="*" empty=false rows="*) : ;;
        *) echo "e2e: FAIL — the first composed list was empty: $first" >&2; exit 1 ;;
    esac
    rows="${first##*rows=}"
    [ "$rows" -ge "$2" ] || { echo "e2e: FAIL — first paint had $rows rows, expected >= $2: $first" >&2; exit 1; }
    # The empty state may only be composed once a real listing says the vault is empty.
    if grep -q "fresh=false empty=true" "$log"; then
        echo "e2e: FAIL — the empty state was composed before the first listing landed:" >&2
        grep "fresh=false empty=true" "$log" | head -3 >&2
        exit 1
    fi
    # The snapshot was there to paint from (a populated cache existed).
    grep -qE "NotesTree: cold start: snapshot rows=$2 " "$log" || {
        echo "e2e: FAIL — no snapshot of the tree at cold start:" >&2
        grep "NotesTree" "$log" | head -3 >&2
        exit 1
    }
}

# ======================================================================
# One full pass. Fresh app + scratch DB each time, so each posture runs the
# whole sequence from a cold, populated cache.
# ======================================================================
run_flow() { # TAG
    local tag="$1" seq_a seq_e pid i

    # ---------- A. build the real cache: bootstrap the scratch vault ------
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    adb_e shell pm clear "$PKG" >/dev/null
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    reset_couch
    seed_note zzcs-top cstop.org "$TOP"
    seed_note zzcs-alpha "$DIR/$A.org" "$ALPHA_CACHED"
    seed_note zzcs-gamma "$DIR/$G.org" "$GAMMA_CACHED"
    seed_note zzcs-delta "$DIR/$D.org" "$DELTA_CACHED"
    seed_note zzcs-compact "$DIR/$C.org" "$COMPACT_CACHED"
    for i in 1 2 3 4 5 6 7 8; do seed_note "zzcs-f$i" "zzfill/cs$i.org" "$(filler "$i")"; done

    # The first launch after pm clear is slow on a cold pooled AVD (back-nav
    # sees >25s): retry instead of failing.
    for i in 1 2 3; do
        dismiss_keyguard
        dismiss_system_anr
        adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
        e2e_launch "$PKG"
        if e2e_wait_text "New note" 40; then break; fi
        dismiss_system_anr
    done
    e2e_wait_text "New note" 10
    e2e_dismiss_cling || true
    dismiss_system_anr
    e2e_wait_text "$DIR" 60           # bootstrap pull landed
    e2e_wait_text "cstop" 20
    # Fully settled: every cached note tracked, watermark seeded, and the
    # home's own snapshot of the tree written for the next cold start.
    wait_until 60 state_has "$DIR/$A.org"
    wait_until 30 state_has "$DIR/$D.org"
    wait_until 30 snapshot_has "$DIR/$A.org"
    seq_a=$(sync_state last_seq)
    case "$seq_a" in ''|0|__*) echo "e2e: FAIL — no sync watermark after bootstrap (last_seq='$seq_a')" >&2; exit 1 ;; esac
    content_has "$(note_on_disk "$DIR/$A.org")" "CACHED-ALPHA" "cached alpha on disk"
    shot "${tag}-0-bootstrapped-home"
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true

    # ---------- B. the server moves on while the app is stopped -----------
    server_set zzcs-alpha "$DIR/$A.org" "$ALPHA_SYNCED"          # the note to be opened: changed
    seed_note zzcs-beta "$DIR/$EARLY/$B.org" "$BETA_SYNCED"      # a new folder + note
    server_delete zzcs-gamma "$DIR/$G.org" "$GAMMA_CACHED"       # a note removed
    server_delete zzcs-delta "$DIR/$D.org" "$DELTA_CACHED"       # a note renamed elsewhere…
    seed_note zzcs-delta2 "$DIR/$MOVED/$D.org" "$DELTA_MOVED"    # …tombstone + new path
    content_has "$(doc_content zzcs-alpha)" "SYNCED-ALPHA" "server alpha"
    hold_marker || { echo "e2e: FAIL — could not create the sync hold marker" >&2; exit 1; }

    # ---------- 1. cold start, sync held: the cached tree is first --------
    log_reset "$tag"
    adb_e shell "screenrecord --bit-rate 8000000 --time-limit 30 /data/local/tmp/cold-$tag.mp4" >/dev/null 2>&1 &
    local rec=$!
    sleep 1
    dismiss_keyguard
    dismiss_system_anr
    adb_e shell am start -W -n "$PKG/.MainActivity" > "$E2E_OUT/cold-start-$tag.txt" 2>&1
    e2e_wait_text "New note" 60
    e2e_dismiss_cling || true
    dismiss_system_anr
    e2e_wait_text "$DIR" 20
    pid=$(app_pid)
    [ -n "$pid" ] || { echo "e2e: FAIL — app not running after launch" >&2; exit 1; }
    assert_tree_painted_first "$tag" 13
    e2e_assert_text "cstop"
    e2e_assert_below_status_bar "Notes"
    assert_absent "No synced notes"
    # Held: nothing fetched, nothing applied, nothing on disk moved.
    wait_until 10 sync_logged "$tag" "e2e sync hold engaged"
    [ "$(sync_state last_seq)" = "$seq_a" ] || { echo "e2e: FAIL — watermark moved while held ($(sync_state last_seq) != $seq_a)" >&2; exit 1; }
    content_has "$(note_on_disk "$DIR/$A.org")" "CACHED-ALPHA" "alpha on disk while held"
    content_lacks "$(note_on_disk "$DIR/$A.org")" "SYNCED-ALPHA" "alpha on disk while held"
    shot "${tag}-1-cached-home"

    # ---------- 2. navigate the cached tree: folder, note, cached text -----
    e2e_tap_text "$DIR"
    e2e_wait_text "Up one folder" 20
    e2e_wait_text "$A" 15
    e2e_assert_text "$G"
    e2e_assert_text "$D"
    e2e_assert_text "$C"
    assert_absent "$B"
    assert_absent "$MOVED"
    assert_absent "No notes match"
    shot "${tag}-2a-cached-folder"
    e2e_tap_text "$A"
    e2e_wait_text "CACHED-ALPHA" 30
    e2e_assert_text "Edit"
    assert_absent "SYNCED-ALPHA"
    shot "${tag}-2b-cached-note-open"

    # Rapid back / open / back / open, still held.
    press_back
    e2e_wait_text "Up one folder" 20
    e2e_tap_text "$D"
    e2e_wait_text "CACHED-DELTA" 30
    press_back
    e2e_wait_text "Up one folder" 20
    e2e_tap_text "$A"
    e2e_wait_text "CACHED-ALPHA" 30
    [ "$(sync_state last_seq)" = "$seq_a" ] || { echo "e2e: FAIL — watermark moved while held (navigation)" >&2; exit 1; }
    content_has "$(note_on_disk "$DIR/$A.org")" "CACHED-ALPHA" "alpha on disk after navigating, still held"

    # ---------- 3. release: the open note updates in place ----------------
    sync_release
    e2e_wait_text "SYNCED-ALPHA" 60
    e2e_wait_gone "CACHED-ALPHA" 10
    e2e_assert_text "Edit"               # still the note, not the list
    e2e_assert_below_status_bar "$A"
    assert_absent "Up one folder"
    app_pid_unchanged "$pid" "release with a note open"
    wait_until 30 state_moved_past "$seq_a" || { echo "e2e: FAIL — watermark never advanced after release" >&2; exit 1; }
    shot "${tag}-3a-open-note-synced-in-place"
    # The folder under the user: a note gone, one moved, a new folder.
    press_back
    e2e_wait_text "Up one folder" 20
    e2e_wait_text "$MOVED" 20
    e2e_wait_text "$EARLY" 15
    e2e_assert_text "$A"
    e2e_assert_below_status_bar "$DIR"   # the folder they were in, not the root
    assert_absent "$G"
    assert_absent "$D"
    assert_absent "CACHED-ALPHA"
    file_missing "$DIR/$G.org" || { echo "e2e: FAIL — deleted note still on disk" >&2; exit 1; }
    file_missing "$DIR/$D.org" || { echo "e2e: FAIL — moved note's old path still on disk" >&2; exit 1; }
    content_has "$(note_on_disk "$DIR/$MOVED/$D.org")" "MOVED-DELTA" "moved note at its new path"
    shot "${tag}-3b-folder-settled"

    # ---------- 4. the tree changes under the user, in the folder list -----
    log_reset "$tag"
    sync_hold
    wait_until 10 sync_logged "$tag" "e2e sync hold engaged"
    local seq_e; seq_e=$(sync_state last_seq)
    seed_note zzcs-late "$DIR/$L.org" "$LATE_SYNCED"           # appears
    server_delete zzcs-beta "$DIR/$EARLY/$B.org" "$BETA_SYNCED"  # its folder empties
    sleep 3                                                     # let the longpoll fetch it
    assert_absent "$L"                                          # held: not applied
    e2e_assert_text "$EARLY"
    state_is "$seq_e" || { echo "e2e: FAIL — watermark moved while held (tree change)" >&2; exit 1; }
    sync_release
    # A tap made as the sync lands opens the note that was tapped.
    e2e_tap_text "$A"
    e2e_wait_text "SYNCED-ALPHA" 30
    app_pid_unchanged "$pid" "release with the folder list open"
    wait_until 40 state_moved_past "$seq_e" || { echo "e2e: FAIL — watermark never advanced after release" >&2; exit 1; }
    press_back
    e2e_wait_text "$L" 30                                       # reflowed in place
    e2e_wait_gone "$EARLY" 15
    e2e_assert_text "$MOVED"
    e2e_assert_text "$A"
    e2e_assert_below_status_bar "$DIR"                          # still their folder
    assert_absent "This folder is empty"
    shot "${tag}-4-folder-reflowed-in-place"

    # ---------- 5a. edit the note while a sync is in flight: clean merge --
    # The checkbox row is two nodes: the bold "- [ ] " (the tap target) and
    # the item text. "cached todo" alone does not toggle it.
    log_reset "$tag"
    sync_hold
    wait_until 10 sync_logged "$tag" "e2e sync hold engaged"
    local seq_f; seq_f=$(sync_state last_seq)
    server_set zzcs-alpha "$DIR/$A.org" "$ALPHA_REMOTE"       # newer on the server, not pulled
    e2e_tap_text "$A"
    e2e_wait_text "SYNCED-ALPHA" 30
    e2e_assert_text "- [ ] "
    e2e_assert_text "cached todo"
    assert_absent "REMOTE-APPEND"
    state_is "$seq_f" || { echo "e2e: FAIL — watermark moved while held (edit)" >&2; exit 1; }
    e2e_tap_text "- [ ] "                                     # immediate save + push
    e2e_wait_text "- [X] " 30
    # The push meets the newer revision, merges, and the open view is told.
    e2e_wait_text "REMOTE-APPEND" 60
    e2e_assert_text "- [X] "
    assert_absent "$MARKERS"
    app_pid_unchanged "$pid" "edit during sync"
    local server; server=$(doc_content zzcs-alpha)
    content_has "$server" "REMOTE-APPEND" "server alpha after the merge"
    content_has "$server" "[X] cached todo" "server alpha after the merge"
    content_lacks "$server" "<<<<<<<" "server alpha after the merge"
    local disk; disk=$(note_on_disk "$DIR/$A.org")
    content_has "$disk" "[X] cached todo" "alpha on disk after the merge"
    content_has "$disk" "REMOTE-APPEND" "alpha on disk after the merge"
    shot "${tag}-5a-edit-merged-while-held"
    # The batch fetched before that push is behind the device now: applying
    # it must not roll the file back, so every sample keeps the edit.
    sync_release
    wait_until 40 state_moved_past "$seq_f" || { echo "e2e: FAIL — watermark never advanced after release" >&2; exit 1; }
    for i in 1 2 3 4 5 6; do
        content_has "$(note_on_disk "$DIR/$A.org")" "[X] cached todo" "alpha on disk after the stale batch landed (sample $i)"
        sleep 0.3
    done
    wait_until 10 sync_logged "$tag" "skipping stale change for $DIR/$A.org"
    e2e_assert_text "- [X] "
    e2e_assert_text "REMOTE-APPEND"
    app_pid_unchanged "$pid" "release after the edit"
    shot "${tag}-5b-edit-survives-sync-landing"

    # ---------- 5c. same race on a compact note: the conflict is shown -----
    press_back
    e2e_wait_text "Up one folder" 20
    log_reset "$tag"
    sync_hold
    wait_until 10 sync_logged "$tag" "e2e sync hold engaged"
    local seq_h; seq_h=$(sync_state last_seq)
    server_set zzcs-compact "$DIR/$C.org" "$COMPACT_REMOTE"
    e2e_tap_text "$C"
    e2e_wait_text "COMPACT-CACHED" 30
    e2e_assert_text "- [ ] "
    assert_absent "REMOTE-TAIL"
    state_is "$seq_h" || { echo "e2e: FAIL — watermark moved while held (compact edit)" >&2; exit 1; }
    e2e_tap_text "- [ ] "
    # Existing conflict behavior, now visible at once in the open note:
    # markers holding both sides, and the remote copy snapshotted next to it.
    e2e_wait_text "$MARKERS" 60
    e2e_assert_text "compact todo"
    e2e_assert_text "REMOTE-TAIL"
    app_pid_unchanged "$pid" "conflicting edit during sync"
    wait_until 10 conflict_snapshot_exists "$DIR/$C" \
        || { echo "e2e: FAIL — no .conflict snapshot of the remote copy" >&2; exit 1; }
    server=$(doc_content zzcs-compact)
    content_has "$server" "<<<<<<< (ours)" "server compact after the merge"
    content_has "$server" "compact todo" "server compact after the merge"
    content_has "$server" "REMOTE-TAIL" "server compact after the merge"
    shot "${tag}-5c-conflict-shown-in-open-note"
    sync_release
    wait_until 40 state_moved_past "$seq_h" || { echo "e2e: FAIL — watermark never advanced after release" >&2; exit 1; }
    wait_until 10 sync_logged "$tag" "skipping stale change for $DIR/$C.org"
    e2e_assert_text "$MARKERS"
    e2e_assert_text "REMOTE-TAIL"
    app_pid_unchanged "$pid" "release after the conflicting edit"

    # ---------- 6. the open note is deleted by the sync -------------------
    log_reset "$tag"
    sync_hold
    wait_until 10 sync_logged "$tag" "e2e sync hold engaged"
    local seq_g; seq_g=$(sync_state last_seq)
    server_delete zzcs-compact "$DIR/$C.org" "$(doc_content zzcs-compact)"
    sleep 3
    e2e_assert_text "REMOTE-TAIL"                             # held: the note is still shown
    state_is "$seq_g" || { echo "e2e: FAIL — watermark moved while held (delete)" >&2; exit 1; }
    sync_release
    e2e_wait_text "not on this device" 60
    e2e_assert_text "Edit"                                     # the view is not yanked away
    e2e_assert_below_status_bar "$C"
    assert_absent "Up one folder"
    e2e_wait_gone "REMOTE-TAIL" 10
    app_pid_unchanged "$pid" "release deleting the open note"
    wait_until 30 state_moved_past "$seq_g" || { echo "e2e: FAIL — watermark never advanced after release" >&2; exit 1; }
    file_missing "$DIR/$C.org" || { echo "e2e: FAIL — deleted note still on disk" >&2; exit 1; }
    wait_until 20 state_lacks "$DIR/$C.org"
    shot "${tag}-6-open-note-deleted"
    press_back
    e2e_wait_text "Up one folder" 20
    assert_absent "$C"
    e2e_assert_text "$L"
    e2e_assert_text "$A"
    shot "${tag}-6b-back-to-folder"

    no_crash "$tag"
    wait "$rec" 2>/dev/null || true
    adb_e pull "/data/local/tmp/cold-$tag.mp4" "$E2E_OUT/cold-$tag.mp4" >/dev/null 2>&1 || true
    adb_e shell "run-as $PKG cat files/notes-tree.snapshot" 2>/dev/null | tr -d '\r' > "$E2E_OUT/notes-tree-$tag.txt" || true
    log_reset "$tag"
    echo "e2e: $tag cold-start-cache OK"
}

# ---- entry ---------------------------------------------------------------

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell cmd wifi set-wifi-enabled enabled >/dev/null 2>&1 || true

STATE=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
AVD_NAME=$(adb_e emu avd name 2>/dev/null | head -1 | tr -d '\r')
if [ -n "$STATE" ] && [[ "$AVD_NAME" == *fold* ]]; then
    e2e_set_posture OPENED
    dismiss_keyguard
    dismiss_system_anr
    run_flow unfolded
    e2e_set_posture CLOSED
    CLOSED=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
    [ "$CLOSED" = "0" ] || { echo "e2e: FAIL — device did not fold (state=${CLOSED:-none})" >&2; exit 1; }
    dismiss_keyguard
    dismiss_system_anr
    run_flow folded
    e2e_set_posture OPENED
else
    run_flow phone
fi
