#!/usr/bin/env bash
# notes agenda-tab-swipe — tap-only tab switching + Agenda heading swipes.
#
# Connor, 2026-11-27:
#   1. No swipe between the Notes and Agenda tabs. The home pager has
#      userScrollEnabled=false; switching happens by tapping the tab only.
#      A horizontal swipe over tab content must never switch tabs.
#   2. Agenda task headers take the view-mode heading swipes (the shared
#      HeadingSwipeRow): swipe RIGHT cycles the TODO state, swipe LEFT
#      opens the heading sub-menu (Refile / Schedule). This applies to the
#      task rows in the Agenda list and to headings in the Agenda reader
#      pane (which used to disable the gestures so the drag could switch
#      tabs).
#
# Per posture (folded + unfolded, with status-bar legibility shots):
#   - swipe left AND right over the Notes tab content: still on Notes
#     (bounds-checked: the Agenda task is composed off-screen by the
#     pager, so text presence alone does not prove visibility).
#   - tap the Agenda tab: the task list appears.
#   - swipe right on the task row: TODO -> DONE on disk, row leaves the
#     list (DONE entries are filtered out of the agenda).
#   - swipe left on the second task's row: the Refile/Schedule menu opens.
#   - tap that task: split reader opens; swipe right on its heading:
#     TODO -> DONE on disk; swipe left: the menu opens again.
# Sync stays off (e2e_no_sync) so the seeded note never reaches CouchDB.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
NOTE=zzagendatask
TASK="Agenda swipe task"
READER_TASK="Reader swipe task"

fail() { echo "e2e: FAIL - $1" >&2; e2e_dump > "$E2E_OUT/fail.xml" 2>/dev/null || true; exit 1; }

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

seed_note() {
    local tmp b64
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    sleep 1
    tmp=$(mktemp)
    cat > "$tmp" <<'ORG'
#+title: Agenda Swipe E2E
* TODO Agenda swipe task
task body marker
* TODO Reader swipe task
reader body marker
* Plain heading
plain body
ORG
    b64=$(base64 -w0 "$tmp"); rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${NOTE}.org'"
}

disk_has() { # SUBSTRING — poll the on-disk note
    local i
    for i in $(seq 1 30); do
        adb_e shell "run-as $PKG cat files/notes/${NOTE}.org 2>/dev/null" | grep -qF -- "$1" && return 0
        sleep 1
    done
    echo "e2e: disk missing: $1; current note content:" >&2
    adb_e shell "run-as $PKG cat files/notes/${NOTE}.org 2>/dev/null" >&2 || true
    return 1
}


# Bounds ("x1 y1 x2 y2") of the first node whose text/desc CONTAINS $1.
row_bounds() {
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
            print(" ".join(bm.groups())); sys.exit(0)
sys.exit(1)
'
}

# True when $1's first matching node intersects the visible display.
# The pager keeps the other tab composed one page over, so a plain text
# check cannot tell which tab is showing; bounds can.
on_screen() { # SUBSTRING
    local b x1 y1 x2 y2 w h
    b=$(row_bounds "$1") || return 1
    read -r x1 y1 x2 y2 <<< "$b"
    read -r w h <<< "$(e2e_disp_size)"
    [ "$x2" -gt 0 ] && [ "$x1" -lt "$w" ] && [ "$y2" -gt 0 ] && [ "$y1" -lt "$h" ]
}

swipe_right_on() { # SUBSTRING — long rightward drag across the row
    local x1 y1 x2 y2 sy w
    read -r x1 y1 x2 y2 <<< "$(row_bounds "$1")" || fail "swipe-right target not found: $1"
    sy=$(((y1 + y2) / 2))
    read -r w _ <<< "$(e2e_disp_size)"
    adb_e shell input swipe $((w * 12 / 100)) "$sy" $((w * 78 / 100)) "$sy" 300
    sleep 1
}

swipe_left_on() { # SUBSTRING — long leftward drag across the row
    local x1 y1 x2 y2 sy w
    read -r x1 y1 x2 y2 <<< "$(row_bounds "$1")" || fail "swipe-left target not found: $1"
    sy=$(((y1 + y2) / 2))
    read -r w _ <<< "$(e2e_disp_size)"
    adb_e shell input swipe $((w * 88 / 100)) "$sy" $((w * 22 / 100)) "$sy" 300
    sleep 1
}

assert_menu_open() { # LABEL
    e2e_wait_text "Refile" 15 || fail "$1: heading menu did not open (no Refile)"
    e2e_assert_text "Schedule" || fail "$1: heading menu missing Schedule"
    echo "e2e: $1 menu open (Refile + Schedule)"
}

dismiss_menu() { adb_e shell input keyevent 4; sleep 1; }

run_flow() { # TAG
    local tag="$1"
    seed_note
    e2e_launch "$PKG" || fail "launch"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    e2e_wait_text "New note" 60 || fail "$tag: notes home did not appear"
    e2e_dismiss_cling
    sleep 1

    echo "e2e: [$tag] horizontal swipes over Notes content must not switch tabs"
    read -r w h <<< "$(e2e_disp_size)"
    adb_e shell input swipe $((w * 85 / 100)) $((h * 45 / 100)) $((w * 15 / 100)) $((h * 45 / 100)) 300
    sleep 1
    on_screen "New note" || fail "$tag: leftward swipe left the Notes tab"
    if on_screen "$TASK"; then fail "$tag: leftward swipe switched to the Agenda tab"; fi
    adb_e shell input swipe $((w * 15 / 100)) $((h * 45 / 100)) $((w * 85 / 100)) $((h * 45 / 100)) 300
    sleep 1
    on_screen "New note" || fail "$tag: rightward swipe left the Notes tab"
    if on_screen "$TASK"; then fail "$tag: rightward swipe switched to the Agenda tab"; fi
    shot "$tag-01-notes-tab-after-swipes"
    echo "e2e: [$tag] tab swipes correctly ignored"

    echo "e2e: [$tag] tapping the Agenda tab switches"
    e2e_tap_text "Agenda" || fail "$tag: Agenda tab not tappable"
    e2e_wait_text "$TASK" 20 || fail "$tag: agenda task did not appear after tab tap"
    on_screen "$TASK" || fail "$tag: agenda task not on screen after tab tap"
    shot "$tag-02-agenda-list"

    echo "e2e: [$tag] swipe right on the task row cycles TODO -> DONE"
    swipe_right_on "$TASK"
    disk_has "* DONE Agenda swipe task" || fail "$tag: row swipe-right did not cycle TODO on disk"
    e2e_wait_gone "$TASK" 15 || fail "$tag: DONE task row did not leave the agenda list"
    shot "$tag-03-row-cycled-done"

    echo "e2e: [$tag] swipe left on the task row opens the heading menu"
    swipe_left_on "$READER_TASK"
    assert_menu_open "$tag row"
    shot "$tag-04-row-menu"
    dismiss_menu

    echo "e2e: [$tag] reader pane heading swipes like view mode"
    e2e_tap_text_substring "$READER_TASK" || fail "$tag: task row tap did not open the reader"
    e2e_wait_text "Close split" 20 || fail "$tag: reader split did not open"
    sleep 1
    swipe_right_on "$READER_TASK"
    disk_has "* DONE Reader swipe task" || fail "$tag: reader swipe-right did not cycle TODO -> DONE on disk"
    shot "$tag-05-reader-cycled-done"
    swipe_left_on "$READER_TASK"
    assert_menu_open "$tag reader"
    shot "$tag-06-reader-menu"
    dismiss_menu
    echo "e2e: [$tag] flow complete"
}

e2e_disable_app_sync "$PKG"
adb_e logcat -c 2>/dev/null || true
sleep 5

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

echo "notes agenda-tab-swipe: OK"
