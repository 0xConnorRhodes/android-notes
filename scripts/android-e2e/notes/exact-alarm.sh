#!/usr/bin/env bash
# notes exact-alarm — agenda reminders fire AT the scheduled time via
# AlarmManager exact alarms, from a dead process, and tap through to the note.
#
# The old path (hourly WorkManager poll) delivered up to an hour early/late
# or never (date-only tasks at midnight were routinely Doze-dropped). The new
# path registers setExactAndAllowWhileIdle alarms from AgendaAlarmPlanner's
# computed notify times; this scenario proves the delivery contract end to end
# in the AVD:
#
#   leg 1 (folded / phone posture): seed a task SCHEDULED +150s, grant the
#     exact-alarm appop, launch the app once (registers the alarm), verify
#     registration in `dumpsys alarm`, kill the process (am kill until dead),
#     assert NO notification card at T-25s (never early), then wait for the
#     card — first seen at/after T — open the shade, screenshot + status-bar
#     legibility, tap the card, assert THAT note opened, screenshot + status
#     bar again.
#   leg 2 (fold AVD only): same fire/tap contract unfolded.
#   leg 3: Settings shows the raw exact-alarm state ("Granted — ...") and the
#     date-only reminder-time row (08:00 default) — the permission is
#     surfaced, not hidden.
#
# Date-only → 08:00 mapping is covered by unit tests
# (AgendaAlarmPlannerTest.dateOnlyTaskMapsToEightAm et al.), not here.
#
# The sync opt-out keeps the seeded notes off production CouchDB and proves
# the alarm path works without a sync engine (reminders are local-only).
#
#   scripts/bin/android-e2e notes exact-alarm                # phone pool
#   scripts/bin/android-e2e notes exact-alarm --device-class fold
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
e2e_disable_app_sync "$PKG"

NOTE_A=zzexact-a
NOTE_B=zzexact-b
MARKER_A="exactA-marker"
MARKER_B="exactB-marker"
TITLE_A="Scheduled: $MARKER_A"
TITLE_B="Scheduled: $MARKER_B"
NOTETITLE_A="Exact A"
NOTETITLE_B="Exact B"
DELAY_S=150   # scheduled this far in the future — comfortably past the
              # 1.5s refresh debounce and app-start work, short enough for CI

# --- device clock (host TZ may differ; all math on the device clock) --------
dev_epoch() { adb_e shell date +%s | tr -d '\r'; }
DEVTZ=$(adb_e shell getprop persist.sys.timezone | tr -d '\r')
export E2E_TZ="$DEVTZ"
org_ts_at() { # EPOCH → org timestamp string in the device's timezone
    python3 -c '
import os, sys, time
os.environ["TZ"] = os.environ["E2E_TZ"]; time.tzset()
print(time.strftime("%Y-%m-%d %a %H:%M", time.localtime(int(sys.argv[1]))))
' "$1"
}

write_note() { # RELATIVE_PATH CONTENT
    local rel="$1" contents="$2" tmp b64
    tmp=$(mktemp)
    printf '%s' "$contents" > "$tmp"
    b64=$(base64 -w0 "$tmp")
    rm -f "$tmp"
    adb_e shell "run-as $PKG mkdir -p files/notes"
    adb_e shell "run-as $PKG sh -c 'echo $b64 | base64 -d > files/notes/${rel}'"
}

# --- notification-card counting (notification-tap pattern) ------------------
live_cards() {
    adb_e shell dumpsys notification --noredact 2>/dev/null \
        | grep "NotificationRecord" | grep -F "$PKG" \
        | grep -v "tag=ranker_group" | grep -c . || true
}
assert_cards() { # WANT LABEL — immediate
    local want="$1" label="$2" n
    n=$(live_cards)
    if [ "$n" -eq "$want" ]; then return 0; fi
    echo "e2e: FAIL — expected $want card(s), have $n ($label)" >&2
    adb_e shell dumpsys notification --noredact > "$E2E_OUT/fail-cards-$label.txt" 2>/dev/null || true
    exit 1
}

# --- alarm registration -----------------------------------------------------
wait_alarm_registered() { # LABEL — dumpsys alarm lists our fire intent
    local label="$1" waited=0
    while true; do
        # dumpsys prints the alarm TAG (the intent action), not the component:
        #   tag=*walarm*:com.connor.notes.notifications.AGENDA_ALARM_FIRE
        if adb_e shell dumpsys alarm 2>/dev/null | grep -Eq "AGENDA_ALARM_FIRE|AgendaAlarmReceiver"; then
            adb_e shell dumpsys alarm 2>/dev/null | grep -B2 -A8 -E "AGENDA_ALARM_FIRE|AgendaAlarmReceiver" \
                > "$E2E_OUT/alarm-registered-$label.txt" || true
            echo "e2e: alarm registered in AlarmManager ($label)"
            return 0
        fi
        if [ "$waited" -ge 25 ]; then
            echo "e2e: FAIL — agenda alarm never appeared in dumpsys ($label)" >&2
            adb_e shell dumpsys alarm > "$E2E_OUT/fail-alarm-dump-$label.txt" 2>/dev/null || true
            exit 1
        fi
        sleep 2; waited=$((waited + 2))
    done
}

kill_and_stay_dead() { # — am kill until dead (WorkManager's first pass keeps
    # the process un-killable for a bit; retry, then verify it STAYS dead)
    local i
    for i in $(seq 1 10); do
        adb_e shell am kill "$PKG" >/dev/null 2>&1 || true
        sleep 3
        if [ -z "$(adb_e shell pidof "$PKG" | tr -d '\r')" ]; then break; fi
    done
    if [ -n "$(adb_e shell pidof "$PKG" | tr -d '\r')" ]; then
        echo "e2e: FAIL — process still alive after am kill" >&2; exit 1
    fi
    sleep 5
    if [ -n "$(adb_e shell pidof "$PKG" | tr -d '\r')" ]; then
        echo "e2e: FAIL — process respawned after kill" >&2; exit 1
    fi
}

# --- shade + tap (notification-tap pattern) ---------------------------------
shade_open() {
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
wm_size() { adb_e shell wm size | grep -oE '[0-9]+x[0-9]+' | tr -d '\r' | tail -1; }
wait_size() { # WxH
    local want="$1" i got
    for i in $(seq 1 30); do
        got=$(wm_size)
        [ "$got" = "$want" ] && return 0
        sleep 1
    done
    echo "e2e: display never reached $want (stuck at ${got:-none})" >&2
    exit 1
}
tap_card() { # TITLE LABEL — open the shade, tap the card body
    local want="$1" label="$2" i xy
    for i in $(seq 1 10); do
        shade_open || open_shade || true
        if xy=$(e2e_node_center "$want" 2>/dev/null); then
            e2e_screenshot_matching_display "shade-$label" || true
            e2e_assert_status_bar_legible "$E2E_OUT/shade-$label.png" "shade-$label"
            adb_e shell input tap $xy
            sleep 3
            adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true
            return 0
        fi
        sleep 2
    done
    echo "e2e: FAIL — notification card not found in shade: $want" >&2
    e2e_dump > "$E2E_OUT/fail-shade-dump-$label.xml" || true
    e2e_screenshot_matching_display "fail-shade-$label" || true
    exit 1
}
assert_opened() { # MARKER NOTE_TITLE LABEL
    local marker="$1" notetitle="$2" label="$3" shot="opened-$label"
    if ! e2e_wait_text "$marker" 45; then
        echo "e2e: FAIL — tapping the notification did not open the note ($label)" >&2
        e2e_screenshot_matching_display "fail-$shot" || true
        exit 1
    fi
    e2e_assert_text "$notetitle" || { echo "e2e: FAIL — wrong note opened for $label" >&2; exit 1; }
    e2e_screenshot_matching_display "$shot"
    e2e_assert_status_bar_legible "$E2E_OUT/$shot.png" "$shot"
    echo "e2e: ok — card tapped, note opened ($label)"
}

# --- the fire/tap leg --------------------------------------------------------
# fire_leg LABEL NOTE CARD_TITLE NOTE_TITLE MARKER
fire_leg() {
    local label="$1" note="$2" title="$3" notetitle="$4" marker="$5"
    local target t_seen

    # Cold start (the previous leg left the app on an opened note). Force-stop
    # BEFORE the launch: it cancels registered alarms, and the launch itself
    # re-registers them — the dumpsys wait below proves that happened.
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    sleep 1
    e2e_launch "$PKG/.MainActivity"
    e2e_dismiss_cling
    e2e_wait_text "New note" 30
    # Launching recomputes the agenda from disk (NotesApp.onCreate →
    # AgendaAlarms.refreshSoon): the alarm for the +150s task must appear.
    wait_alarm_registered "$label"

    adb_e shell input keyevent KEYCODE_HOME
    sleep 1
    kill_and_stay_dead

    # NEVER early: hold the "zero cards" assertion until T-25s.
    target=$(( $(cat "$E2E_OUT/target-epoch") ))
    while [ "$(dev_epoch)" -lt "$((target - 25))" ]; do sleep 2; done
    assert_cards 0 "before-$label"
    echo "e2e: ok — no card at T-25s ($label); waiting for the exact alarm"

    # AT/after T: poll for the card and record first-sighting on the DEVICE clock.
    t_seen=""
    while [ "$(dev_epoch)" -lt "$((target + 90))" ]; do
        if [ "$(live_cards)" -ge 1 ]; then t_seen=$(dev_epoch); break; fi
        sleep 2
    done
    if [ -z "$t_seen" ]; then
        echo "e2e: FAIL — alarm never delivered the notification card ($label)" >&2
        adb_e shell dumpsys alarm > "$E2E_OUT/fail-alarm-$label.txt" 2>/dev/null || true
        e2e_screenshot_matching_display "fail-no-card-$label" || true
        exit 1
    fi
    echo "e2e: card first seen at device epoch $t_seen (target $target, delta $((t_seen - target))s)"
    assert_cards 1 "fired-$label"
    echo "e2e: ok — notification arrived at/after the scheduled time ($label)"

    tap_card "$title" "$label"
    assert_opened "$marker" "$notetitle" "$label"
    assert_cards 0 "consumed-$label"   # tapped card auto-cancelled
}

# --- posture probing (notification-tap pattern) ------------------------------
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
echo "e2e: scenario exact-alarm starting"
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
# Screen defenses (notification-tap pattern).
adb_e shell settings put system screen_off_timeout 6000000 >/dev/null
adb_e shell svc power stayon true >/dev/null
adb_e shell input keyevent KEYCODE_WAKEUP
adb_e shell input swipe 540 2000 540 400 150   # dismiss keyguard (no PIN)
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true

# Grant exact alarms (Android 12+ appop backing SCHEDULE_EXACT_ALARM) and
# verify the grant took — the whole scenario depends on the exact path.
adb_e shell appops set "$PKG" SCHEDULE_EXACT_ALARM allow >/dev/null 2>&1
OP=$(adb_e shell appops get "$PKG" SCHEDULE_EXACT_ALARM 2>/dev/null | tr -d '\r')
echo "e2e: SCHEDULE_EXACT_ALARM appop: $OP"
adb_e shell appops get "$PKG" SCHEDULE_EXACT_ALARM > "$E2E_OUT/appop.txt" 2>/dev/null || true

STATE=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
POSTURE=single
if [ -z "$STATE" ]; then
    echo "e2e: no foldable posture on this AVD — running the single-posture pass"
else
    probe_posture
fi
echo "e2e: posture=$POSTURE"

# --- leg 1: timed task fires exactly, process dead --------------------------
# Org timestamps are minute-granular, so floor the target to the minute and
# schedule against THAT epoch — otherwise the alarm (at :00 of the minute)
# would beat the scenario's bookkeeping target by up to 59s.
TARGET=$(( ( $(dev_epoch) + DELAY_S ) / 60 * 60 ))
echo "$TARGET" > "$E2E_OUT/target-epoch"
TS_A=$(org_ts_at "$TARGET")
write_note "${NOTE_A}.org" "#+title: Exact A
* TODO ${MARKER_A}
SCHEDULED: <${TS_A}>
"
echo "e2e: leg 1 ($POSTURE) — task scheduled for $(date -u -d @$TARGET +%H:%M:%SZ) (+${DELAY_S}s)"
fire_leg "leg1-$POSTURE" "$NOTE_A" "$TITLE_A" "$NOTETITLE_A" "$MARKER_A"

# --- leg 2 (fold AVD): the same contract unfolded ---------------------------
if [ "$POSTURE" = fold ]; then
    adb_e emu unfold >/dev/null 2>&1 || true
    wait_size "2076x2152"
    TARGET=$(( ( $(dev_epoch) + DELAY_S ) / 60 * 60 ))
    echo "$TARGET" > "$E2E_OUT/target-epoch"
    TS_B=$(org_ts_at "$TARGET")
    write_note "${NOTE_B}.org" "#+title: Exact B
* TODO ${MARKER_B}
SCHEDULED: <${TS_B}>
"
    echo "e2e: leg 2 (unfolded) — task scheduled for $(date -u -d @$TARGET +%H:%M:%SZ)"
    fire_leg "leg2-unfolded" "$NOTE_B" "$TITLE_B" "$NOTETITLE_B" "$MARKER_B"
fi

# --- leg 3: Settings surfaces the exact-alarm state + date-only hour --------
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
sleep 1
e2e_launch "$PKG/.MainActivity"
e2e_dismiss_cling
e2e_wait_text "New note" 30
e2e_tap_text "Menu"
e2e_wait_text "Settings" 10
e2e_tap_text "Settings"
e2e_scroll_to_text "Exact alarms" 8
e2e_assert_text "Granted" || {
    echo "e2e: FAIL — Settings does not show the exact-alarm grant" >&2
    e2e_screenshot_matching_display "fail-settings-exact" || true
    exit 1
}
e2e_scroll_to_text "Date-only task reminder time" 8
e2e_assert_text "08:00" || {
    echo "e2e: FAIL — date-only reminder-time row missing/without 08:00 default" >&2
    e2e_screenshot_matching_display "fail-settings-hour" || true
    exit 1
}
e2e_screenshot_matching_display "settings-exact-alarm"
e2e_assert_status_bar_legible "$E2E_OUT/settings-exact-alarm.png" "settings-exact-alarm"
echo "e2e: ok — Settings shows raw exact-alarm state + date-only hour"

echo "notes exact-alarm: OK"
