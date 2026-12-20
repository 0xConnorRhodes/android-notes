#!/usr/bin/env bash
# notes schedule-ime — the Schedule/deadline overlay must sit ENTIRELY above
# the soft keyboard while a field is focused, on BOTH sides, with NO
# scrolling (the sheet is sized-to-fit by design; scroll containers are
# banned in overlays).
#
#   scripts/bin/android-e2e notes schedule-ime                # phone AVD
#   scripts/bin/android-e2e notes schedule-ime --device-class fold
#
# 2026-12-10 bug (real-device report): with the keyboard up over the Time or
# Warning field, the sheet stayed put and the keyboard covered the calendar
# grid and everything below it. The fix pads the sheet by WindowInsets.ime;
# this scenario asserts the keyboard-open geometry: tabs, date line,
# calendar header, a day cell, the focused field, the preview and the
# Insert button all fully on screen and strictly above the keyboard's top
# edge, on the Scheduled side and the Deadline side, with the IME up.
#
# Ground truth for "the keyboard": the InputMethod window's frame top from
# `dumpsys window windows`. Screenshot-only checks are not used for the
# geometry: dumps are ground truth on this AVD (screenshots can disagree;
# the AVD also omits status-bar icons from screencaps while the IME is up,
# so the IME-up screenshots are saved unasserted).
#
# The seeded note stays on-device via the e2e_no_sync opt-out marker
# (SyncOptOut) — NEVER remove that call. See
# apps/android/notes/$home_repo/apps/android/learnings/e2e-seeded-daily-note-clobbered-prod.md.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"
NAME=zzschedime

# Pooled AVDs drift in font scale; the sheet's fit budget assumes 1.0.
adb_e shell settings put system font_scale 1.0
# The 8a sits in a landscape dock with auto-rotate on; pin portrait so the
# geometry measures the app's layout, not the dock (no-op on the AVD).
adb_e shell settings put system accelerometer_rotation 0
adb_e shell settings put system user_rotation 0

seed_note() {
    local tmp b64
    tmp=$(mktemp)
    cat > "$tmp" <<'ORG'
#+title: Sched IME E2E
* sd bare ime
some body
ORG
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NAME}.org'"
}

screen_wh() { e2e_disp_size; }

ime_shown() {
    adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"
}

# Top edge (y) of the soft keyboard, parsed from the InputMethod window's
# frame in `dumpsys window windows`. Fails loudly (the dump is saved to
# E2E_OUT) rather than guessing: a wrong "keyboard top" would silently
# corrupt every assertion built on it.
ime_top() {
    local out py
    out=$(adb_e shell dumpsys window windows 2>/dev/null | tr -d '\r') || out=""
    # Always keep the raw dump: the sanity check and any parse question
    # both need the full window list to reason about.
    printf '%s\n' "$out" > "$E2E_OUT/ime-window-dump.txt" 2>/dev/null || true
    py=$(printf '%s\n' "$out" | python3 -c '
import re, sys
lines = sys.stdin.read().splitlines()
start = None
for i, ln in enumerate(lines):
    if "Window #" in ln and "nputMethod" in ln:
        start = i
        break
if start is None:
    # Some ROMs name the window only in the hash/title line; fall back to
    # the block around any InputMethod mention.
    for i, ln in enumerate(lines):
        if "nputMethod" in ln:
            for j in range(i, -1, -1):
                if "Window #" in lines[j]:
                    start = j
                    break
            break
if start is None:
    sys.exit("no InputMethod window block in dumpsys window windows")
block = "\n".join(lines[start + 1:])
# The IME window frame covers everything below the status bar; the
# visible keyboard is the touchable region (keys only) -- the top edge
# a user would point at.
region = re.search(r"touchable region=SkRegion\(\((-?\d+),(-?\d+),(-?\d+),(-?\d+)\)\)", block)
if region:
    print(region.group(2))
    sys.exit(0)
# Fallback: the frame top plus the top content inset declared by the
# IME (frame=[l,t][r,b], mGivenContentInsets=[0,TOP][0,0]).
frames = re.findall(r"[Ff]rame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", block)
cont = re.search(r"mGivenContentInsets=\[(-?\d+),(-?\d+)\]", block)
if frames and cont:
    top = int(frames[0][1]) + int(cont.group(2))
    if top > 0:
        print(top)
        sys.exit(0)
sys.exit("no touchable region or content insets in the InputMethod block")
') || {
        echo "e2e: ime_top parse failed (dump saved to ime-window-dump.txt; python said: ${py:-see stderr above})" >&2
        return 1
    }
    echo "$py"
}

# What the app itself sees: the SchedIME probe lines (window geometry +
# platform insets) from logcat, saved for the sizing diagnosis.
probe_log() {
    adb_e logcat -d -s SchedIME 2>/dev/null | tail -5 | tr -d '\r' | tee "$E2E_OUT/schedime-probe.log" || true
}

# Bounds of a node whose text attribute EQUALS target. The tabs are Text
# nodes (no content-desc), and substring matching would collide with the
# document's "DEADLINE:" planning line behind the scrim.
text_bounds_exact() { # TARGET -> "x1 y1 x2 y2"
    e2e_dump | E2E_TARGET="$1" python3 -c '
import os, re, sys
target = os.environ["E2E_TARGET"]
xml = sys.stdin.read()
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    if tm and tm.group(1) == target:
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
        if bm:
            print(" ".join(bm.groups())); sys.exit(0)
sys.exit(f"text node not found: {target}")
'
}

# Bounds of a node whose content-desc EQUALS target (the overlay's controls:
# "Time field", "Warning field", ISO date day cells).
desc_bounds() { # DESC -> "x1 y1 x2 y2"
    e2e_dump | E2E_DESC="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read()
want = os.environ["E2E_DESC"]
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    dm = re.search(r"content-desc=\"([^\"]*)\"", tag)
    if dm and dm.group(1) == want:
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
        if bm:
            print(" ".join(bm.groups())); sys.exit(0)
sys.exit(f"desc not found: {want}")
'
}

# bounds_for KIND TARGET — poll up to ~10s for real (non-zero) bounds.
# While the IME is up the accessibility tree can flap or report zeroed
# bounds for a moment (see apps/android/notes/$home_repo/apps/android/learnings/e2e-real-phone-*).
bounds_for() { # KIND TARGET
    local kind="$1" target="$2" i b
    for i in $(seq 1 10); do
        if [ "$kind" = desc ]; then
            b=$(desc_bounds "$target" 2>/dev/null || true)
        else
            b=$(text_bounds_exact "$target" 2>/dev/null || true)
        fi
        case "$b" in
            ""|"0 0 0 0") sleep 1 ;;
            *) echo "$b"; return 0 ;;
        esac
    done
    return 1
}

# The core assertion: node fully on screen AND strictly above the keyboard,
# measured from ONE dump each — no scrolling is performed anywhere.
assert_above_ime() { # KIND TARGET IME_TOP LABEL
    local kind="$1" target="$2" itop="$3" label="$4" b x1 y1 x2 y2 w h
    read -r w h <<< "$(screen_wh)"
    if ! b=$(bounds_for "$kind" "$target"); then
        echo "e2e: FAIL — $label: '$target' has no real bounds in the dump (IME up)" >&2
        e2e_dump > "$E2E_OUT/fail-aboveime-$label.xml" 2>/dev/null || true
        e2e_screenshot "fail-aboveime-$label"
        exit 1
    fi
    read -r x1 y1 x2 y2 <<< "$b"
    if [ "$x1" -lt 0 ] || [ "$y1" -lt 0 ] || [ "$x2" -gt "$w" ] || [ "$y2" -gt "$h" ] \
        || [ "$x2" -le "$x1" ] || [ "$y2" -le "$y1" ]; then
        echo "e2e: FAIL — $label: '$target' not fully on screen (bounds $x1,$y1-$x2,$y2, screen ${w}x${h})" >&2
        e2e_screenshot "fail-aboveime-$label"
        exit 1
    fi
    if [ "$y2" -ge "$itop" ]; then
        echo "e2e: FAIL — $label: '$target' bottom y2=$y2 is at/under the keyboard top y=$itop (screen ${w}x${h})" >&2
        e2e_screenshot "fail-aboveime-$label"
        exit 1
    fi
    echo "e2e: ok — $label: '$target' fully above the keyboard (bounds $x1,$y1-$x2,$y2, ime_top=$itop)"
}

# Focus a field by desc until the IME is really up (the first tap can focus
# without opening the keyboard; retry per schedule-deadline's set_time).
open_ime_on() { # DESC
    local i c
    for i in 1 2 3 4 5 6; do
        if c=$(desc_center "$1" 2>/dev/null) && [ -n "$c" ] && [ "$c" != "0 0" ]; then
            adb_e shell input tap $c
        fi
        sleep 1
        ime_shown && return 0
    done
    echo "e2e: IME never opened on: $1" >&2
    e2e_screenshot fail-ime-open
    exit 1
}

desc_center() { # DESC -> "x y"
    read -r x1 y1 x2 y2 <<< "$(desc_bounds "$1")"
    echo $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
}

# BACK only while the IME is really shown (a blind BACK dismisses the sheet).
close_ime() {
    local waited=0
    ime_shown || return 0
    adb_e shell input keyevent 4
    while ime_shown && [ "$waited" -lt 6 ]; do sleep 1; waited=$((waited + 1)); done
    sleep 1
}

# Exact-text bounds of the Insert BUTTON (clickable ancestor, not the
# "Inserts:" preview label), polling past the IME-up zero-bounds flap.
insert_bounds_polled() {
    local i b
    for i in $(seq 1 10); do
        b=$(e2e_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
root = ET.fromstring(sys.stdin.read())
def bounds_of(el):
    b = el.get("bounds") or ""
    return [int(v) for v in b.replace("][", ",").strip("[]").split(",")]
def walk(el, ancestors):
    if el.get("text") == "Insert":
        for anc in reversed(ancestors):
            if anc.get("clickable") == "true":
                print(" ".join(map(str, bounds_of(anc)))); sys.exit(0)
        print(" ".join(map(str, bounds_of(el)))); sys.exit(0)
    for child in el:
        walk(child, ancestors + [el])
walk(root, [])
sys.exit("Insert button not in dump")
' 2>/dev/null || true)
        case "$b" in
            ""|"0 0 0 0") sleep 1 ;;
            *) echo "$b"; return 0 ;;
        esac
    done
    return 1
}

assert_insert_above_ime() { # IME_TOP LABEL
    local itop="$1" label="$2" b x1 y1 x2 y2 w h
    read -r w h <<< "$(screen_wh)"
    if ! b=$(insert_bounds_polled); then
        echo "e2e: FAIL — $label: Insert button has no real bounds in the dump (IME up)" >&2
        e2e_dump > "$E2E_OUT/fail-insert-$label.xml" 2>/dev/null || true
        e2e_screenshot "fail-insert-$label"
        exit 1
    fi
    read -r x1 y1 x2 y2 <<< "$b"
    if [ "$y2" -ge "$itop" ] || [ "$y2" -le "$y1" ]; then
        echo "e2e: FAIL — $label: Insert bottom y2=$y2 at/under keyboard top y=$itop (bounds $x1,$y1-$x2,$y2)" >&2
        e2e_screenshot "fail-insert-$label"
        exit 1
    fi
    echo "e2e: ok — $label: Insert fully above the keyboard (bounds $x1,$y1-$x2,$y2, ime_top=$itop)"
}

assert_ime_sane() { # IME_TOP
    local itop="$1" w h
    read -r w h <<< "$(screen_wh)"
    if [ "$itop" -lt $((h / 4)) ] || [ "$itop" -gt $((h * 9 / 10)) ]; then
        echo "e2e: FAIL — keyboard top y=$itop is implausible on a ${w}x${h} screen (see ime-window-dump.txt)" >&2
        grep -iE "nputMethod|Window #" "$E2E_OUT/ime-window-dump.txt" 2>/dev/null | head -20 >&2 || true
        exit 1
    fi
}

swipe_left_on() { # TEXT — reveal the heading menu pane
    local sy w h
    read -r _ y1 _ y2 <<< "$(e2e_node_bounds_substring "$1")"
    sy=$(((y1 + y2) / 2))
    read -r w h <<< "$(screen_wh)"
    adb_e shell input swipe "$((w - 80))" "$sy" "$((w - 560))" "$sy" 260
}

open_schedule_menu() { # TEXT — swipe left until the menu shows Schedule
    local attempt
    for attempt in 1 2 3; do
        swipe_left_on "$1" || { sleep 1; continue; }
        if e2e_wait_text "Schedule" 6; then return 0; fi
        sleep 1
    done
    echo "e2e: heading menu never opened for: $1" >&2
    e2e_screenshot fail-menu
    exit 1
}

open_schedule_overlay() { # TEXT
    local attempt c
    for attempt in 1 2 3; do
        open_schedule_menu "$1" || { sleep 1; continue; }
        # Exact text tap: "Schedule" is also a substring of the sheet's
        # "Scheduled" toggle, but the sheet is not open yet here.
        if c=$(e2e_node_center "Schedule" 2>/dev/null) && [ -n "$c" ] && [ "$c" != "0 0" ]; then
            adb_e shell input tap $c
            sleep 1
            if text_bounds_exact "Scheduled" >/dev/null 2>&1; then return 0; fi
        fi
        sleep 1
    done
    echo "e2e: overlay did not open for: $1" >&2
    e2e_screenshot fail-overlay-open
    exit 1
}

open_note() {
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG/.MainActivity"
    e2e_dismiss_cling
    e2e_wait_text "New note" 30
    seed_note
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG/.MainActivity"
    e2e_wait_text "zzschedime" 20
    sleep 1
    # The home rows show FILENAMES; tap via the "name · date" supporting text.
    local b mx my
    read -r b <<< "$(e2e_node_bounds_substring '.org ·' || e2e_node_bounds_substring 'zzschedime')"
    read -r x1 y1 x2 y2 <<< "$b"
    mx=$(((x1 + x2) / 2)); my=$(((y1 + y2) / 2))
    adb_e shell input tap "$mx" "$my"
    e2e_wait_text "sd bare ime" 20
}

# Tap the Deadline tab by exact label; success is verified by the caller
# via side content (the warning field appears only on Deadline).
tap_tab() { # Deadline
    local attempt c
    for attempt in 1 2 3; do
        if c=$(e2e_node_center "Deadline" 2>/dev/null) && [ -n "$c" ] && [ "$c" != "0 0" ]; then
            adb_e shell input tap $c
            sleep 1
        fi
        if text_bounds_exact "Warning days (optional)" >/dev/null 2>&1; then
            return 0
        fi
        sleep 1
    done
    echo "e2e: could not switch to the Deadline tab" >&2
    e2e_screenshot fail-tab
    exit 1
}

# ===========================================================================
echo "e2e: scenario schedule-ime starting"
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

TODAY_ISO=$(adb_e shell date +%F | tr -d '\r')
echo "e2e: device today = $TODAY_ISO"

open_note
open_schedule_overlay "sd bare ime"

# --- Scheduled side, keyboard closed: baseline ---------------------------
e2e_assert_fully_visible "Insert"
e2e_screenshot 00-scheduled-baseline
e2e_assert_status_bar_legible "$E2E_OUT/00-scheduled-baseline.png" 00-scheduled-baseline

# --- Scheduled side, keyboard UP ------------------------------------------
open_ime_on "Time field"
sleep 1
IME_TOP=$(ime_top) || exit 1
probe_log
assert_ime_sane "$IME_TOP"

assert_above_ime text "Scheduled" "$IME_TOP" sched-tab-scheduled
assert_above_ime text "Deadline" "$IME_TOP" sched-tab-deadline
assert_above_ime text "No date picked" "$IME_TOP" sched-daterow
assert_above_ime desc "$TODAY_ISO" "$IME_TOP" sched-daycell
assert_above_ime desc "Time field" "$IME_TOP" sched-timefield
assert_above_ime text "Inserts:" "$IME_TOP" sched-preview
assert_insert_above_ime "$IME_TOP" sched-insert

# Typing must not break the geometry: digits into the focused Time field.
adb_e shell input text "0930"
sleep 1
assert_above_ime desc "$TODAY_ISO" "$IME_TOP" sched-typed-daycell
assert_above_ime desc "Time field" "$IME_TOP" sched-typed-timefield
assert_insert_above_ime "$IME_TOP" sched-typed-insert
# No scrolling was performed anywhere in this pass.
e2e_screenshot 01-scheduled-ime-up

close_ime

# --- Deadline side, keyboard UP -------------------------------------------
tap_tab "Deadline"
echo "e2e: ok — Deadline side shows the warning field"

open_ime_on "Warning field"
sleep 1
IME_TOP=$(ime_top) || exit 1
probe_log
assert_ime_sane "$IME_TOP"
echo "e2e: deadline side — keyboard up, ime_top=$IME_TOP"

assert_above_ime text "Scheduled" "$IME_TOP" deadline-tab-scheduled
assert_above_ime text "Deadline" "$IME_TOP" deadline-tab-deadline
assert_above_ime desc "Time field" "$IME_TOP" deadline-timefield
assert_above_ime desc "Warning field" "$IME_TOP" deadline-warnfield
assert_above_ime desc "$TODAY_ISO" "$IME_TOP" deadline-daycell
assert_above_ime text "Inserts:" "$IME_TOP" deadline-preview
assert_insert_above_ime "$IME_TOP" deadline-insert

adb_e shell input text "5"
sleep 1
assert_above_ime desc "Warning field" "$IME_TOP" deadline-typed-warnfield
assert_above_ime desc "$TODAY_ISO" "$IME_TOP" deadline-typed-daycell
assert_insert_above_ime "$IME_TOP" deadline-typed-insert
e2e_screenshot 02-deadline-ime-up

close_ime

# --- Keyboard closed again: the sheet is back, nothing clipped ------------
e2e_assert_fully_visible "Insert"
e2e_screenshot 03-deadline-ime-closed
e2e_assert_status_bar_legible "$E2E_OUT/03-deadline-ime-closed.png" 03-deadline-ime-closed

echo "e2e: schedule-ime PASS — whole sheet above the keyboard on both sides, no scrolling performed"
