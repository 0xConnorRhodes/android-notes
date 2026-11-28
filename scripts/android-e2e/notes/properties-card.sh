#!/usr/bin/env bash
# notes properties-card - a :PROPERTIES: drawer renders in view mode as
# a metadata card (design B), not as raw drawer text.
#
# Proof cases, in folded and unfolded postures:
#   - zzpropsquest (epic-quest shape): one property under its heading,
#     * Quest / :Quest: Sample Application. The card shows the key
#     Quest and the value Sample Application; the raw :PROPERTIES:,
#     :Quest: and :END: lines are not on screen.
#   - zzpropstask: four properties in one drawer, all four rows in one
#     card with no scrolling (every row asserted from one screen, plus
#     e2e_assert_fully_visible on the last row). A value that is an org
#     link renders as its link text (Spec link), not the raw target.
#   - zzpropsplain: no drawer, renders exactly as before.
# Edit mode is unchanged: opening the editor on the quest note shows
# the raw drawer text, and the file on disk never changes.
#
# Sync stays off (e2e_no_sync) so the seeded notes never reach CouchDB.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"

QUEST=zzpropsquest
TASK=zzpropstask
PLAIN=zzpropsplain

prepare_local_vault() {
    adb_e shell pm clear "$PKG" >/dev/null
    adb_e shell "run-as $PKG sh -c 'mkdir -p files && touch files/e2e_no_sync && test -f files/e2e_no_sync'"
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
}

write_note() { # NAME CONTENTS
    local tmp b64
    tmp=$(mktemp)
    printf '%s' "$2" > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/$1.org'"
}

assert_absent() { # TEXT
    if e2e_text_on_screen "$1"; then
        echo "e2e: FAIL - unexpected text on screen: $1" >&2
        e2e_dump > "$E2E_OUT/fail-present.xml" || true
        exit 1
    fi
}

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

posture() { adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9'; }
set_posture() { # fold|unfold - no-op on a flat AVD; retries the flip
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
    echo "e2e: FAIL - posture never became $want" >&2
    return 1
}

shot() { # NAME - fold-safe screenshot + status-bar legibility
    e2e_screenshot_matching_display "$1"
    e2e_assert_status_bar_legible "$E2E_OUT/$1.png" "$1" || {
        echo "e2e: FAIL - status bar illegible in $1" >&2; exit 1; }
}

open_note() { # NAME - force-stop, launch, search, open
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG"
    e2e_wait_text "New note" 60
    dismiss_system_anr
    sleep 1
    e2e_tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 0.5
    adb_e shell input text "$1"
    e2e_wait_text "$1" 15
    e2e_tap_text "$1"
}

check_quest() { # TAG
    local tag="$1"
    open_note "$QUEST"
    e2e_wait_text "Sample Application" 20
    e2e_assert_text "Quest"
    e2e_assert_text "PROPS-BODY-AFTER"
    e2e_assert_below_status_bar "Sample Application"
    assert_absent ":PROPERTIES:"
    assert_absent ":Quest:"
    assert_absent ":END:"
    shot "${tag}-01-quest-card"

    # Edit mode unchanged: the editor shows the raw drawer text.
    e2e_tap_text "Edit"
    e2e_wait_text "Insert headline" 15
    e2e_wait_text ":PROPERTIES:" 10
    e2e_wait_text ":Quest:" 10
    shot "${tag}-02-quest-editor-raw"
    e2e_tap_text "Close"
    e2e_wait_text "Sample Application" 20
    assert_absent ":PROPERTIES:"
    echo "e2e: $tag quest card OK"
}

check_task() { # TAG
    local tag="$1"
    open_note "$TASK"
    # All four rows on one screen, no scrolling inside the card.
    e2e_wait_text "Jane Doe" 20
    e2e_assert_text "Owner"
    e2e_assert_text "Status"
    e2e_assert_text "In progress"
    e2e_assert_text "Source"
    e2e_assert_text "Spec link"
    e2e_assert_text "Due"
    e2e_assert_text "Next Friday"
    e2e_assert_text "TASK-BODY-MARKER"
    e2e_assert_fully_visible "Next Friday"
    assert_absent ":PROPERTIES:"
    assert_absent ":Owner:"
    assert_absent ":END:"
    # The link value renders as body links do: link text, not raw target.
    assert_absent "example.com/spec"
    shot "${tag}-03-task-card"
    echo "e2e: $tag task card OK"
}

check_plain() { # TAG
    local tag="$1"
    open_note "$PLAIN"
    e2e_wait_text "PLAIN-BODY-MARKER" 20
    assert_absent ":PROPERTIES:"
    assert_absent ":END:"
    shot "${tag}-04-plain-note"
    echo "e2e: $tag plain note OK"
}

run_flow() { # TAG
    check_quest "$1"
    check_task "$1"
    check_plain "$1"
}

prepare_local_vault
write_note "$QUEST" "#+title: Props Quest
* Quest
:PROPERTIES:
:Quest: Sample Application
:END:
PROPS-BODY-AFTER
"
write_note "$TASK" "#+title: Props Task
* TODO Props task heading
:PROPERTIES:
:Owner: Jane Doe
:Status: In progress
:Source: [[https://example.com/spec][Spec link]]
:Due: Next Friday
:END:
TASK-BODY-MARKER
"
write_note "$PLAIN" "#+title: Props Plain
* Plain heading
PLAIN-BODY-MARKER
"

adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true

IS_FOLD=$(adb_e emu avd name 2>/dev/null | tr -d '\r' | head -1 | grep -c fold || true)
if [ "$IS_FOLD" = "1" ]; then
    set_posture unfold || exit 1
    run_flow unfolded
    set_posture fold || exit 1
    run_flow folded
    set_posture unfold || true
else
    run_flow phone
    adb_e shell wm size 2076x2152 >/dev/null
    adb_e shell wm density 480 >/dev/null
    sleep 2
    run_flow unfolded
    adb_e shell wm size reset >/dev/null 2>&1 || true
    adb_e shell wm density reset >/dev/null 2>&1 || true
fi

# The file on disk never changes: the raw drawer is still there.
disk=$(adb_e shell "run-as $PKG cat files/notes/${QUEST}.org")
case "$disk" in
    *":PROPERTIES:"*":Quest: Sample Application"*":END:"*) ;;
    *)
        echo "e2e: FAIL - on-disk quest note lost its raw drawer: $disk" >&2
        exit 1
        ;;
esac

echo "notes properties-card: OK"
