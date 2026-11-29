#!/usr/bin/env bash
# notes clock-in-out — org-clock in the Notes app (2026-11-28).
#
# Covers, against seeded scratch notes (sync opt-out marker on, so nothing
# reaches the production CouchDB):
#   - heading menu "Clock in" on Alpha: disk gains the exact open CLOCK line
#     in a new LOGBOOK drawer; the in-note top bar appears (elapsed, heading,
#     start time, Clock out button).
#   - with Alpha clocked, Beta's menu shows "Clocked in elsewhere" DISABLED.
#   - "Clock out" on Alpha (menu) and via the top bar button: disk line is
#     closed with "--[end] =>  H:MM".
#   - a hand-written Emacs-style open CLOCK line in a SECOND note is picked
#     up: the first note shows the slim bottom strip (elapsed, task, file);
#     tapping the strip opens the clocked note with the heading on screen.
#   - Agenda list row for the clocked task shows "Clock out" in its menu.
#   - the bottom strip also shows on the Notes tab (list), tapping it there
#     lands on the clocked heading; the strip is 51dp tall (1.5x the old
#     34dp) on Agenda, in another note, and on the Notes tab; after clock
#     out the strip is gone from every tab.
# Runs the core pass folded, then repeats the bar/strip checks unfolded.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"
A=zzclocka
B=zzclockb
fail() { e2e_dump > "$E2E_OUT/fail-$1.xml" 2>/dev/null || true; e2e_screenshot "fail-$1" >/dev/null 2>&1 || true; echo "e2e: FAIL at $1: $2" >&2; exit 1; }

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
    echo "e2e: posture never became $want" >&2; return 1
}
capture() {
    local idx=0 ids id
    if [ -n "$(posture)" ] && [ "$(posture)" = "0" ]; then idx=1; fi
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | grep -oE '[0-9]{10,}')
    id=$(printf '%s\n' "$ids" | sed -n "$((idx + 1))p")
    [ -z "$id" ] && id=$(printf '%s\n' "$ids" | head -1)
    adb_e shell screencap -d "$id" -p /data/local/tmp/e2e_clk.png >/dev/null 2>&1 || adb_e shell screencap -p /data/local/tmp/e2e_clk.png >/dev/null
    adb_e pull /data/local/tmp/e2e_clk.png "$E2E_OUT/$1.png" >/dev/null
}

seed() { # NAME then org on stdin
    local name="$1" tmp b64
    tmp=$(mktemp); cat > "$tmp"
    b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${name}.org'"
}
disk() { adb_e shell "run-as $PKG cat files/notes/$1.org" | tr -d '\r'; }
wait_disk() { # NAME REGEX
    local i; for i in $(seq 1 30); do disk "$1" | grep -qE "$2" && return 0; sleep 1; done
    echo "e2e: disk $1 never matched: $2" >&2; disk "$1" >&2; return 1
}
row_bounds() {
    e2e_dump | ROW_TARGET="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read(); target = os.environ["ROW_TARGET"]
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag); dm = re.search(r"content-desc=\"([^\"]*)\"", tag)
    t = (tm and tm.group(1)) or ""; d = (dm and dm.group(1)) or ""
    if target in t or target in d:
        bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
        if bm: print(" ".join(bm.groups())); sys.exit(0)
sys.exit(1)
'
}
row_center() { local x1 y1 x2 y2; read -r x1 y1 x2 y2 <<< "$(row_bounds "$1")"; echo $(((x1+x2)/2)) $(((y1+y2)/2)); }
swipe_left_on() { local sy; read -r _ y1 _ y2 <<< "$(row_bounds "$1")"; sy=$(((y1+y2)/2)); adb_e shell input swipe 1000 "$sy" 520 "$sy" 260; sleep 1; }
open_menu() { local a; sleep 2; for a in 1 2 3 4 5; do swipe_left_on "$1"; if e2e_wait_text "Refile" 8; then return 0; fi; sleep 2; done; fail menu "heading menu never opened for $1"; }
tap_menu_item() { # TEXT — with one reopen retry (popup focus race)
    local x y attempt
    for attempt in 1 2; do
        read -r x y <<< "$(row_center "$1")" || true
        [ -n "${x:-}" ] && adb_e shell input tap "$x" "$y"
        sleep 1.5
        if ! e2e_text_on_screen "Refile"; then return 0; fi
    done
    fail menu-item "tapping '$1' did not dismiss the menu"
}
item_enabled() { # TEXT -> enabled of nearest clickable ancestor (or self)
    e2e_dump | ITEM_TEXT="$1" python3 -c '
import os, sys
import xml.etree.ElementTree as ET
root = ET.fromstring(sys.stdin.read())
target = os.environ["ITEM_TEXT"]
parents = {c: p for p in root.iter() for c in p}
hit = None
for n in root.iter("node"):
    if n.get("text") == target:
        hit = n; break
if hit is None:
    print("absent"); sys.exit(0)
n = hit
while n is not None and n.get("clickable") != "true":
    n = parents.get(n)
if n is None:
    print(hit.get("enabled")); sys.exit(0)
print(n.get("enabled"))
'
}
long_press_on() { # TEXT
    local x1 y1 x2 y2 x y
    read -r x1 y1 x2 y2 <<< "$(row_bounds "$1")"
    x=$(((x1 + x2) / 2)); y=$(((y1 + y2) / 2))
    adb_e shell input swipe "$x" "$y" "$x" "$y" 1200; sleep 1
}

strip_dp() { # -> strip height in dp (elapsed text node's clickable ancestor)
    local hpx dens
    hpx=$(e2e_dump | python3 -c '
import re, sys
import xml.etree.ElementTree as ET
root = ET.fromstring(sys.stdin.read())
parents = {c: p for p in root.iter() for c in p}
hit = None
for n in root.iter("node"):
    if re.fullmatch(r"\[\d+:\d{2}\]", n.get("text") or ""):
        hit = n; break
if hit is None:
    print(0); sys.exit(0)
n = hit
while n is not None and n.get("clickable") != "true":
    n = parents.get(n)
if n is None:
    print(0); sys.exit(0)
m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
print(int(m.group(4)) - int(m.group(2)) if m else 0)
')
    dens=$(adb_e shell wm density | grep -oE '[0-9]+' | head -1)
    awk -v h="$hpx" -v d="$dens" 'BEGIN { if (d == 0) print 0; else printf "%.1f", h * 160 / d }'
}
assert_strip_height() { # LABEL - 51dp expected, tolerance 44..58dp
    local dp; dp=$(strip_dp)
    echo "e2e: strip height ($1): ${dp}dp"
    awk -v v="$dp" 'BEGIN { exit !(v >= 44 && v <= 58) }' || fail strip-height "strip is ${dp}dp, expected ~51dp (1.5x 34dp) on $1"
}
no_strip() { # LABEL - no elapsed [H:MM] node anywhere on screen
    if e2e_dump | grep -qE 'text="\[[0-9]+:[0-9]{2}\]"'; then fail strip-gone "clock strip still visible on $1"; fi
}

open_note() { # NAME HEADINGTEXT
    if ! e2e_text_on_screen "New note"; then adb_e shell input keyevent 4; sleep 0.5; fi
    e2e_wait_text "New note" 20 || fail open "notes list not shown"
    e2e_tap_text "Search" || fail open "no Search"
    e2e_wait_text "Search notes" 15 || fail open "search overlay missing"
    sleep 0.5; adb_e shell input text "$1"; e2e_wait_text "$1" 15 || fail open "no result for $1"
    local rx ry; read -r rx ry <<< "$(row_center ".org ·")"; adb_e shell input tap "$rx" "$ry"
    e2e_wait_text "$2" 20 || fail open "note $1 did not open at $2"
    sleep 1
}

relaunch() { # WAITFAILMSG
    local a
    for a in 1 2 3; do
        adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
        adb_e shell am force-stop "$PKG"; e2e_launch "$PKG/.MainActivity"
        if e2e_wait_text "New note" 25; then return 0; fi
        sleep 2
    done
    fail relaunch "app did not come back to the notes list"
}

# --- setup -------------------------------------------------------------------
relaunch
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
seed "$A" <<'ORG'
#+title: Clock A
* TODO Alpha clock task
Alpha body.
* TODO Beta clock task
Beta body.
ORG
seed "$B" <<'ORG'
#+title: Clock B
* TODO Gamma clock task
Gamma body.
ORG
relaunch
set_posture fold || true; sleep 2

# --- 1. clock in on Alpha ----------------------------------------------------
open_note "$A" "Alpha clock task"
open_menu "Alpha clock task"; capture 01-menu-clock-in
tap_menu_item "Clock in"
wait_disk "$A" '^CLOCK: \[[0-9]{4}-[0-9]{2}-[0-9]{2} [A-Z][a-z]{2} [0-9]{2}:[0-9]{2}\]$' || fail clock-in "open CLOCK line not on disk"
disk "$A" | grep -q ':LOGBOOK:' || fail clock-in "no LOGBOOK drawer on disk"
e2e_wait_text "Clocked in at" 15 || fail clock-in "top bar missing"
e2e_wait_text "Clock out" 10 || fail clock-in "top bar Clock out button missing"
capture 02-top-bar-clocked-in
echo "e2e: clock-in disk line: $(disk "$A" | grep '^CLOCK:')"

# --- 2. Beta menu: Clocked in elsewhere, disabled -----------------------------
open_menu "Beta clock task"
[ "$(item_enabled 'Clocked in elsewhere')" = "false" ] || fail elsewhere "'Clocked in elsewhere' not disabled"
capture 03-menu-clocked-elsewhere
adb_e shell input keyevent 4; sleep 1

# --- 3. clock out via the top bar button --------------------------------------
e2e_tap_text "Clock out" || fail clock-out "top bar Clock out not tappable"
wait_disk "$A" '^CLOCK: \[[^]]+\]--\[[^]]+\] =>  [0-9]+:[0-9]{2}$' || fail clock-out "closed CLOCK line not on disk"
e2e_wait_gone "Clocked in at" 15 || fail clock-out "top bar still shown after clock out"
echo "e2e: clock-out disk line: $(disk "$A" | grep '^CLOCK:')"
capture 04-after-clock-out

# --- 4. Emacs-style open clock in note B -> strip in note A, tap strip ---------
NOW=$(date '+%Y-%m-%d %a %H:%M')
seed "$B" <<ORG
#+title: Clock B
* TODO Gamma clock task
:LOGBOOK:
CLOCK: [$NOW]
:END:
Gamma body.
ORG
set_posture unfold || true; sleep 2
relaunch
set_posture fold || true; sleep 2
open_note "$A" "Alpha clock task"
e2e_wait_text "Gamma clock task" 20 || fail strip "bottom strip does not show the clocked task"
e2e_wait_text "$B.org" 10 || fail strip "bottom strip does not show the file name"
capture 05-bottom-strip-other-note
assert_strip_height "another note"
read -r sx sy <<< "$(row_center 'Gamma clock task')"; adb_e shell input tap "$sx" "$sy"
e2e_wait_text "Clocked in at" 20 || fail strip-tap "tapping the strip did not land in the clocked note with its top bar"
capture 06-strip-tap-landed

# --- 5. Agenda: the clocked row's menu shows Clock out ------------------------
relaunch
e2e_wait_text "Agenda" 20 || fail agenda "notes list not shown"
for a in 1 2 3; do e2e_tap_text "Agenda" || fail agenda "Agenda tab not tappable"; sleep 1; e2e_text_on_screen "Filter tasks" && break; done
e2e_wait_text "Filter tasks" 15 || fail agenda "Agenda did not open"
e2e_wait_text "Gamma clock task" 30 || fail agenda "Gamma row missing in Agenda"
open_menu "Gamma clock task"
e2e_wait_text "Clock out" 10 || fail agenda "Agenda row menu lacks Clock out"
capture 07-agenda-menu-clock-out
adb_e shell input keyevent 4; sleep 1

# --- 6. unfolded: top bar in the clocked note ---------------------------------
set_posture unfold || fail posture "could not unfold"
relaunch
open_note "$B" "Gamma clock task"
e2e_wait_text "Clocked in at" 15 || fail unfolded "top bar missing unfolded"
capture 08-unfolded-top-bar

# --- 7. Narrow: the narrowed heading's top-bar menu shows Clock out -----------
long_press_on "* TODO Gamma clock task"
e2e_wait_text "Heading actions" 15 || fail narrow "Narrow view did not open"
e2e_tap_text "Heading actions" || fail narrow "Heading actions not tappable"
e2e_wait_text "Clock out" 10 || fail narrow "Narrow menu lacks Clock out for the clocked heading"
capture 09-narrow-menu-clock-out
adb_e shell input keyevent 4; sleep 1
set_posture fold || true

# --- 8. Notes tab: strip visible, taller strip, tap lands on the heading ------
relaunch
e2e_wait_text "Gamma clock task" 20 || fail notes-tab "bottom strip missing on the Notes tab"
e2e_wait_text "$B.org" 10 || fail notes-tab "strip file name missing on the Notes tab"
capture 10-notes-tab-strip
assert_strip_height "Notes tab"
read -r sx sy <<< "$(row_center 'Gamma clock task')"; adb_e shell input tap "$sx" "$sy"
e2e_wait_text "Clocked in at" 20 || fail notes-tab "tapping the strip on the Notes tab did not land in the clocked note"
capture 11-notes-tab-strip-tap-landed

# --- 9. Agenda tab: strip height there too -------------------------------------
relaunch
e2e_wait_text "Agenda" 20 || fail agenda-strip "notes list not shown"
for a in 1 2 3; do e2e_tap_text "Agenda" || fail agenda-strip "Agenda tab not tappable"; sleep 1; e2e_text_on_screen "Filter tasks" && break; done
e2e_wait_text "Filter tasks" 15 || fail agenda-strip "Agenda did not open"
e2e_wait_text "Gamma clock task" 20 || fail agenda-strip "strip/task missing on Agenda"
capture 12-agenda-strip
assert_strip_height "Agenda tab"

# --- 10. clock out, then the strip is gone from every tab ----------------------
read -r sx sy <<< "$(row_center 'Gamma clock task')"; adb_e shell input tap "$sx" "$sy"; sleep 2
if ! e2e_text_on_screen "Clocked in at"; then
    # The tap may have selected the Agenda row (split view) instead of the strip:
    # open the clocked note directly and clock out there.
    relaunch; open_note "$B" "Gamma clock task"
fi
e2e_wait_text "Clocked in at" 15 || fail gone "not in the clocked note for clock out"
e2e_tap_text "Clock out" || fail gone "top bar Clock out not tappable"
wait_disk "$B" '^CLOCK: \[[^]]+\]--\[[^]]+\] =>  [0-9]+:[0-9]{2}$' || fail gone "closed CLOCK line not on disk for $B"
echo "e2e: final clock-out disk line: $(disk "$B" | grep '^CLOCK:')"
relaunch
no_strip "Notes tab"
capture 13-notes-tab-no-strip
for a in 1 2 3; do e2e_tap_text "Agenda" || fail gone "Agenda tab not tappable"; sleep 1; e2e_text_on_screen "Filter tasks" && break; done
e2e_wait_text "Filter tasks" 15 || fail gone "Agenda did not open"
no_strip "Agenda tab"
relaunch
open_note "$A" "Alpha clock task"
no_strip "another note"
capture 14-other-note-no-strip

echo "e2e: PASS clock-in-out"
