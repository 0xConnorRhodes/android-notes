#!/usr/bin/env bash
# notes notification-tap — tapping a scheduled-task (agenda) notification must
# open THAT note, from both start postures.
#
# Pre-fix, agenda notifications had no contentIntent: the reminder arrived but
# tapping it did nothing. Post-fix, each notification carries
# orgnotes://note/<path> as its content intent (distinct data URI + request
# code per note, so outstanding cards for different notes never collide);
# MainActivity maps it to document/couch/<path> on BOTH entry paths (cold
# onCreate, warm onNewIntent — CLEAR_TOP|SINGLE_TOP delivery, the
# daily-note-shortcut lesson); setAutoCancel clears the tapped card.
#
# Cards are posted through the app's real agenda pass: the debug-only
# AgendaTestReceiver broadcast runs AgendaNotifier.notifyDue — the exact code
# the hourly AgendaWorker runs — instead of waiting for WorkManager. The sync
# opt-out keeps seeded notes off production CouchDB; the scenario also proves
# reminders still fire without a sync engine (they are local-only).
#
# Legs (POSTURE=fold on the fold AVD, single pass on phone AVDs):
#   1. cold start: seed notes A+B (due in 30/40 min), post both cards, HOME +
#      `am kill` (process dead, cards survive), tap A's card → note A opens
#      from a dead process; card A auto-cancels (count 2→1), B outstanding.
#   2. warm tap: tap B's card → note B replaces A on screen (per-note
#      PendingIntents: each card opens its own note); count → 0.
#   3. decoy replacement: decoy note open in-app, repost, tap A's card → A
#      replaces the decoy via onNewIntent (singleTask CLEAR_TOP delivery).
#   4. fold AVD only: legs 3/4 run unfolded then folded, each with an
#      opened-note screenshot + status-bar legibility assert.
#
# Shade interaction: notes posts static notifications (no ticking chronometer
# like the clock app), so uiautomator can dump the shade and the card is
# tapped via its title text node.
#
#   scripts/bin/android-e2e notes notification-tap                # phone pool
#   scripts/bin/android-e2e notes notification-tap --device-class fold
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"

NOTE_A=zznotif-a
NOTE_B=zznotif-b
DECOY=zznotif-decoy
MARKER_A="notifA-marker"
MARKER_B="notifB-marker"
MARKER_DECOY="notifdecoy-marker"
# Card titles are exact (e2e_node_center matches equality, not substring):
# the app formats them as "$type: <entry title>" and the seeded TODOs give
# type=Scheduled.
TITLE_A="Scheduled: $MARKER_A"
TITLE_B="Scheduled: $MARKER_B"
RECEIVER="$PKG/.debugtools.AgendaTestReceiver"
ACTION="com.connor.notes.debugtools.AGENDA_TEST"

# SCHEDULED times: now+30/+40 min in the EMULATOR's timezone (host TZ may
# differ; toybox `date -d` is unreliable — same trick as schedule-deadline).
EPOCH=$(adb_e shell date +%s | tr -d '\r')
DEVTZ=$(adb_e shell getprop persist.sys.timezone | tr -d '\r')
ts_in() { # OFFSET_S
    python3 -c '
import os, sys, time
os.environ["TZ"] = sys.argv[2]; time.tzset()
print(time.strftime("%Y-%m-%d %a %H:%M", time.localtime(int(sys.argv[1]) + int(sys.argv[3]))))
' "$EPOCH" "$DEVTZ" "$1"
}
TS_A=$(ts_in 1800)
TS_B=$(ts_in 2400)

write_note() { # RELATIVE_PATH CONTENT
    local rel="$1" contents="$2" tmp b64
    tmp=$(mktemp)
    printf '%s' "$contents" > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${rel}'"
}

seed_all() {
    write_note "${NOTE_A}.org" "#+title: Notif A
* TODO ${MARKER_A}
SCHEDULED: <${TS_A}>
"
    write_note "${NOTE_B}.org" "#+title: Notif B
* TODO ${MARKER_B}
SCHEDULED: <${TS_B}>
"
    write_note "${DECOY}.org" "#+title: Notif Decoy
* ${MARKER_DECOY}
"
}

# Run the real agenda pass (the hourly worker's code path) now.
post_agenda() {
    adb_e shell am broadcast --include-stopped-packages -n "$RECEIVER" -a "$ACTION" >/dev/null
}

wait_cards() { # EXPECTED [TIMEOUT_S] — the app's outstanding notification cards
    # Exclude the ranker's autogroup summary: it carries OUR package
    # (tag=ranker_group) but is not a live card — the clock scenario hit the
    # same phantom count (grep -c exits 1 on zero: keep the || true).
    local want="$1" timeout="${2:-20}" waited=0 n
    live_cards() {
        adb_e shell dumpsys notification --noredact 2>/dev/null \
            | grep "NotificationRecord" | grep -F "$PKG" \
            | grep -v "tag=ranker_group" | grep -c . || true
    }
    while true; do
        n=$(live_cards)
        if [ "$n" -eq "$want" ]; then return 0; fi
        if [ "$waited" -ge "$timeout" ]; then
            echo "e2e: timed out waiting for $want notification cards (have $n)" >&2
            adb_e shell dumpsys notification --noredact > "$E2E_OUT/fail-cards-$want.xml" 2>/dev/null || true
            adb_e shell dumpsys notification 2>/dev/null | grep -E "pkg=$PKG|NotificationRecord" | head -40 >&2 || true
            return 1
        fi
        sleep 1
        waited=$((waited + 1))
    done
}

shade_open() { # -> 0 when the NotificationShade window has focus
    # `cmd statusbar expand-notifications` silently no-ops on some emulator
    # builds, so every open is VERIFIED; the swipe fallback is the clock
    # scenario's proven open. Start the swipe below the status bar's edge
    # reject zone.
    adb_e shell dumpsys window 2>/dev/null | grep -q "mCurrentFocus=.*NotificationShade"
}

open_shade() {
    local i w h
    for i in 1 2 3 4; do
        if shade_open; then return 0; fi
        if [ $((i % 2)) -eq 1 ]; then
            adb_e shell cmd statusbar expand-notifications >/dev/null 2>&1 || true
        else
            read -r w h <<< "$(wm_size | tr x ' ')"
            adb_e shell input swipe $((w / 2)) 40 $((w / 2)) $((h * 2 / 3)) 400
        fi
        sleep 3
    done
    shade_open
}

tap_card() { # TITLE_SUBSTRING LABEL — open the shade, tap the card body.
    # The shade collapses, the app comes forward, the card auto-cancels.
    # NEVER collapse between retries: a collapse→expand cycle restarts the
    # shade's window/animation every time and the uiautomator dump keeps
    # racing it (it captured the launcher underneath for whole retry rounds
    # before this). One open, then poll the dump while it settles.
    local want="$1" label="$2" i xy out
    for i in $(seq 1 10); do
        shade_open || open_shade || true
        if xy=$(e2e_node_center "$want" 2>/dev/null); then
            e2e_screenshot_matching_display "shade-$label" || true
            adb_e shell input tap $xy
            sleep 3
            adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true
            return 0
        fi
        sleep 2
    done
    echo "e2e: FAIL — notification card not found in shade: $want" >&2
    out=$(e2e_dump || true)
    printf '%s' "$out" > "$E2E_OUT/fail-shade-dump-$label.xml" || true
    adb_e shell dumpsys window 2>/dev/null | grep mCurrentFocus \
        > "$E2E_OUT/fail-focus-$label.txt" || true
    e2e_screenshot_matching_display "fail-shade-$label" || true
    exit 1
}

assert_opened() { # MARKER NOTE_TITLE LABEL — the tapped card opened its note
    local marker="$1" title="$2" label="$3"
    local shot="opened-$label"
    if ! e2e_wait_text "$marker" 45; then
        echo "e2e: FAIL — tapping the notification did not open $title" >&2
        e2e_screenshot_matching_display "fail-$shot" || true
        exit 1
    fi
    e2e_assert_text "$title" || { echo "e2e: FAIL — wrong note opened for $label" >&2; exit 1; }
    e2e_screenshot_matching_display "$shot"
    e2e_assert_status_bar_legible "$E2E_OUT/$shot.png" "$shot"
    echo "e2e: ok — notification tap opened $title ($label)"
}

open_decoy() { # put the decoy note on screen (mirrors daily-note-shortcut)
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG/.MainActivity"
    e2e_dismiss_cling
    e2e_wait_text "New note" 30
    e2e_tap_text "Search"
    e2e_wait_text "Search notes" 15
    sleep 0.5
    adb_e shell input text "$DECOY"
    e2e_wait_text "$DECOY" 15
    e2e_tap_text "$DECOY"
    e2e_wait_text "$MARKER_DECOY" 20
}

# --- posture helpers (schedule-deadline pattern) -----------------------------
wm_size() { adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | tr -d '\r' | tail -1; }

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
probe_posture() {
    local before after
    before=$(wm_size)
    adb_e emu fold >/dev/null 2>&1 || true
    sleep 3
    after=$(wm_size)
    if [ "$before" != "$after" ]; then
        POSTURE=fold
        wait_size "1080x2424"
    else
        POSTURE=single
    fi
}

# ===========================================================================
echo "e2e: scenario notification-tap starting"
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
# Screen defenses (clock-scenario pattern): the runner wakes the screen at
# boot, but the 30s default screen_off_timeout locks it again mid-scenario
# and the keyguard shade HIDES notification content — the cold-a fail shot
# once showed the QS/keyguard shade with zero cards. Stay awake + long
# timeout + dismiss a lingering keyguard before anything else.
adb_e shell settings put system screen_off_timeout 6000000 >/dev/null
adb_e shell svc power stayon true >/dev/null
adb_e shell input keyevent KEYCODE_WAKEUP
adb_e shell input swipe 540 2000 540 400 150   # dismiss keyguard (no PIN)
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true

STATE=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
POSTURE=single
if [ -z "$STATE" ]; then
    echo "e2e: no foldable posture on this AVD — running the single-posture pass"
else
    probe_posture
fi
echo "e2e: posture=$POSTURE"

seed_all
e2e_launch "$PKG/.MainActivity"
e2e_dismiss_cling
e2e_wait_text "New note" 30

# --- leg 1: cold start — tap a card with the process dead -------------------
post_agenda
wait_cards 2
e2e_screenshot_matching_display "posted-cards" || true

adb_e shell input keyevent KEYCODE_HOME
sleep 1
# am kill (not force-stop: that would cancel the notifications). The
# freshly-enqueued hourly agenda job runs immediately on first enqueue
# (WorkManager) and a running JobService keeps the process un-killable, so
# retry until it is actually dead — once the job finished, nothing re-spawns
# the process within the test window.
dead=""
for i in $(seq 1 10); do
    adb_e shell am kill "$PKG" >/dev/null 2>&1 || true
    sleep 3
    if [ -z "$(adb_e shell pidof "$PKG" | tr -d '\r')" ]; then dead=1; break; fi
done
if [ -z "$dead" ]; then
    echo "e2e: FAIL — process still alive after am kill" >&2
    exit 1
fi
# Stay dead: a straggler job restart would invalidate the cold-start claim.
sleep 5
if [ -n "$(adb_e shell pidof "$PKG" | tr -d '\r')" ]; then
    echo "e2e: FAIL — process respawned after kill" >&2
    exit 1
fi
wait_cards 2   # cards survive the process death
tap_card "$TITLE_A" "cold-a"
assert_opened "$MARKER_A" "Notif A" "cold-a"
wait_cards 1   # tapped card auto-cancelled; B outstanding

# --- leg 2: warm tap — per-note identity ------------------------------------
tap_card "$TITLE_B" "warm-b"
assert_opened "$MARKER_B" "Notif B" "warm-b"
wait_cards 0   # both cards consumed

# --- leg 3: warm tap replaces the open decoy (onNewIntent path) -------------
if [ "$POSTURE" = fold ]; then
    adb_e emu unfold >/dev/null 2>&1 || true
    wait_size "2076x2152"
fi
open_decoy
post_agenda    # both entries still due → both cards repost
wait_cards 2
tap_card "$TITLE_A" "decoy-replaced"
assert_opened "$MARKER_A" "Notif A" "decoy-replaced"
if e2e_text_on_screen "$MARKER_DECOY"; then
    echo "e2e: FAIL — tap resumed the decoy instead of opening the note" >&2
    e2e_screenshot_matching_display "fail-still-decoy" || true
    exit 1
fi

# --- leg 4 (fold AVD): same tap folded ---------------------------------------
if [ "$POSTURE" = fold ]; then
    adb_e emu fold >/dev/null 2>&1 || true
    wait_size "1080x2424"
    sleep 2
    post_agenda
    wait_cards 2
    tap_card "$TITLE_B" "folded-b"
    assert_opened "$MARKER_B" "Notif B" "folded-b"
fi

echo "notes notification-tap: OK"
