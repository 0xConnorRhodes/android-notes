#!/usr/bin/env bash
# notes agenda-tap-after-done — a state change keeps landing right after a
# state change, and while the task list is refreshing.
#
# Connor, 2026-11-28 06:15 (v115): Agenda with a note open in the reader,
# he cycles one task to DONE (count 244 -> 243), and from then on swiping
# the state of other rows often does nothing: the row stays, the count does
# not move. Several swipes on one task never take; a later one removes a
# different task.
#
# Cause: every Agenda edit re-serializes the WHOLE note, and the serializer
# normalizes spacing, so the first edit moves every later headline's line
# (161 of the 180 notes with tasks do not round-trip). The list still held
# the pre-edit (path, line) until its re-scan landed, and a swipe in that
# window looked the stale line up in the rewritten file: no headline there
# (dropped, silently) or a different one (cycled THAT). Rows were also keyed
# by line, so the re-scan rebuilt every row under the finger mid-gesture.
# Fix: tasks are found by what the headline is (level, title, tags, ordinal
# + last line), rows are keyed by that identity, and edits are serialized
# read-modify-writes (NoteEdits).
#
# Per posture (folded + unfolded, with status-bar legibility shots):
#   A. one swipe, verified alone: the row leaves, the count drops, and on
#      disk exactly that heading changed.
#   B. three swipes in quick succession across two notes, fired from one
#      shell with no wait (each lands before the previous re-scan can): all
#      three apply, each exactly once, nothing else moves.
#   C. the recording's shape: a note open in the reader; swipe a heading in
#      the READER pane, then immediately a row in the list below: both land.
#   After every phase the on-disk headlines are compared with the seeded
#   ones: same headlines, exactly the swiped ones DONE.
#
# The vault carries ~6000 filler notes so a re-scan takes about as long as
# on the phone (the stale window the bug needs). E2E_AGENDA_FILLER overrides.
# Sync stays off (e2e_no_sync) so the seeded notes never reach CouchDB.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
N1=zzagendatap
N2=zzagendatap2
FILLER="${E2E_AGENDA_FILLER:-6000}"
LOGCAT="$E2E_OUT/logcat.txt"
LOGPID=""

fail() { echo "e2e: FAIL - $1" >&2; e2e_dump > "$E2E_OUT/fail.xml" 2>/dev/null || true; exit 1; }

# The filler vault is this scenario's alone: left in place it slows every
# later scenario in the same run (the home list opened a note on what
# agenda-tab-swipe meant as a tab swipe, and schedule-deadline could not
# type a time). Removed on every exit, pass or fail.
cleanup_vault() {
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    adb_e shell "run-as $PKG sh -c 'rm -rf files/notes/zzfiller files/notes/$N1.org files/notes/$N2.org'" >/dev/null 2>&1 || true
}
trap cleanup_vault EXIT

posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
set_posture() { # fold|unfold — no-op on a flat AVD; retries the flip
    local want="$1" cur target attempt waited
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

shot() { # NAME — fold-safe screenshot + status-bar legibility
    e2e_screenshot_matching_display "$1"
    e2e_assert_status_bar_legible "$E2E_OUT/$1.png" "$1" || fail "status bar illegible in $1"
}

# The two fixture notes, in the shape Emacs writes them (blank lines between
# sections, lower-case #+title), which the serializer rewrites on the first
# edit — so the first state change moves the other tasks' lines.
note1() { cat <<'ORG'
#+title: Agenda tap after done

* TODO Alpha task
alpha body line

** Plain section

*** DONE buy milk
*** TODO buy milk

* TODO Gamma task

* TODO Epsilon task
epsilon body
ORG
}
note2() { cat <<'ORG'
#+title: Second note

* TODO Beta task

* TODO Zeta task
ORG
}

seed_vault() {
    local tmp
    tmp=$(mktemp -d)
    mkdir -p "$tmp/notes/zzfiller"
    note1 > "$tmp/notes/$N1.org"
    note2 > "$tmp/notes/$N2.org"
    python3 - "$tmp/notes/zzfiller" "$FILLER" <<'PY'
import sys
d, n = sys.argv[1], int(sys.argv[2])
for i in range(n):
    with open(f"{d}/f{i:05}.org", "w") as f:
        f.write(f"#+title: filler {i}\n\n* Filler {i}\nno tasks here\n")
PY
    tar -C "$tmp" -czf "$tmp/vault.tgz" notes
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    sleep 1
    adb_e shell "run-as $PKG sh -c 'mkdir -p files && rm -rf files/notes'"
    adb_e shell "run-as $PKG sh -c 'cat > files/vault.tgz'" < "$tmp/vault.tgz" || fail "stage vault"
    adb_e shell "run-as $PKG sh -c 'cd files && tar -xzf vault.tgz && rm -f vault.tgz'" || fail "extract vault"
    local n
    n=$(adb_e shell "run-as $PKG sh -c 'find files/notes -name \"*.org\" | wc -l'" | tr -dc '0-9')
    echo "e2e: seeded $n org files into files/notes"
    [ "${n:-0}" -eq $((FILLER + 2)) ] || fail "vault seed count $n != $((FILLER + 2))"
    rm -rf "$tmp"
}

# Every headline in the org text on stdin as "stars|keyword-or-dash|title"
# (tags dropped), sorted — the same function for the seeded text and the
# file on disk, so the two compare like for like.
text_states() {
    python3 -c '
import re, sys
for raw in sys.stdin.read().splitlines():
    m = re.match(r"^(\*+)\s+(?:(TODO|NEXT|DONE)\s+)?(.*?)\s*(?::[\w@:-]+:)?$", raw)
    if m:
        print("|".join([m.group(1), m.group(2) or "-", m.group(3).strip()]))
' | sort
}

disk_states() { # NOTE
    # exec-out: raw bytes, no pty CRs, and nothing forwarded from this
    # script's stdin to the device `cat` (adb shell v2 forwards stdin).
    adb_e exec-out "run-as $PKG cat files/notes/$1.org" </dev/null | text_states
}

# True when AFTER ($2) is BEFORE ($1) with exactly the listed titles
# cycled from TODO to DONE and every other headline byte-identical. Both
# files come from [text_states].
states_ok() { # BEFORE_FILE AFTER_FILE TITLE...
    python3 - "$@" <<'PY'
import sys
def load(text):
    # Both sides are sorted, so the nth same-worded headline on one is the
    # nth on the other (a DONE and a TODO "buy milk" in the fixture).
    seen, out = {}, {}
    for line in text.splitlines():
        stars, kw, title = line.split("|", 2)
        n = seen.get((stars, title), 0)
        seen[(stars, title)] = n + 1
        out[(stars, title, n)] = kw
    return out
before = load(open(sys.argv[1]).read())
after = load(open(sys.argv[2]).read())
want = sys.argv[3:]
bad = []
if set(before) != set(after):
    bad.append(f"headlines changed: only before={sorted(set(before) - set(after))} only after={sorted(set(after) - set(before))}")
for key in sorted(set(before) & set(after)):
    kw = before[key]
    expected = "DONE" if key[1] in want else kw
    if after[key] != expected:
        bad.append(f"{key[0]} {key[1]}: {kw} -> {after[key]}, expected {expected}")
for title in want:
    if not any(k[1] == title for k in after):
        bad.append(f"missing: {title}")
if bad:
    print("\n".join(bad)); sys.exit(1)
PY
}

# The header's count text ("…" while a scan runs), "" when not on screen.
agenda_count() {
    e2e_dump | python3 -c '
import re, sys
nodes = []
for m in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    tag = m.group(0)
    t = re.search(r" text=\"([^\"]*)\"", tag)
    b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if t and b:
        x1, y1, x2, y2 = map(int, b.groups())
        nodes.append((t.group(1), x1, y1, y2))
titles = [n for n in nodes if n[0] == "Agenda"]
if not titles:
    sys.exit(0)
hx, hy = titles[0][1], (titles[0][2] + titles[0][3]) / 2
for t, x1, y1, y2 in nodes:
    if re.fullmatch(r"[0-9…]+", t) and x1 > hx and abs((y1 + y2) / 2 - hy) < (y2 - y1):
        print(t); break
'
}

wait_count() { # N TIMEOUT_S
    local deadline=$(( $(date +%s) + $2 )) c
    while [ "$(date +%s)" -lt "$deadline" ]; do
        c=$(agenda_count)
        [ "$c" = "$1" ] && return 0
        sleep 0.5
    done
    echo "e2e: header count is \"$(agenda_count)\", expected $1" >&2
    return 1
}

# Bounds ("x1 y1 x2 y2") of EVERY node whose text/content-desc contains $1,
# in dump order (top of the screen first): line 1 is a reader-pane heading
# in split mode, the last line the list row below it.
matching_bounds() { # SUBSTRING
    e2e_dump | E2E_TARGET="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read()
target = os.environ["E2E_TARGET"]
out = []
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    dm = re.search(r"content-desc=\"([^\"]*)\"", tag)
    if not any(target in v for v in (tm and tm.group(1), dm and dm.group(1)) if v):
        continue
    bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if bm:
        out.append(" ".join(bm.groups()))
print("\n".join(out))
'
}

row_y() { # BOUNDS_LINE -> the row's vertical center
    local x1 y1 x2 y2
    [ -n "${1:-}" ] || { echo "e2e: row_y: no bounds" >&2; return 1; }
    read -r x1 y1 x2 y2 <<< "$1"; echo $(((y1 + y2) / 2))
}

# One device shell, N swipes back to back: each starts as soon as the
# previous one's 400 ms drag ends — about 450 ms apart, so each lands while
# the previous edit's re-scan is still running. 400 ms, not less: on a
# loaded host the guest can drop every MOVE of a short swipe and hand the
# app DOWN at one x and UP at another, which the row's click takes as a tap
# (it opens the reader) — seen once with two emulators and a 68 s cold scan.
swipe_right_at() { # Y [Y...]
    local w; read -r w _ <<< "$(e2e_disp_size)"
    local cmd="" y
    for y in "$@"; do cmd+="input swipe $((w * 12 / 100)) $y $((w * 78 / 100)) $y 400;"; done
    adb_e shell "$cmd"
}

# A swipe that arrived as a tap opens the reader pane; say so rather than
# blaming the edit path.
assert_no_accidental_split() { # TAG PHASE
    if e2e_text_on_screen "Close split"; then
        e2e_dump > "$E2E_OUT/$1/accidental-split-$2.xml" 2>/dev/null || true
        fail "$1: a swipe in $2 registered as a tap and opened the reader (input collapsed under load)"
    fi
}

# Poll until NOTE on disk stops changing (the last write landed), then
# save its states to OUT_FILE.
disk_settled() { # NOTE TIMEOUT_S OUT_FILE
    local deadline=$(( $(date +%s) + $2 )) a b
    a=$(disk_states "$1")
    while [ "$(date +%s)" -lt "$deadline" ]; do
        sleep 1
        b=$(disk_states "$1")
        if [ "$a" = "$b" ] && [ -n "$b" ]; then printf '%s\n' "$b" > "$3"; return 0; fi
        a="$b"
    done
    echo "e2e: $1 did not settle on disk" >&2; return 1
}

run_flow() { # TAG
    local tag="$1" before1 before2 bounds y
    mkdir -p "$E2E_OUT/$tag"
    before1="$E2E_OUT/$tag/before1.txt"; before2="$E2E_OUT/$tag/before2.txt"
    note1 | text_states > "$before1"
    note2 | text_states > "$before2"

    seed_vault
    adb_e logcat -c 2>/dev/null || true
    adb_e logcat -v threadtime > "$LOGCAT" 2>&1 &
    LOGPID=$!
    sleep 0.5
    e2e_launch "$PKG" || fail "launch"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    e2e_wait_text "New note" 120 || fail "$tag: notes home did not appear"
    e2e_dismiss_cling || true
    sleep 1

    echo "e2e: [$tag] Agenda list with the six seeded tasks"
    e2e_tap_text "Agenda" || fail "$tag: Agenda tab not tappable"
    e2e_wait_text "Beta task" 180 || fail "$tag: agenda task did not appear"
    wait_count 6 120 || fail "$tag: header never settled on 6"
    e2e_wait_text "Epsilon task" 20 || fail "$tag: Epsilon task not listed"
    shot "$tag-01-agenda-list"

    echo "e2e: [$tag] A: one swipe on Gamma, verified on its own"
    y=$(row_y "$(matching_bounds "Gamma task" | head -1)")
    swipe_right_at "$y"
    wait_count 5 30 || fail "$tag: count did not drop to 5 after Gamma"
    e2e_wait_gone "Gamma task" 15 || fail "$tag: Gamma row did not leave"
    disk_settled "$N1" 20 "$E2E_OUT/$tag/after-A.txt" || fail "$tag: A: disk never settled"
    states_ok "$before1" "$E2E_OUT/$tag/after-A.txt" "Gamma task" || fail "$tag: A: disk does not show exactly Gamma DONE"
    echo "e2e: [$tag] A: Gamma DONE on disk, nothing else changed"

    echo "e2e: [$tag] B: three swipes back to back across both notes"
    # Row centers from ONE dump: the list re-sorts/re-keys after every edit.
    local ys=()
    for t in "Beta task" "Zeta task" "Alpha task"; do
        y=$(row_y "$(matching_bounds "$t" | tail -1)") || fail "$tag: row not found: $t"
        ys+=("$y")
    done
    swipe_right_at "${ys[@]}"
    assert_no_accidental_split "$tag" B
    wait_count 2 60 || fail "$tag: count did not reach 2 after three swipes"
    e2e_wait_gone "Beta task" 15 || fail "$tag: Beta row did not leave"
    e2e_wait_gone "Zeta task" 15 || fail "$tag: Zeta row did not leave"
    e2e_wait_gone "Alpha task" 15 || fail "$tag: Alpha row did not leave"
    disk_settled "$N1" 20 "$E2E_OUT/$tag/after-B1.txt" || fail "$tag: B: note 1 never settled"
    disk_settled "$N2" 20 "$E2E_OUT/$tag/after-B2.txt" || fail "$tag: B: note 2 never settled"
    states_ok "$before1" "$E2E_OUT/$tag/after-B1.txt" "Gamma task" "Alpha task" || fail "$tag: B: note 1 on disk"
    states_ok "$before2" "$E2E_OUT/$tag/after-B2.txt" "Beta task" "Zeta task" || fail "$tag: B: note 2 on disk"
    e2e_wait_text "buy milk" 10 || fail "$tag: buy milk not listed"
    e2e_wait_text "Epsilon task" 10 || fail "$tag: Epsilon not listed"
    shot "$tag-02-after-three-swipes"
    echo "e2e: [$tag] B: Beta, Zeta and Alpha DONE on disk, each exactly once"

    echo "e2e: [$tag] C: reader open, then a heading swipe followed at once by a row swipe"
    e2e_tap_text_substring "buy milk" || fail "$tag: buy milk row not tappable"
    e2e_wait_text "Close split" 20 || fail "$tag: reader split did not open"
    e2e_wait_text "$N1.org" 20 || fail "$tag: reader did not open $N1"
    sleep 1
    # Epsilon's heading in the reader pane is the FIRST match on screen;
    # buy milk's row in the list under it is the LAST.
    y=$(row_y "$(matching_bounds "Epsilon task" | head -1)") || fail "$tag: Epsilon heading not in reader"
    local yrow; yrow=$(row_y "$(matching_bounds "buy milk" | tail -1)") || fail "$tag: buy milk row not in list"
    shot "$tag-03-split-before"
    swipe_right_at "$y" "$yrow"
    wait_count 0 60 || fail "$tag: count did not reach 0"
    e2e_wait_text "No TODO items." 15 || fail "$tag: list pane did not empty"
    disk_settled "$N1" 20 "$E2E_OUT/$tag/after-C.txt" || fail "$tag: C: note 1 never settled"
    states_ok "$before1" "$E2E_OUT/$tag/after-C.txt" "Gamma task" "Alpha task" "buy milk" "Epsilon task" || fail "$tag: C: note 1 on disk"
    shot "$tag-04-split-after"
    e2e_tap_text "Close split" || fail "$tag: Close split not tappable"
    e2e_wait_text "No TODO items." 10 || fail "$tag: empty list message missing"
    shot "$tag-05-list-empty"
    echo "e2e: [$tag] C: reader Epsilon and row buy milk DONE on disk"

    # Every tap applied: the view model logs (and toasts) a miss or a failed
    # write, and neither belongs in a passing run.
    if grep -q "agenda edit:" "$LOGCAT"; then
        grep "agenda edit:" "$LOGCAT" >&2
        fail "$tag: an agenda edit did not apply"
    fi
    kill "$LOGPID" 2>/dev/null || true; LOGPID=""
    { grep -oE "agenda_scan_ms=[0-9]+ files=[0-9]+ cached=[0-9]+ gated=[0-9]+ parsed=[0-9]+" "$LOGCAT" || true; } \
        | sed "s/^/$tag: /" | tail -12
    echo "e2e: [$tag] flow complete"
}

e2e_disable_app_sync "$PKG"
adb_e logcat -c 2>/dev/null || true
sleep 3

IS_FOLD=$(adb_e emu avd name 2>/dev/null | tr -d '\r' | head -1 | grep -c fold || true)
if [ "$IS_FOLD" = "1" ]; then
    set_posture unfold || exit 1
    run_flow unfolded
    set_posture fold || exit 1
    run_flow folded
    set_posture unfold || true
else
    run_flow phone
fi

sleep 1
if adb_e logcat -d 2>/dev/null | grep -q "FATAL EXCEPTION"; then
    adb_e logcat -d | grep -A 30 "FATAL EXCEPTION" | head -60 >&2
    fail "FATAL EXCEPTION in logcat"
fi

echo "notes agenda-tap-after-done: OK"
