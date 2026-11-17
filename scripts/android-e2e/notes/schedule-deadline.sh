#!/usr/bin/env bash
# notes schedule-deadline — per-heading Schedule overlay: write/read rules
# exercised end to end against the real file on disk, in BOTH fold postures.
#
# Run on the fold AVD (real device profile, posture support):
#   scripts/bin/android-e2e notes schedule-deadline --device-class fold
# Skips on a non-foldable AVD (no posture support there).
#
# Covers the settled spec:
#   - swipe-left menu → "Schedule" entry next to Refile, on every heading
#   - overlay opens on the Scheduled side; Scheduled/Deadline toggle; both
#     set in one visit; switching sides preserves the other pick
#   - calendar date picker; date only → `SCHEDULED: <YYYY-MM-DD Ddd>`;
#     time via the clock dialog → `... HH:MM`
#   - deadline warning days → `-Nd` suffix + "Warning starts" preview;
#     field prefilled from an Emacs-set `-Nd`, carried when unchanged
#   - repeater (+1w) and time preserved on a date change
#   - CLOSED on the planning line left alone
#   - bare heading gains TODO; existing keyword kept
#   - folded leg runs the full flow; unfolded leg re-checks layout + one
#     insert; fold→unfold→fold cycle screenshots with status-bar legibility
#
# The seeded note stays on-device via the e2e_no_sync opt-out marker
# (SyncOptOut) — NEVER remove that call. See
# apps/android/notes/$home_repo/apps/android/learnings/e2e-seeded-daily-note-clobbered-prod.md.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"
NAME=zzsched

seed_note() {
    local tmp b64
    tmp=$(mktemp)
    cat > "$tmp" <<'ORG'
#+title: Sched E2E
* sd bare
some body
* sd keyword kept
some body
* sd planned task
SCHEDULED: <2026-01-05 Mon 09:30 +1w>
body under planned
* sd closed
DEADLINE: <2026-01-10 Fri -3d>  CLOSED: [2026-01-02 Thu 08:00]
ORG
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NAME}.org'"
}

note_on_disk() {
    adb_e shell "run-as $PKG cat files/notes/${NAME}.org" | tr -d '\r'
}

assert_line() { # GREP_PATTERN LABEL — the seeded note on disk must match
    local pat="$1" label="$2" disk
    disk=$(note_on_disk)
    if ! echo "$disk" | grep -qF -- "$pat"; then
        echo "e2e: FAIL — $label: pattern not on disk: $pat" >&2
        echo "--- disk ---" >&2; echo "$disk" >&2
        e2e_screenshot fail-disk-"$3"
        exit 1
    fi
    echo "e2e: ok — $label"
}

# --- row targeting (substring variants; headline rows dump as full lines) --
row_bounds() { # SUBSTRING — "x1 y1 x2 y2" of the first node containing it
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

row_center() { local x1 y1 x2 y2; read -r x1 y1 x2 y2 <<< "$(row_bounds "$1")"; echo $(((x1+x2)/2)) $(((y1+y2)/2)); }

swipe_left_on() { # TEXT — reveal the heading menu pane
    local sy
    read -r _ y1 _ y2 <<< "$(row_bounds "$1")"
    sy=$(((y1 + y2) / 2))
    local w h
    read -r w h <<< "$(adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | tr -d '\r' | tr x ' ')"
    adb_e shell input swipe "$((w - 80))" "$sy" "$((w - 560))" "$sy" 260
}

# Tap an item in the OPEN popup menu / dialog, retrying through the
# popup-focus race (input tap can dismiss a just-opened popup).
tap_retry() { # TEXT [REOPEN]
    local text="$1" reopen="$2" attempt mx my
    for attempt in 1 2 3; do
        if row_bounds "$text" >/dev/null 2>&1; then
            read -r mx my <<< "$(row_center "$text")"
            adb_e shell input tap "$mx" "$my"
            sleep 1
            if ! row_bounds "$text" >/dev/null 2>&1; then return 0; fi  # gone = tapped
        fi
        [ -n "$reopen" ] && $reopen
        sleep 1
    done
    echo "e2e: could not tap: $text" >&2
    e2e_screenshot fail-tap
    exit 1
}

open_schedule_menu() { # TEXT — swipe left, wait for menu with Schedule entry
    swipe_left_on "$1"
    e2e_wait_text "Schedule" 10
}

# Open the overlay for a heading (menu → Schedule). Retry through races.
# Success = the sheet's Insert button on screen — NOT the disappearance of
# the menu item ("Schedule" substring-matches the sheet's "Scheduled" toggle,
# so a gone-the-item check would never fire).
open_schedule_overlay() { # TEXT
    local attempt mx my
    for attempt in 1 2 3; do
        open_schedule_menu "$1" || { sleep 1; continue; }
        if read -r mx my <<< "$(row_center 'Schedule')"; then
            adb_e shell input tap "$mx" "$my"
            sleep 1
            if row_bounds 'Insert' >/dev/null 2>&1; then return 0; fi
        fi
        sleep 1
    done
    echo "e2e: overlay did not open for: $1" >&2
    e2e_screenshot fail-overlay-open
    exit 1
}

# --- calendar dialog --------------------------------------------------------
today_parts() { adb_e shell date +%Y-%m-%d | tr -d '\r'; }

pick_day_via_calendar() { # DAY — tap the day cell in the OPEN date dialog
    local day="$1"
    local x1 y1 x2 y2
    for _ in 1 2 3; do
        if read -r x1 y1 x2 y2 <<< "$(e2e_dump | E2E_DAY="$day" python3 -c '
import os, re, sys
xml = sys.stdin.read()
day = os.environ["E2E_DAY"]
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    if (tm and tm.group(1)) == day:
        cm = re.search(r"clickable=\"true\"", tag)
        if not cm: continue
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
        if bm:
            print(" ".join(bm.groups())); sys.exit(0)
sys.exit("day cell not found")
')"; then
            adb_e shell input tap $(((x1+x2)/2)) $(((y1+y2)/2))
            sleep 1
            return 0
        fi
        sleep 1
    done
    echo "e2e: calendar day not tappable: $day" >&2
    e2e_screenshot fail-calendar
    exit 1
}

set_time_0930() { # in the OPEN time dialog: text input mode → 09:30 → OK
    local attempt x1 y1 x2 y2
    for attempt in 1 2 3; do
        if e2e_dump | grep -q "Switch to text input"; then
            e2e_tap_text_substring "Switch to text input" || true
            sleep 1
        fi
        # Text input mode: hour field focused (select-all) → type 09, it
        # auto-advances to minutes → type 30. Clock mode fallback: tap 9/30.
        if row_bounds "minute" >/dev/null 2>&1 || e2e_dump | grep -q 'class="android.widget.EditText"'; then
            adb_e shell input text "09"
            sleep 1
            adb_e shell input text "30"
            sleep 1
            if e2e_dump | grep -qE 'text="Done"|text="OK"'; then
                if row_bounds "Done" >/dev/null 2>&1; then tap_retry "Done"; else tap_retry "OK"; fi
                sleep 1
                return 0
            fi
        fi
        # Clock-mode fallback: tap the hour 9, then minutes 30, then OK.
        if e2e_dump | grep -q 'text="9"'; then
            e2e_tap_text "9"; sleep 1
            e2e_tap_text "30"; sleep 1
            tap_retry "OK"
            sleep 1
            return 0
        fi
        sleep 1
    done
    echo "e2e: could not set time" >&2
    e2e_screenshot fail-timepicker
    exit 1
}

tap_warning_field_and_type() { # DIGITS — the sheet's only EditText
    local digits="$1" x1 y1 x2 y2
    read -r x1 y1 x2 y2 <<< "$(e2e_dump | E2E_CLS=EditText python3 -c '
import os, re, sys
xml = sys.stdin.read()
cls = os.environ["E2E_CLS"]
for node in re.finditer(r"<node [^>]*>", xml):
    if cls in node.group(0):
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node.group(0))
        if bm:
            print(" ".join(bm.groups())); sys.exit(0)
sys.exit("no EditText")
')"
    adb_e shell input tap $(((x1+x2)/2)) $(((y1+y2)/2))
    sleep 1
    adb_e shell input text "$digits"
    sleep 1
}

# --- posture helpers ---------------------------------------------------------
wm_size() { adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | tr -d '\r'; }

wait_size() { # WxH — wait for the display resize to land
    local want="$1" i got
    for i in $(seq 1 30); do
        got=$(wm_size)
        [ "$got" = "$want" ] && return 0
        sleep 1
    done
    echo "e2e: display never reached $want (stuck at ${got:-none})" >&2
    exit 1
}

# Screenshot the display the app is ON (folded plain screencap grabs a stale
# display-0 buffer — see muse_launcher/02-fold.sh and podcasts/30-fold).
shot_this_display() { # NAME
    local name="$1" want f
    want=$(wm_size)
    adb_e shell "rm -f /data/local/tmp/e2e_cap*.png" >/dev/null 2>&1 || true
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
    with open(p, "rb") as f:
        head = f.read(24)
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
    [ -f "$E2E_OUT/$name.png" ] && e2e_assert_status_bar_legible "$E2E_OUT/$name.png" "$name"
}

open_note() { # land on the seeded document from wherever the app is
    # Launch FIRST (empty home on fresh userdata), then seed, then relaunch —
    # mirrors refile-heading. The home list rows show FILENAMES, not the
    # #+title, so target "zzsched" and tap via the "name · date" supporting
    # text (the row itself dumps as "zzsched").
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG/.MainActivity"
    e2e_dismiss_cling
    e2e_wait_text "New note" 30
    seed_note
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG/.MainActivity"
    e2e_wait_text "zzsched" 20
    sleep 1
    local mx my
    read -r mx my <<< "$(row_center '.org ·')"
    adb_e shell input tap "$mx" "$my"
    e2e_wait_text "sd bare" 20
}

# ===========================================================================
echo "e2e: scenario schedule-deadline starting"
# Clean start: a failed earlier run must not leave size overrides stuck.
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
# Pre-grant: the agenda-reminder permission prompt would otherwise cover
# every dump on a fresh pooled-AVD userdata overlay (skill convention).
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

STATE=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
if [ -z "$STATE" ]; then
    echo "e2e: no foldable posture on this AVD — skipping (use --device-class fold)"
    exit 0
fi

read -r YEAR MONTH DAY <<< "$(today_parts | tr '-' ' ')"
# Target day ≠ today (the dialog header shows today's date; avoid a second
# node with the same text), within the month.
TODAY=$((10#$DAY))
PICK=$(( TODAY == 15 ? 16 : 15 ))
PICK2=$(( TODAY == 16 ? 17 : 16 ))
PICK3=$(( TODAY == 17 ? 18 : 17 ))
DOW=$(date -d "$YEAR-$MONTH-$PICK" +%a)
DOW2=$(date -d "$YEAR-$MONTH-$PICK2" +%a)
DOW3=$(date -d "$YEAR-$MONTH-$PICK3" +%a)

seed_note

# --- FOLDED leg -------------------------------------------------------------
echo "e2e: folding for leg 1"
adb_e emu fold >/dev/null 2>&1
wait_size "1080x2424"
sleep 2

open_note
shot_this_display 01-doc-folded
assert_line "* sd bare" "seed intact: bare heading" 1

# Menu shows Schedule next to Refile on a bare heading.
open_schedule_menu "sd bare"
e2e_assert_text "Refile" 5
shot_this_display 02-menu-folded
open_schedule_overlay "sd bare"
e2e_wait_text "Insert" 10
e2e_assert_text "Scheduled" 5
e2e_assert_text "Deadline" 5
shot_this_display 03-overlay-scheduled-empty-folded

# Pick the date via the calendar; preview shows the date-only line.
e2e_tap_text_substring "Pick date"
e2e_wait_text "OK" 10
pick_day_via_calendar "$PICK"
sleep 1
e2e_assert_text "SCHEDULED: <$YEAR-$MONTH-$PICK $DOW>" 10
shot_this_display 04-overlay-scheduled-picked-folded

# Switch to Deadline: the scheduled pick must survive the side switch.
e2e_tap_text "Deadline"
sleep 1
e2e_assert_text "SCHEDULED: <$YEAR-$MONTH-$PICK $DOW>" 10
e2e_assert_text "Warning days" 5

# Warning days: -5d, and the computed warning-start preview.
tap_warning_field_and_type 5
e2e_assert_text "Warning starts" 10
shot_this_display 05-overlay-deadline-folded

# One Insert writes both.
tap_retry "Insert"
sleep 2
assert_line "* TODO bare heading" "bare heading gained TODO" 1
assert_line "SCHEDULED: <$YEAR-$MONTH-$PICK $DOW>  DEADLINE: <$YEAR-$MONTH-$PICK $DOW -5d>" \
    "one Insert wrote both kinds + -5d warning" 1

# Side switch preserves the OTHER pick while editing: reopen, switch to
# Deadline, change nothing, switch back — scheduled still prefilled.
open_schedule_overlay "sd bare"
e2e_assert_text "SCHEDULED: <$YEAR-$MONTH-$PICK $DOW>" 10
e2e_tap_text "Deadline"
sleep 1
e2e_assert_text "Warning days" 5
# prefilled warning from what the overlay wrote (-5d)
e2e_dump | grep -q 'text="5"' && echo "e2e: ok — warning field prefilled from -5d"
# time toggle on the deadline side → clock dialog → 09:30 written
e2e_tap_text_substring "no time"
sleep 1
set_time_0930
sleep 1
e2e_assert_text "09:30" 10
shot_this_display 06-overlay-deadline-time-folded
tap_retry "Insert"
sleep 2
assert_line "DEADLINE: <$YEAR-$MONTH-$PICK $DOW 09:30 -5d>" "deadline time written" 1

# TODO keyword KEPT on an already-keyworded heading.
open_schedule_overlay "sd keyword"
e2e_tap_text_substring "Pick date"
e2e_wait_text "OK" 10
pick_day_via_calendar "$PICK2"
e2e_assert_text "SCHEDULED: <$YEAR-$MONTH-$PICK2 $DOW2>" 10
tap_retry "Insert"
sleep 2
assert_line "* sd keyword kept" "existing TODO keyword kept" 1
assert_line "SCHEDULED: <$YEAR-$MONTH-$PICK2 $DOW2>" "scheduled written under keyworded heading" 1

# Date change preserves time + repeater (planned task: 09:30 +1w).
open_schedule_overlay "sd planned"
e2e_assert_text "09:30 +1w" 10
shot_this_display 07-overlay-prefilled-folded
e2e_tap_text_substring "Pick date"
e2e_wait_text "OK" 10
pick_day_via_calendar "$PICK3"
tap_retry "Insert"
sleep 2
assert_line "SCHEDULED: <$YEAR-$MONTH-$PICK3 $DOW3 09:30 +1w>" "time+repeater preserved on date change" 1

# CLOSED preserved; deadline date changed, -3d carried via prefill.
open_schedule_overlay "sd closed"
e2e_tap_text "Deadline"
sleep 1
e2e_assert_text "DEADLINE: <2026-01-10 Fri -3d>" 10
e2e_tap_text_substring "Pick date"
e2e_wait_text "OK" 10
pick_day_via_calendar "$PICK2"
tap_retry "Insert"
sleep 2
assert_line "DEADLINE: <$YEAR-$MONTH-$PICK2 $DOW2 -3d>  CLOSED: [2026-01-02 Thu 08:00]" \
    "CLOSED untouched + carried -3d" 1
shot_this_display 08-doc-folded-after-writes

# --- UNFOLDED leg -----------------------------------------------------------
echo "e2e: unfolding for leg 2"
adb_e emu unfold >/dev/null 2>&1
wait_size "2076x2152"
sleep 3

# The activity recreates on the posture change; make sure the doc is showing.
if ! row_bounds "sd bare" >/dev/null 2>&1; then
    open_note
fi
e2e_wait_text "sd bare" 10
shot_this_display 09-doc-unfolded

open_schedule_overlay "sd planned"
shot_this_display 10-overlay-unfolded
e2e_tap_text_substring "Pick date"
e2e_wait_text "OK" 10
pick_day_via_calendar "$PICK2"
tap_retry "Insert"
sleep 2
assert_line "SCHEDULED: <$YEAR-$MONTH-$PICK2 $DOW2 09:30 +1w>" "insert works unfolded" 1
shot_this_display 11-doc-unfolded-after-write

# --- fold/unfold cycling (insets bugs are stateful; two full cycles) --------
echo "e2e: fold/unfold cycles"
for i in 1 2; do
    adb_e emu fold >/dev/null 2>&1
    wait_size "1080x2424"
    sleep 2
    shot_this_display "14-fold-cycle$i"
    adb_e emu unfold >/dev/null 2>&1
    wait_size "2076x2152"
    sleep 2
    shot_this_display "12-unfold-cycle$i"
done
adb_e emu fold >/dev/null 2>&1
wait_size "1080x2424"
sleep 2

# App alive after the cycles (no crash from any recreate).
if ! row_bounds "sd bare" >/dev/null 2>&1; then
    open_note
fi
e2e_wait_text "sd bare" 10
shot_this_display 13-doc-folded-after-cycles

echo "e2e: schedule-deadline PASS"
