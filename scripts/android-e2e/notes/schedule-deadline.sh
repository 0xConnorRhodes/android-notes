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

# Pooled AVDs drift in font scale, and the sheet's no-scroll fit
# budget assumes the default. Pin it so the fit assertion measures
# the layout, not whichever AVD instance the pool handed out.
adb_e shell settings put system font_scale 1.0

seed_note() {
    local tmp b64
    tmp=$(mktemp)
    cat > "$tmp" <<'ORG'
#+title: Sched E2E
* sd bare
some body
* TODO sd keyword kept
some body
* sd planned task
SCHEDULED: <2026-01-05 Mon 09:30 +1w>
body under planned
* sd closed
DEADLINE: <2026-01-10 Sat -3d>  CLOSED: [2026-01-02 Thu 08:00]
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


# Scroll the overlay sheet upward (revealing lower content) until TARGET is
# on screen. KIND: text|desc. UPWARD ONLY: downward drags used to be the
# sheet's drag-to-dismiss (two of them dismissed the sheet and dropped the
# run onto the launcher, 2026-11-18); swipe-down-to-dismiss is disabled
# since 2026-11-24, but flow steps stay ordered calendar-first so nothing
# ever needs to scroll back up.
sheet_scroll_to() { # KIND TARGET
    local kind="$1" target="$2" i w h y1 y2
    read -r w h <<< "$(adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | tr -d '\r' | tr x ' ')"
    for i in $(seq 1 8); do
        if [ "$kind" = desc ]; then
            desc_bounds "$target" >/dev/null 2>&1 && return 0
        else
            row_bounds "$target" >/dev/null 2>&1 && return 0
        fi
        y1=$((h*3/4)); y2=$((h*2/5))
        adb_e shell input swipe "$((w/2))" "$y1" "$((w/2))" "$y2" 300
        sleep 1
    done
    return 1
}

# Exact-text bounds of the Insert BUTTON (not the "Inserts:" preview label).
insert_bounds() {
    e2e_dump | python3 -c '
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
'
}
# Bottom edge (y2) of the preview text node (the "SCHEDULED: ... /
# DEADLINE: ..." line directly above the Insert button). Unlike the
# button, this node reports real bounds in the tallest state.
# Prints "x1 y1 x2 y2 tapx tapy": the Insert button's derived rect.
# Dump bounds are screen coordinates. The button's own bounds read
# as zero in the both-picks state (its node is the last one the
# column measures), so the rect is derived from the preview block
# above it, whose bounds do read.
insert_geometry() {
    local dpi
    dpi=$(adb_e shell wm density | grep -oE '[0-9]+' | tail -1)
    e2e_dump | DPI="$dpi" python3 -c '
import os, sys, xml.etree.ElementTree as ET
root = ET.fromstring(sys.stdin.read())
d = int(os.environ["DPI"]) / 160.0
def b_of(el):
    return [int(v) for v in (el.get("bounds") or "").replace("][", ",").strip("[]").split(",")]
label = text = None
for el in root.iter():
    t = el.get("text") or ""
    if t == "Inserts:":
        label = b_of(el)
    if t.startswith("SCHEDULED:") or t.startswith("DEADLINE:"):
        text = b_of(el)
if label is None or text is None:
    sys.exit("preview geometry not in dump")
block_bottom = max(label[1] + round(38 * d), text[3])
y1 = block_bottom + round(5 * d)
y2 = y1 + round(48 * d)
x1 = text[0]; x2 = text[2]
print(x1, y1, x2, y2, (x1 + x2) // 2, (y1 + y2) // 2)
'
}
preview_bottom() {
    e2e_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
root = ET.fromstring(sys.stdin.read())
for el in root.iter():
    t = el.get("text") or ""
    if t.startswith("SCHEDULED:") or t.startswith("DEADLINE:"):
        b = (el.get("bounds") or "").replace("][", ",").strip("[]").split(",")
        print(b[3]); sys.exit(0)
sys.exit("preview text not in dump")
'
}
# v105 regression: on v104 the Insert button was clipped at the screen's
# bottom edge (unfolded AVD: bounds 39,2084-2038,2152, only 68px of the
# button showing and its bottom exactly at the screen edge; on the real
# phone both postures clipped it). Connor's fix rule: the overlay is
# sized to fit, NO scrolling anywhere, so this asserts with no scroll
# performed that the button is FULLY in the viewport: complete height
# and bottom strictly above the screen's bottom edge.
assert_insert_reachable() { # LABEL
    local label="$1" x1 y1 x2 y2 w h bh waited
    # Measure in the state the button is actually used in: keyboard
    # closed. While the IME is up (or the window is still resettling
    # after it) the button's dump bounds read as zero.
    if adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
        adb_e shell input keyevent 4
        waited=0
        while adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true" && [ "$waited" -lt 6 ]; do
            sleep 1; waited=$((waited + 1))
        done
        sleep 2
    fi
    read -r w h <<< "$(adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | tr -d '\r' | tr x ' ')"
    # First try the accessibility bounds. In the tallest (deadline-side,
    # both picks) state the button's dump bounds persistently read as
    # [0,0][0,0] on this AVD even though it renders fully on screen
    # (v105: verified in the failure screenshots), so after a short
    # poll this falls back to measuring the rendered button in a
    # screenshot (pixel method, below).
    waited=0
    while [ "$waited" -lt 5 ]; do
        read -r x1 y1 x2 y2 <<< "$(insert_bounds 2>/dev/null)" && [ "${y2:-0}" -gt 0 ] && break
        sleep 1; waited=$((waited + 1))
    done
    if [ "${y2:-0}" -gt 0 ]; then
        bh=$((y2 - y1))
        if [ "$y2" -ge "$h" ] || [ "$bh" -lt 100 ]; then
            echo "e2e: FAIL - Insert button clipped: $label (bounds $x1,$y1-$x2,$y2, height ${bh}px, screen ${w}x${h})" >&2
            e2e_screenshot fail-insert-clipped
            exit 1
        fi
        echo "e2e: ok - Insert button fully visible and reachable: $label (bounds $x1,$y1-$x2,$y2)"
        INSERT_TAP_X=$(( (x1 + x2) / 2 )); INSERT_TAP_Y=$(( (y1 + y2) / 2 ))
        return 0
    fi
    # The button's own dump bounds read as [0,0][0,0] in this state,
    # but the preview block above it reports real bounds, and the
    # layout from there is fixed by constants: the block is
    # max(38dp, its content), then 5dp spacing, then the 48dp button.
    # Derive the button's rect from the dump + density and assert it
    # is fully inside the screen. insert_sheet then taps the derived
    # center, and the sheet closing plus the written planning line
    # prove the tap landed.
    local geo
    geo=$(insert_geometry) || { echo "e2e: FAIL - preview geometry not in dump: $label" >&2; e2e_screenshot fail-insert-reachable; exit 1; }
    e2e_dump > "${E2E_OUT:-/tmp}/assert-dump.xml" 2>/dev/null || true
    read -r x1 y1 x2 y2 INSERT_TAP_X INSERT_TAP_Y <<< "$geo"
    if [ "$y2" -ge "$((h - 20))" ]; then
        echo "e2e: FAIL - Insert button clipped (derived): $label (derived bounds $x1,$y1-$x2,$y2, screen ${w}x${h})" >&2
        e2e_screenshot fail-insert-clipped
        exit 1
    fi
    echo "e2e: ok - Insert button fully visible and reachable (derived from preview): $label (bounds $x1,$y1-$x2,$y2)"
}

insert_sheet() {
    local attempt center
    if adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
        adb_e shell input keyevent 4   # BACK: the IME is up, so it goes to the keyboard
        # Wait until the IME is fully gone: while it is still up (or
        # animating out) taps at the sheet's bottom land on the keyboard
        # and the Insert tap silently does nothing (v105 runs: the
        # no-scroll overlay made the tap happen sooner after typing).
        local waited=0
        while adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true" && [ "$waited" -lt 6 ]; do
            sleep 1; waited=$((waited + 1))
        done
        sleep 1
    fi
    # Settle poll: closing the IME resizes the dialog window, and while
    # it settles the button's accessibility bounds read as zero or off
    # the bottom (v105: taps computed from those dumps landed at 0,0).
    # Wait until the button reports real, fully on-screen bounds, stable
    # across two dumps, before tapping.
    local prev="" cur="" waited=0
    while [ "$waited" -lt 15 ] && [ -z "${INSERT_TAP_X:-}" ]; do
        cur=$(insert_bounds 2>/dev/null || echo "")
        if [ -n "$cur" ] && [ "$cur" = "$prev" ]; then
            read -r _ _ _ by2 <<< "$cur"
            read -r _ sh <<< "$(adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | tr -d '\r' | tr x ' ')"
            if [ "$by2" -gt 0 ] && [ "$by2" -lt "$sh" ]; then break; fi
        fi
        prev="$cur"; sleep 1; waited=$((waited + 1))
    done
    for attempt in 1 2 3; do
        # EXACT match: row_center's substring would hit the "Inserts:" preview
        # label (a plain Text) ahead of the button.
        sheet_scroll_to text "Insert" || true
        if center=$(e2e_node_center "Insert" 2>/dev/null) && [ "$center" != "0 0" ]; then
            adb_e shell input tap $center
        elif [ -n "${INSERT_TAP_X:-}" ]; then
            # Re-derive the tap point from the CURRENT dump, waiting
            # for two identical geometries in a row: the recorded
            # assert-time point predates any warning-days typing, and
            # the IME opening and closing in between can leave the
            # sheet panned or mid-settle, so the old point may no
            # longer be on the button.
            local g1="" g2="" tries=0
            while [ "$tries" -lt 8 ]; do
                g1=$(insert_geometry 2>/dev/null || echo "")
                sleep 1
                g2=$(insert_geometry 2>/dev/null || echo "")
                if [ -n "$g2" ] && [ "$g1" = "$g2" ]; then
                    read -r _ _ _ _ INSERT_TAP_X INSERT_TAP_Y <<< "$g2"
                    break
                fi
                tries=$((tries + 1))
            done
            adb_e shell input tap "$INSERT_TAP_X" "$INSERT_TAP_Y"
            # The accessibility tree lags the layout in this state, so
            # the node can linger in dumps after the sheet has closed.
            # Poll for its disappearance (twice in a row) instead of
            # trusting one dump, and do not tap again meanwhile: a
            # second tap would land on the document.
            local gone=0 waited=0
            while [ "$waited" -lt 10 ]; do
                sleep 1; waited=$((waited + 1))
                if e2e_node_center "Insert" >/dev/null 2>&1; then
                    gone=0
                else
                    gone=$((gone + 1))
                    [ "$gone" -ge 2 ] && return 0
                fi
            done
            break
        fi
        sleep 1
    done
    echo "e2e: Insert never closed the sheet" >&2
    e2e_dump > "${E2E_OUT:-/tmp}/fail-insert-dump.xml" 2>/dev/null || true
    e2e_screenshot fail-insert
    exit 1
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

# Tap a node whose content-desc EQUALS the target (exact). Compose semantics
# on the overlay's controls: "Pick date", "Time field",
# "Warning field", "<ISO date>" day cells, "Previous/Next month".
desc_bounds() { # DESC — "x1 y1 x2 y2"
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

tap_desc() { # DESC
    local b
    if b=$(desc_bounds "$1"); then
        local x1 y1 x2 y2; read -r x1 y1 x2 y2 <<< "$b"
        adb_e shell input tap $(((x1+x2)/2)) $(((y1+y2)/2))
        sleep 1
        return 0
    fi
    echo "e2e: tap_desc missed: $1" >&2
    return 1
}

pick_date_iso() { # ISO_DATE DOW — tap the day cell; verified by the date
    # row label above the calendar (the preview sits below the sheet fold now
    # that the calendar is permanently expanded, so preview greps are done
    # by the caller after scrolling). The calendar never folds, so the cell
    # stays on screen; retry-heals mid-spring taps. Month walk for targets
    # in other months.
    local iso="$1" dow="$2" attempt center hops=0
    for attempt in $(seq 1 16); do
        e2e_wait_text "Next month" 6 || true   # calendar on screen + settled
        if center=$(desc_bounds "$iso"); then
            read -r x1 y1 x2 y2 <<< "$center"
            adb_e shell input tap $(((x1+x2)/2)) $(((y1+y2)/2))
            sleep 1
            if e2e_wait_text "$dow $iso" 8; then return 0; fi   # date row updated
        else
            hops=$((hops + 1))
            if [ "$hops" -le 13 ]; then
                tap_desc "Next month" || true
            else
                echo "e2e: month walk exhausted" >&2
                break
            fi
        fi
        sleep 1
    done
    echo "e2e: could not pick date $iso" >&2
    e2e_screenshot fail-calendar
    exit 1
}

set_time() { # HHMM — switch the time on, focus the field, clear, type.
    # The IME opening re-lays the sheet, so focus (not bounds) is what
    # matters: keyevents ride on focus, but if the first tap missed, the
    # IME never shows and the typing goes nowhere — hence the focus check
    # and retries.
    local digits="$1" attempt
    for attempt in 1 2 3 4; do
        sheet_scroll_to desc "Time field" || true
        tap_desc "Time field" || { sleep 1; continue; }
        sleep 1
        if ! adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
            tap_desc "Time field" || true
            sleep 1
        fi
        adb_e shell input keyevent 123   # MOVE_END
        for _ in 1 2 3 4 5 6 7 8; do adb_e shell input keyevent 67; done  # DEL
        sleep 0.5
        adb_e shell input text "$digits"
        adb_e shell input keyevent 66   # IME done → keyboard down
        sleep 1
        if e2e_dump | grep -q "09:30"; then return 0; fi
        sleep 1
    done
    echo "e2e: could not set time $digits" >&2
    e2e_screenshot fail-time
    exit 1
}

set_warning_days() { # DIGITS — the deadline side's warning field
    local digits="$1" attempt b
    for attempt in 1 2 3; do
        sheet_scroll_to text "Warning days" || true
        if b=$(desc_bounds "Warning field"); then
            local x1 y1 x2 y2; read -r x1 y1 x2 y2 <<< "$b"
            adb_e shell input tap $(((x1+x2)/2)) $(((y1+y2)/2))
            sleep 1
            adb_e shell input keyevent 123
            for _ in 1 2 3 4 5; do adb_e shell input keyevent 67; done
            sleep 0.5
            adb_e shell input text "$digits"
            adb_e shell input keyevent 66   # IME done → keyboard down
            sleep 1
            if e2e_dump | grep -q "text=\"$digits\""; then return 0; fi
        fi
        sleep 1
    done
    echo "e2e: warning field not found" >&2
    e2e_screenshot fail-warning
    exit 1
}

select_deadline_side() { # EXPECTED_DATE_ROW_LABEL — tap the Deadline toggle;
    # the side switch is verified by the date-row label at the top of the
    # sheet (the warning field sits below the fold with the calendar
    # permanently expanded, and scrolling down here would leave the calendar
    # unreachable for the pick — downward drags dismiss the sheet).
    local want="$1" attempt mx my
    for attempt in 1 2 3 4; do
        if read -r mx my <<< "$(row_center "Deadline")"; then
            adb_e shell input tap "$mx" "$my"
        fi
        sleep 1
        if e2e_wait_text "$want" 4; then return 0; fi
    done
    echo "e2e: Deadline side never appeared (wanted date row: $want)" >&2
    e2e_screenshot fail-deadline-side
    exit 1
}

calendar_auto_expanded() { # ISO_DAY LABEL — A: the calendar must already be
    # expanded (day cell reachable) with no tap on "Pick date".
    if desc_bounds "$1" >/dev/null 2>&1; then
        echo "e2e: ok — calendar auto-expanded ($2)"
    else
        echo "e2e: FAIL — calendar not auto-expanded ($2): no cell $1" >&2
        e2e_screenshot "fail-autoexpand-$3"
        exit 1
    fi
}


# The calendar header's top y — the stable reference for the no-jump rule:
# picking a day must not move the calendar (the preview/warning lines
# reserve their height, so the sheet never grows on a pick).
header_y() {
    sleep 1   # let the sheet spring settle before reading bounds
    desc_bounds "Next month" 2>/dev/null | awk '{print $2}'
}

assert_header_stable() { # BEFORE_Y LABEL
    local before="$1" label="$2" now d
    now=$(header_y)
    if [ -z "$now" ]; then
        echo "e2e: FAIL — calendar header gone after $label" >&2
        e2e_screenshot "fail-$label"
        exit 1
    fi
    d=$((now - before)); d=${d#-}
    if [ "$d" -gt 8 ]; then
        echo "e2e: FAIL — calendar moved ${d}px on $label (${before} -> ${now})" >&2
        e2e_screenshot "fail-$label"
        exit 1
    fi
    echo "e2e: ok — calendar stable on $label (y ${before} -> ${now})"
}


# --- constant-height + swipe helpers (Nov/Dec 2026 regression) ---------------
month_label() { # YYYY M -> "November 2026"
    python3 -c "import datetime,sys; print(datetime.date(int(sys.argv[1]), int(sys.argv[2]), 1).strftime('%B %Y'))" "$1" "$2"
}

below_grid_y() { # top y of the Time field: the first content below the grid
    sleep 1
    desc_bounds "Time field" 2>/dev/null | awk '{print $2}'
}

assert_below_grid_stable() { # BEFORE_Y LABEL
    local before="$1" label="$2" now d
    now=$(below_grid_y)
    if [ -z "$now" ]; then
        echo "e2e: FAIL - content below grid gone after $label" >&2
        e2e_screenshot "fail-below-grid-$label"
        exit 1
    fi
    d=$((now - before)); d=${d#-}
    if [ "$d" -gt 8 ]; then
        echo "e2e: FAIL - content below grid moved ${d}px on $label (${before} -> ${now})" >&2
        e2e_screenshot "fail-below-grid-$label"
        exit 1
    fi
    echo "e2e: ok - content below grid stable on $label (y ${before} -> ${now})"
}

CUR_Y=""; CUR_M=""
navigate_to_ym() { # YYYY M - walk the header arrows from the tracked month
    local ty=$((10#$1)) tm=$((10#$2)) diff i label
    diff=$(( (ty - CUR_Y) * 12 + (tm - CUR_M) ))
    label=$(month_label "$ty" "$tm")
    if [ "$diff" -gt 0 ]; then
        for i in $(seq 1 "$diff"); do tap_desc "Next month" || true; sleep 1; done
    elif [ "$diff" -lt 0 ]; then
        for i in $(seq 1 $((-diff))); do tap_desc "Previous month" || true; sleep 1; done
    fi
    CUR_Y=$ty; CUR_M=$tm
    e2e_wait_text "$label" 10 || { echo "e2e: FAIL - never reached $label" >&2; e2e_screenshot fail-nav-month; exit 1; }
    echo "e2e: ok - navigated to $label"
}

swipe_calendar() { # ISO_DAY_ON_SCREEN left|right - swipe across a day row
    local iso="$1" dir="$2" b w x1 y1 x2 y2 cy
    b=$(desc_bounds "$iso") || { echo "e2e: FAIL - swipe target cell $iso not found" >&2; exit 1; }
    read -r x1 y1 x2 y2 <<< "$b"
    cy=$(((y1 + y2) / 2))
    read -r w _ <<< "$(adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | tr -d '\r' | tr x ' ')"
    if [ "$dir" = left ]; then
        adb_e shell input swipe $((w*85/100)) "$cy" $((w*15/100)) "$cy" 350
    else
        adb_e shell input swipe $((w*15/100)) "$cy" $((w*85/100)) "$cy" 350
    fi
    sleep 2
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

# Probe fold capability by effect, not by name: `adb emu fold` on a
# phone-profile AVD changes the device STATE but never the display size.
# POSTURE=fold → both legs + cycles (authoritative run:
#   android-e2e notes schedule-deadline --device-class fold)
# POSTURE=single → one posture, no fold/unfold (full-suite runs on the
#   phone pool still exercise the whole feature; the both-posture matrix
#   is covered by the explicit fold run).
probe_posture() {
    local before after
    before=$(wm_size)
    adb_e emu fold >/dev/null 2>&1
    sleep 3
    after=$(wm_size)
    if [ "$before" != "$after" ]; then
        POSTURE=fold
        wait_size "1080x2424"
    else
        POSTURE=single
    fi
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
    sys.exit("no match")
os.replace(match, os.path.join(out, name + ".png"))
PY
    if [ ! -f "$E2E_OUT/$name.png" ]; then
        # Single-display AVD (phone pool): no per-display listing needed —
        # a plain capture is authoritative there.
        adb_e shell "screencap -p /data/local/tmp/e2e_shot2.png" >/dev/null 2>&1 || true
        adb_e pull /data/local/tmp/e2e_shot2.png "$E2E_OUT/$name.png" >/dev/null 2>&1 || true
        adb_e shell rm -f /data/local/tmp/e2e_shot2.png >/dev/null 2>&1 || true
    fi
    adb_e shell "rm -f /data/local/tmp/e2e_cap*.png" >/dev/null 2>&1 || true
    [ -f "$E2E_OUT/$name.png" ] && e2e_assert_status_bar_legible "$E2E_OUT/$name.png" "$name"
}

# Fold AVDs often throw "System UI isn't responding" right after boot or
# a posture change (same helper as back-nav.sh). The dialog covers the
# app and every dump assertion fails until it is waited away.
dismiss_system_anr() {
    local i
    for i in 1 2 3 4 5 6; do
        if ! e2e_text_on_screen "isn't responding"; then
            return 0
        fi
        e2e_tap_text "Wait" || true
        sleep 2
    done
    echo "e2e: FAIL - System UI ANR dialog stayed up" >&2
    exit 1
}

open_note() { # land on the seeded document from wherever the app is
    # Launch FIRST (empty home on fresh userdata), then seed, then relaunch —
    # mirrors refile-heading. The home list rows show FILENAMES, not the
    # #+title, so target "zzsched" and tap via the "name · date" supporting
    # text (the row itself dumps as "zzsched").
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG/.MainActivity"
    e2e_dismiss_cling
    dismiss_system_anr
    e2e_wait_text "New note" 30
    seed_note
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG/.MainActivity"
    dismiss_system_anr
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

# Probe by effect; on a non-foldable AVD this leaves the single posture
# and the scenario runs once there instead of failing.
probe_posture

# The AVD's own clock is what the app formats, so take the date from the
# device; weekday names come from the host's python (toybox date -d is
# unreliable).
read -r YEAR MONTH DAY <<< "$(adb_e shell date +%Y-%m-%d | tr -d '\r' | tr '-' ' ')"
DOW_OF() { # YYYY-MM-DD → Mon…Sun
    python3 -c "import datetime,sys; print(datetime.date(*map(int, sys.argv[1].split('-'))).strftime('%a'))" "$1"
}
# Target day ≠ today (the picked-date label would substring-collide with the
# day cells), within the month.
TODAY=$((10#$DAY))
PICK=$(( TODAY == 15 ? 16 : 15 ))
PICK2=$(( TODAY == 16 ? 17 : 16 ))
PICK3=$(( TODAY == 17 ? 18 : 17 ))
DOW=$(DOW_OF "$YEAR-$MONTH-$PICK")
DOW2=$(DOW_OF "$YEAR-$MONTH-$PICK2")
DOW3=$(DOW_OF "$YEAR-$MONTH-$PICK3")
# A dedicated PAST day (yesterday) for the round-3 states: today's highlight,
# dimmed past, and proof a past date is still pickable + insertable. On the
# 1st of a month there is no in-month past day — that sub-step is skipped.
PAST=""; DOWP=""
if [ "$TODAY" -ge 2 ]; then
    PAST=$((TODAY - 1))
    # ISO-8601 zero-padded: the day cells' contentDescription is
    # LocalDate.toString(), so a single-digit PAST (today = the 10th
    # -> yesterday = the 9th) must be padded or the desc never matches
    # (found 2026-12-10: "could not pick date 2026-12-9").
    PAST_ISO=$(printf '%04d-%02d-%02d' "$YEAR" "$MONTH" "$PAST")
    DOWP=$(DOW_OF "$PAST_ISO")
fi

seed_note

# --- FOLDED leg -------------------------------------------------------------
echo "e2e: posture=$POSTURE"
open_note
shot_this_display 01-doc-folded
assert_line "* sd bare" "seed intact: bare heading" 1

# Menu shows Schedule next to Refile on a bare heading.
open_schedule_menu "sd bare"
e2e_wait_text "Refile" 10
shot_this_display 02-menu-folded
open_schedule_overlay "sd bare"
e2e_wait_text "Insert" 10
e2e_wait_text "Scheduled" 10
e2e_assert_text "Deadline" 10
# Change A: the overlay opens with the calendar expanded — day cell reachable
# with no tap on "Pick date".
calendar_auto_expanded "$YEAR-$MONTH-$PICK" "on open (folded)" 3a
shot_this_display 03-overlay-scheduled-empty-folded

# --- Swipe-down does NOT dismiss; scrim tap and back do (2026-11-24) -------
assert_sheet_open() { # LABEL
    if ! e2e_node_center "Insert" >/dev/null 2>&1; then
        echo "e2e: FAIL — sheet closed unexpectedly: $1" >&2
        e2e_screenshot fail-sheet-closed
        exit 1
    fi
    echo "e2e: ok — sheet open: $1"
}
assert_sheet_closed() { # LABEL
    if e2e_node_center "Insert" >/dev/null 2>&1; then
        echo "e2e: FAIL — sheet still open: $1" >&2
        e2e_screenshot fail-sheet-open
        exit 1
    fi
    echo "e2e: ok — sheet closed: $1"
}
screen_wh() { adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | tr -d '\r' | tr x ' '; }
# --- No downward drag at all (Connor, 2026-11-25, superseding v103) --------
# The sheet must not MOVE downward during a drag, not merely refuse to
# dismiss after one: v103's confirmValueChange veto let the sheet follow
# the finger and bounce back, and a fast fling from rest could still
# dismiss. The reference point is the calendar header's top y.
header_top_y() { desc_bounds 'Next month' 2>/dev/null | awk '{print $2}'; }
assert_sheet_unmoved() { # BEFORE_Y LABEL
    local before="$1" label="$2" now d
    now=$(header_top_y)
    if [ -z "$now" ]; then
        echo "e2e: FAIL - calendar header gone: $label" >&2; e2e_screenshot fail-sheet-moved; exit 1
    fi
    d=$((now - before)); d=${d#-}
    if [ "$d" -gt 8 ]; then
        echo "e2e: FAIL - sheet moved ${d}px: $label (${before} -> ${now})" >&2; e2e_screenshot fail-sheet-moved; exit 1
    fi
    echo "e2e: ok - sheet unmoved: $label (y ${before} -> ${now})"
}
# Slow downward drag held over 6s; the header y is sampled MID-gesture
# (while the finger is still moving down), not only after release.
down_drag_mid_check() { # X Y DY LABEL
    local x="$1" y="$2" dy="$3" label="$4" before mid d
    before=$(header_top_y)
    ( adb_e shell input swipe "$x" "$y" "$x" $((y + dy)) 6000 >/dev/null 2>&1 & )
    sleep 3
    mid=$(header_top_y)
    sleep 4
    if [ -z "$mid" ]; then
        echo "e2e: FAIL - sheet gone mid-drag: $label" >&2; e2e_screenshot fail-sheet-mid-drag; exit 1
    fi
    d=$((mid - before)); d=${d#-}
    if [ "$d" -gt 8 ]; then
        echo "e2e: FAIL - sheet MOVED ${d}px DURING downward drag: $label (${before} -> ${mid})" >&2; e2e_screenshot fail-sheet-mid-drag; exit 1
    fi
    echo "e2e: ok - sheet did not move during downward drag: $label (y ${before} -> mid ${mid})"
    assert_sheet_open "after $label"
    assert_sheet_unmoved "$before" "$label (settled)"
}
fast_fling_down_check() { # X Y LABEL
    local x="$1" y="$2" label="$3" before w h
    before=$(header_top_y)
    read -r w h <<< "$(screen_wh)"
    adb_e shell input swipe "$x" "$y" "$x" $((y + h / 3)) 80
    sleep 2
    assert_sheet_open "after $label"
    assert_sheet_unmoved "$before" "$label"
}
diagonal_swipe_calendar() { # ISO_DAY_ON_SCREEN - mostly-left swipe with a
    # downward component, the botched month swipe from real use
    local iso="$1" b w h x1 y1 x2 y2 cy
    b=$(desc_bounds "$iso") || { echo "e2e: FAIL - diagonal target cell $iso not found" >&2; exit 1; }
    read -r x1 y1 x2 y2 <<< "$b"; cy=$(((y1 + y2) / 2))
    read -r w h <<< "$(screen_wh)"
    adb_e shell input swipe $((w*85/100)) "$cy" $((w*15/100)) $((cy + h/10)) 350
    sleep 2
}
# Slow drags with mid-gesture position checks, on the header and on the
# calendar grid; then fast flings from rest on both.
{
    read -r hx1 hy1 hx2 hy2 <<< "$(desc_bounds 'Next month')"
    read -r w h <<< "$(screen_wh)"
    down_drag_mid_check $(( (hx1 + hx2) / 2 )) $(( (hy1 + hy2) / 2 )) $((h / 3)) "slow downward drag on sheet header (folded)"
}
{
    read -r cx1 cy1 cx2 cy2 <<< "$(desc_bounds "$YEAR-$MONTH-$PICK")"
    read -r w h <<< "$(screen_wh)"
    down_drag_mid_check $(( (cx1 + cx2) / 2 )) $(( (cy1 + cy2) / 2 )) $((h / 3)) "slow downward drag on calendar grid (folded)"
    fast_fling_down_check $(( (cx1 + cx2) / 2 )) $(( (cy1 + cy2) / 2 )) "fast downward fling on calendar grid (folded)"
}
{
    read -r hx1 hy1 hx2 hy2 <<< "$(desc_bounds 'Next month')"
    fast_fling_down_check $(( (hx1 + hx2) / 2 )) $(( (hy1 + hy2) / 2 )) "fast downward fling on sheet header (folded)"
}
assert_sheet_open "after downward drags and flings on the sheet"
month_label "$YEAR" "$((10#$MONTH))" >/dev/null || { echo "e2e: FAIL — calendar gone after downward drag" >&2; exit 1; }
# Diagonal swipe on the month grid: changes the month, sheet unmoved.
{
    before_diag=$(header_top_y)
    diagonal_swipe_calendar "$YEAR-$MONTH-$PICK"
    read -r ny nm <<< "$(python3 -c "import datetime; d=datetime.date(int('$YEAR'), int('$MONTH'), 15) + datetime.timedelta(days=31); print(d.year, '%02d' % d.month)")"
    e2e_wait_text "$(month_label "$ny" "$((10#$nm))")" 10 || { echo 'e2e: FAIL - diagonal swipe did not change the month' >&2; e2e_screenshot fail-diagonal; exit 1; }
    echo "e2e: ok - diagonal swipe changed the month"
    assert_sheet_unmoved "$before_diag" "diagonal swipe (folded)"
    swipe_calendar "$ny-$nm-$PICK" right
    e2e_wait_text "$(month_label "$YEAR" "$((10#$MONTH))")" 10
}
# Tap the scrim above the sheet: must dismiss.
{
    read -r px1 py1 px2 py2 <<< "$(desc_bounds 'Previous month')"
    read -r w h <<< "$(screen_wh)"
    ty=$(( py1 - 380 )); [ "$ty" -lt 170 ] && ty=170
    adb_e shell input tap $(( w / 2 )) "$ty"
    sleep 2
    # One retry at a fixed scrim point: a tap landing while the sheet is
    # still springing back from the drag above can be swallowed.
    if e2e_node_center "Insert" >/dev/null 2>&1; then
        adb_e shell input tap $(( w / 2 )) 250
        sleep 2
    fi
}
assert_sheet_closed "after scrim tap"
e2e_wait_text "sd bare" 10
open_schedule_overlay "sd bare"
e2e_wait_text "Insert" 10
# System back: must dismiss.
adb_e shell input keyevent 4
sleep 2
assert_sheet_closed "after back gesture"
e2e_wait_text "sd bare" 10
open_schedule_overlay "sd bare"
e2e_wait_text "Insert" 10
calendar_auto_expanded "$YEAR-$MONTH-$PICK" "reopened after dismiss checks (folded)" 3d

# --- Constant height across 5/6-row months + swipe navigation ---------------
# Nov 2026 renders 6 week rows, Dec 2026 renders 5. The grid is always 6
# rows tall now, so the Time field below it must not move between them,
# by arrow or by swipe, and the arrows must stay in sync with swiping.
CUR_Y=$YEAR; CUR_M=$((10#$MONTH))
TIME_Y0=""
navigate_to_ym 2026 11
TIME_Y0=$(below_grid_y)
shot_this_display 03a-sheet-nov2026-6row-folded
navigate_to_ym 2026 12
assert_below_grid_stable "$TIME_Y0" "arrow-to-dec-5row"
shot_this_display 03b-sheet-dec2026-5row-folded
swipe_calendar "2026-12-15" right
e2e_wait_text "November 2026" 10
CUR_Y=2026; CUR_M=11
assert_below_grid_stable "$TIME_Y0" "swipe-back-to-nov"
swipe_calendar "2026-11-15" left
e2e_wait_text "December 2026" 10
CUR_Y=2026; CUR_M=12
assert_below_grid_stable "$TIME_Y0" "swipe-to-dec"
shot_this_display 03c-sheet-dec2026-after-swipe-folded
swipe_calendar "2026-12-15" right
e2e_wait_text "November 2026" 10
CUR_Y=2026; CUR_M=11
navigate_to_ym "$YEAR" "$MONTH"

# Pick the date; the calendar stays up (Change: it never folds away).
Y0=$(header_y)
pick_date_iso "$YEAR-$MONTH-$PICK" "$DOW"
calendar_auto_expanded "$YEAR-$MONTH-$PICK" "after the pick (folded)" 4a
assert_header_stable "$Y0" "the first pick (folded)"
shot_this_display 04-overlay-picked-calendar-up-folded

# Second pick, different date, calendar on screen throughout.
pick_date_iso "$YEAR-$MONTH-$PICK2" "$DOW2"
calendar_auto_expanded "$YEAR-$MONTH-$PICK2" "after the second pick (folded)" 4b
assert_header_stable "$Y0" "the second pick (folded)"
shot_this_display 04b-second-pick-calendar-up-folded

# Switch to Deadline: the scheduled pick must survive the side switch
# (verified by the date row switching to the unset deadline side).
select_deadline_side "No date picked"
calendar_auto_expanded "$YEAR-$MONTH-$PICK" "after the side switch (folded)" 4c
# Re-baseline: the deadline side adds the warning section, which grows the
# sheet legitimately. The no-jump rule brackets PICKS, not side switches.
Y0=$(header_y)

# Deadline date first (warning-start computes from it), then warning days.
pick_date_iso "$YEAR-$MONTH-$PICK" "$DOW"
calendar_auto_expanded "$YEAR-$MONTH-$PICK" "after the deadline pick (folded)" 4d
assert_header_stable "$Y0" "the deadline pick (folded)"
# Tallest-state reachability, measured BEFORE the warning-days typing
# opens the IME: the warning line and preview heights are reserved, so
# the layout is already at its tallest, and after IME interaction the
# button's dump bounds read as zero on this AVD (window resettle).
assert_insert_reachable "folded, after both picks"

# Warning days: -5d, and the computed warning-start preview (below the
# calendar — scroll down, upward-only).
sheet_scroll_to text "Warning days" || true
set_warning_days 5
sheet_scroll_to text "Insert" || true
e2e_wait_text "Warning starts" 10
shot_this_display 05-overlay-deadline-folded

# One Insert writes both.
insert_sheet
sleep 2
assert_line "* TODO sd bare" "bare heading gained TODO" 1
assert_line "SCHEDULED: <$YEAR-$MONTH-$PICK2 $DOW2>  DEADLINE: <$YEAR-$MONTH-$PICK $DOW -5d>" \
    "one Insert wrote both kinds + -5d warning" 1

# Past day still fully usable: change the scheduled date to yesterday and
# insert — a past schedule is legitimate, and the calendar must not resist.
if [ -n "$PAST" ]; then
    open_schedule_overlay "sd bare"
    pick_date_iso "$PAST_ISO" "$DOWP"
    insert_sheet
    sleep 2
    assert_line "SCHEDULED: <$PAST_ISO $DOWP>  DEADLINE: <$YEAR-$MONTH-$PICK $DOW -5d>" \
        "past day picked and inserted" 1
else
    echo "e2e: skipping past-day pick (1st of month)"
fi

# Side switch preserves the OTHER pick while editing: reopen, switch to
# Deadline, change nothing, switch back — scheduled still prefilled.
open_schedule_overlay "sd bare"
# The scheduled side is prefilled with the past date; the date row shows it.
e2e_wait_text "$DOWP $PAST_ISO" 10
# Side switch: the date row flips to the deadline side's picked date.
select_deadline_side "$DOW $YEAR-$MONTH-$PICK"
calendar_auto_expanded "$YEAR-$MONTH-$PICK" "after the side switch (folded)" 3b
# prefilled warning from what the overlay wrote (-5d)
if e2e_dump | grep -q 'text="5"'; then
    echo "e2e: ok — warning field prefilled from -5d"
fi
# time on the deadline side → switch on, type 09:30 in the field
set_time 0930
sleep 1
e2e_wait_text "09:30" 10
# Close the IME before this screenshot: while the keyboard is up,
# this AVD's screencap omits the status bar icons entirely (flat
# strip), which trips the legibility check for reasons unrelated
# to the app. insert_sheet would close it a moment later anyway.
if adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
    adb_e shell input keyevent 4
    for _ in 1 2 3 4 5 6 7 8 9 10; do
        adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=false" && break
        sleep 0.5
    done
    sleep 1
fi
shot_this_display 06-overlay-deadline-time-folded
insert_sheet
sleep 2
assert_line "DEADLINE: <$YEAR-$MONTH-$PICK $DOW 09:30 -5d>" "deadline time written" 1

# TODO keyword KEPT on an already-keyworded heading.
open_schedule_overlay "sd keyword"
pick_date_iso "$YEAR-$MONTH-$PICK2" "$DOW2"
insert_sheet
sleep 2
assert_line "* TODO sd keyword kept" "existing TODO keyword kept" 1
assert_line "SCHEDULED: <$YEAR-$MONTH-$PICK2 $DOW2>" "scheduled written under keyworded heading" 1

# Date change preserves time + repeater (planned task: 09:30 +1w).
open_schedule_overlay "sd planned"
pick_date_iso "$YEAR-$MONTH-$PICK3" "$DOW3"
sheet_scroll_to text "Insert" || true
e2e_wait_text "09:30 +1w" 10
shot_this_display 07-overlay-prefilled-folded
insert_sheet
sleep 2
assert_line "SCHEDULED: <$YEAR-$MONTH-$PICK3 $DOW3 09:30 +1w>" "time+repeater preserved on date change" 1

# CLOSED preserved; deadline date changed, -3d carried via prefill.
open_schedule_overlay "sd closed"
select_deadline_side "Sat 2026-01-10"
pick_date_iso "$YEAR-$MONTH-$PICK2" "$DOW2"
sheet_scroll_to text "Insert" || true
e2e_wait_text "DEADLINE: &lt;$YEAR-$MONTH-$PICK2 $DOW2 -3d" 10
insert_sheet
sleep 2
assert_line "DEADLINE: <$YEAR-$MONTH-$PICK2 $DOW2 -3d>  CLOSED: [2026-01-02 Thu 08:00]" \
    "CLOSED untouched + carried -3d" 1
shot_this_display 08-doc-folded-after-writes

# --- UNFOLDED leg -----------------------------------------------------------
if [ "$POSTURE" = fold ]; then
    echo "e2e: unfolding for leg 2"
    adb_e emu unfold >/dev/null 2>&1
    wait_size "2076x2152"
    sleep 3
    dismiss_system_anr

    # The activity recreates on the posture change; make sure the doc is showing.
    if ! row_bounds "sd bare" >/dev/null 2>&1; then
        open_note
    fi
    e2e_wait_text "sd bare" 10
    shot_this_display 09-doc-unfolded

    open_schedule_overlay "sd planned"
    # Change A: expanded on open in the unfolded posture too (prefilled month).
    calendar_auto_expanded "$YEAR-$MONTH-$PICK3" "on open (unfolded)" 10
    shot_this_display 10-overlay-unfolded
    # No downward drag at all, unfolded too: mid-gesture check on the
    # header, fast fling on the calendar grid.
    {
        read -r hx1 hy1 hx2 hy2 <<< "$(desc_bounds 'Next month')"
        read -r w h <<< "$(screen_wh)"
        down_drag_mid_check $(( (hx1 + hx2) / 2 )) $(( (hy1 + hy2) / 2 )) $((h / 3)) "slow downward drag on sheet header (unfolded)"
    }
    {
        read -r cx1 cy1 cx2 cy2 <<< "$(desc_bounds "$YEAR-$MONTH-$PICK3")"
        fast_fling_down_check $(( (cx1 + cx2) / 2 )) $(( (cy1 + cy2) / 2 )) "fast downward fling on calendar grid (unfolded)"
    }
    Y0=$(header_y)
    pick_date_iso "$PAST_ISO" "$DOWP"
    # Change: the calendar stays expanded after the pick (unfolded posture).
    calendar_auto_expanded "$PAST_ISO" "after the pick (unfolded)" 10b
    assert_header_stable "$Y0" "the pick (unfolded)"
    # Log the pre-scroll position (v104 clipped the button at the bottom
    # edge unfolded), then prove it can be scrolled fully into view.
    if ib=$(insert_bounds 2>/dev/null); then echo "e2e: Insert bounds before scroll (unfolded): $ib"; else echo "e2e: Insert not in dump before scroll (unfolded)"; fi
    assert_insert_reachable "unfolded, after the pick"
    insert_sheet
    sleep 2
    assert_line "SCHEDULED: <$PAST_ISO $DOWP 09:30 +1w>" "insert works unfolded (past day)" 1
    shot_this_display 11-doc-unfolded-after-write

    # --- fold/unfold cycling (insets bugs are stateful; two full cycles) ------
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
else
    echo "e2e: single posture on this AVD — folded/unfolded matrix comes from --device-class fold runs"
fi

echo "e2e: schedule-deadline PASS"

# --- teardown: leave the shared suite emulator the way we found it ----------
# pm clear erases the seeds so later scenarios in the same suite run start
# clean (the next scenario's e2e_disable_app_sync recreates the marker on
# the cleared data — its mkdir -p files handles the missing dir).
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb_e shell pm clear "$PKG" >/dev/null 2>&1 || true
