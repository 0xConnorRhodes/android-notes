#!/usr/bin/env bash
# notes link-picker - Option A editor link picker.
# Folded pass: open seeded source note in editor, tap toolbar Link,
# fuzzy-filter notes ("zzlnkgrd"), tap target note row -> whole-note
# link inserted and saved on disk.
# Unfolded pass (fold AVD only): reopen editor, Link, tap target's "#"
# button -> same sheet drills to headings with pinned "Link to whole
# note" row, filter "bds", tap Beds -> heading link inserted on disk.
# Screenshots in both postures with status-bar contrast asserts.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"
SRC=zzlinksrc
TGT=zzlinkgarden

seed() { # NAME CONTENT
    local tmp b64
    tmp=$(mktemp); printf '%s' "$2" > "$tmp"; b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/$1.org'"
}
disk_has() { # FRAGMENT FILE
    local i
    for i in $(seq 1 40); do
        adb_e shell "run-as $PKG cat files/notes/$2.org" 2>/dev/null | grep -qF -- "$1" && return 0
        sleep 1
    done
    echo "e2e: disk $2 missing: $1" >&2; return 1
}
posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
set_posture() { # fold|unfold
    local want="$1" target=0 waited
    [ -n "$(posture)" ] || return 0
    [ "$want" = unfold ] && target=2
    if [ "$(posture)" != "$target" ]; then
        if [ "$want" = fold ]; then adb_e emu fold >/dev/null 2>&1; else adb_e emu unfold >/dev/null 2>&1; fi
    fi
    waited=0
    while [ "$(posture)" != "$target" ] && [ "$waited" -lt 30 ]; do sleep 1; waited=$((waited+1)); done
    sleep 3
}
shot() { # NAME
    e2e_screenshot "$1"
    e2e_assert_status_bar_legible "$E2E_OUT/$1.png" "$1" || { echo "e2e: status bar illegible in $1" >&2; exit 1; }
}
# Tap the toolbar Link button: the bar scrolls horizontally, so swipe
# it left until the Link node appears, then tap by content-desc.
tap_link_button() {
    local i y
    for i in $(seq 1 12); do
        if e2e_tap_desc "Link" 2>/dev/null; then sleep 1; return 0; fi
        y=$(e2e_dump | python3 -c '
import re,sys
for n in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    if "content-desc=\"Undo\"" in n.group(0):
        b=re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\", n.group(0))
        if b: print((int(b.group(2))+int(b.group(4)))//2); break
')
        [ -n "$y" ] || y=1000
        adb_e shell input swipe 700 "$y" 200 "$y" 300 >/dev/null 2>&1 || true
        sleep 1
    done
    echo "e2e: Link button not reachable" >&2; exit 1
}
open_editor() {
    adb_e shell am force-stop "$PKG"
    e2e_launch "$PKG"
    e2e_wait_text "New note" 60
    sleep 1
    e2e_tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 0.5
    adb_e shell input text "$SRC"
    e2e_wait_text "$SRC" 15
    e2e_tap_text "$SRC"
    e2e_wait_text "Edit" 20
    e2e_tap_text "Edit"
    e2e_wait_text "Insert headline" 15
    sleep 1
}
hide_ime() {
    if adb_e shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
        adb_e shell input keyevent 66; sleep 1
    fi
}

adb_e shell am force-stop "$PKG"
e2e_launch "$PKG"
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
e2e_wait_text "New note" 60
seed "$SRC" "* Source note
body text here
"
seed "$TGT" "* Beds
raised beds
** North bed
* Paths
gravel
"

# ---- folded: whole-note link -------------------------------------------
set_posture fold
open_editor
tap_link_button
e2e_wait_text "Insert link" 20
e2e_wait_text "Search notes" 10
shot 01-picker-folded
adb_e shell input text "zzlnkgrd"
sleep 2
e2e_wait_text "$TGT" 15
shot 02-picker-filtered
hide_ime
e2e_tap_text "$TGT"
sleep 2
disk_has "[[file:zzlinkgarden.org][zzlinkgarden]]" "$SRC"
shot 03-whole-link-inserted

# ---- unfolded: heading link via drill-in --------------------------------
set_posture unfold
open_editor
tap_link_button
e2e_wait_text "Insert link" 20
adb_e shell input text "zzlnkgrd"
sleep 2
e2e_wait_text "$TGT" 15
hide_ime
# The "#" headings button for the (single filtered) target row.
e2e_tap_desc "Headings in $TGT"
sleep 2
e2e_wait_text "Link to whole note" 15
e2e_wait_text "Beds" 10
shot 04-headings-unfolded
adb_e shell input text "bds"
sleep 2
hide_ime
e2e_tap_text "Beds"
sleep 2
disk_has "[[file:zzlinkgarden.org::*Beds][Beds]]" "$SRC"
shot 05-heading-link-inserted

echo "notes link-picker: OK"
