#!/usr/bin/env bash
# notes agenda-corpus — the Agenda tab against a REALISTIC vault, not a
# 3-task fixture.
#
# Why (Connor, 2026-11-27): the Agenda tab "crashed" on his phone and was
# very slow when it did populate, and nothing reached telemetry. Every
# other agenda scenario seeds two or three tasks, so neither problem could
# show up here. With a large vault (NOTE: ~1.7k notes, ~2.5 MB) this
# scenario, per run:
#
#   1. times tap Agenda -> list populated, from the app's own logcat line
#      `agenda_scan_ms=` (AgendaViewModel.reload) against a logcat marker
#      written at the tap. Printed as `agenda-corpus: populate_ms=N` and
#      `launch_scan_ms=N` (process start -> first scan done). This is the
#      repeatable measurement for perf work on the scan.
#   2. asserts the expected first row is on screen, bounds-checked.
#   3. FAILS on an ANR ("Notes isn't responding"): the system kills the
#      process or the user taps Close app, and no uncaught-exception
#      handler ever runs — that is exactly how the Agenda tab killed the
#      app on 2026-11-27 with nothing in telemetry. On that path it taps
#      Close app, relaunches, and waits for Telemetry's `process exit
#      reported kind=anr` line (ProcessExitReporter), so the capture gap
#      is proven closed by a real ANR. Evidence: dropbox ANR/crash entries
#      (with traces), `dumpsys activity lastanr`, full logcat.
#   4. FAILS on any FATAL EXCEPTION or native fatal signal.
#   5. proves the exit reporter on a Java crash too: `am crash`, relaunch,
#      expect `process exit reported kind=java_crash`.
#   6. on the fold pool, flips posture and re-checks the list.
#
# INSTRUMENT CAVEAT: do not time this with a uiautomator-dump poll. The
# dump waits for the UI to idle; against the pre-fix scan it reported
# populate_ms=298381 for a scan the app itself logged at 482936 from
# launch. Logcat is the clock here.
#
# The corpus is a tar.gz of a `notes/` directory, from $E2E_NOTES_CORPUS
# (default /tmp/notes-corpus.tgz), extracted into files/notes/ with run-as.
# Build it from the live vault with make-corpus.py in this directory:
#
#   uv run --with requests scripts/android-e2e/notes/make-corpus.py
#   E2E_NOTES_CORPUS=/tmp/notes-corpus.tgz android-e2e notes agenda-corpus
#
# It may include s/ and dotfiles; the app applies its own skip list, so the
# scan sees what it would on the phone. The vault is live: if the probe row
# below has changed, pass E2E_AGENDA_PROBE (the first row in list order:
# keyword, then path, then line). Sync stays off (e2e_no_sync) so the corpus
# never reaches CouchDB.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
CORPUS="${E2E_NOTES_CORPUS:-/tmp/notes-corpus.tgz}"
# The FIRST row of the real corpus's agenda in list order (sort is
# keyword, then path, then line — see AgendaViewModel.reload). "Populated"
# means this row is laid out on screen, i.e. the list rendered its top,
# not just that the scan finished. Override when the corpus changes.
PROBE="${E2E_AGENDA_PROBE:-rotate Firefox sync password}"

LOGCAT="$E2E_OUT/logcat.txt"
LOGPID=""

fail() { echo "e2e: FAIL - $1" >&2; exit 1; }

# Everything worth keeping, on pass and on fail. The dropbox entries carry
# the ANR/crash traces without root; lastanr carries the reason.
collect() {
    adb_e shell dumpsys activity lastanr > "$E2E_OUT/lastanr.txt" 2>&1 || true
    adb_e shell dumpsys dropbox --print data_app_anr > "$E2E_OUT/dropbox_anr.txt" 2>&1 || true
    adb_e shell dumpsys dropbox --print data_app_crash > "$E2E_OUT/dropbox_crash.txt" 2>&1 || true
    adb_e shell dumpsys dropbox --print data_app_native_crash > "$E2E_OUT/dropbox_native_crash.txt" 2>&1 || true
    grep -E "agenda_scan_ms=|e2e_agenda|process exit reported|ANR in $PKG|FATAL EXCEPTION|Fatal signal|Start proc.*$PKG" \
        "$LOGCAT" > "$E2E_OUT/logcat-highlights.txt" 2>/dev/null || true
}
on_exit() {
    local rc=$?
    [ "$rc" -ne 0 ] && { e2e_dump > "$E2E_OUT/fail.xml" 2>/dev/null || true; }
    collect
    [ -n "$LOGPID" ] && kill "$LOGPID" 2>/dev/null
    return $rc
}
trap on_exit EXIT

seed_corpus() {
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    sleep 1
    adb_e shell "run-as $PKG sh -c 'mkdir -p files && rm -rf files/notes'"
    adb_e shell "run-as $PKG sh -c 'cat > files/notes-corpus.tgz'" < "$CORPUS" || fail "stage corpus"
    adb_e shell "run-as $PKG sh -c 'cd files && tar -xzf notes-corpus.tgz && rm -f notes-corpus.tgz'" || fail "extract corpus"
    local n
    n=$(adb_e shell "run-as $PKG sh -c 'find files/notes -name \"*.org\" | wc -l'" | tr -dc '0-9')
    echo "e2e: seeded $n org files into files/notes"
    [ "${n:-0}" -ge 1000 ] || fail "corpus too small ($n files) — not a realistic vault"
}

# Substring bounds ("x1 y1 x2 y2"), since a row title can be longer than
# the probe and e2e_node_bounds is exact.
on_screen() { # SUBSTRING
    local b x1 y1 x2 y2 w h
    b=$(e2e_node_bounds_substring "$1" 2>/dev/null) || return 1
    read -r x1 y1 x2 y2 <<< "$b"
    read -r w h <<< "$(e2e_disp_size)"
    [ "${x2:-0}" -gt 0 ] && [ "${x1:-0}" -lt "$w" ] && [ "${y2:-0}" -gt 0 ] && [ "${y1:-0}" -lt "$h" ]
}

anr_seen() { grep -q "ANR in $PKG" "$LOGCAT" 2>/dev/null; }

# 0 = text on screen, 1 = ANR dialog, 2 = timeout. Each dump blocks until
# the UI idles, so this doubles as the ANR watcher.
wait_text_or_anr() { # TEXT TIMEOUT_S
    local deadline=$(( $(date +%s) + $2 ))
    while [ "$(date +%s)" -lt "$deadline" ]; do
        anr_seen && return 1
        e2e_text_on_screen "$1" && return 0
        sleep 0.5
    done
    anr_seen && return 1
    return 2
}

# 0 = the header shows a count (no scan running), 1 = ANR, 2 = timeout.
# The header reads "…" while ANY scan runs — on tab activation the reload
# sets loading while the previous list stays on screen — so "populated" is
# the row on screen AND this. e2e_node_bounds is an exact match; a task
# title containing an ellipsis would fool the substring helper.
wait_header_settled() { # TIMEOUT_S
    local deadline=$(( $(date +%s) + $1 ))
    while [ "$(date +%s)" -lt "$deadline" ]; do
        anr_seen && return 1
        e2e_node_bounds "…" >/dev/null 2>&1 || return 0
        sleep 0.5
    done
    anr_seen && return 1
    return 2
}

wait_log() { # REGEX TIMEOUT_S
    local deadline=$(( $(date +%s) + $2 ))
    while [ "$(date +%s)" -lt "$deadline" ]; do
        grep -qE -- "$1" "$LOGCAT" 2>/dev/null && return 0
        sleep 0.2
    done
    return 1
}

# Print timings from logcat (threadtime: "MM-DD HH:MM:SS.mmm"). All lines
# are on the device's one clock.
timings() { # TAP_MARKER_TEXT
    python3 - "$LOGCAT" "$PKG" "$1" <<'PY'
import re, sys
path, pkg, marker = sys.argv[1:4]
def t(line):
    m = re.match(r"\d{2}-\d{2} (\d{2}):(\d{2}):(\d{2})\.(\d{3})", line)
    return None if not m else (int(m[1])*3600 + int(m[2])*60 + int(m[3])) * 1000 + int(m[4])
start = tap = None
scans = []
for line in open(path, errors="replace"):
    if start is None and "Start proc" in line and ":" + pkg in line:
        start = t(line)
    if "e2e_agenda" in line and marker in line:
        tap = t(line)
    m = re.search(r"agenda_scan_ms=(\d+) (files=.*)$", line.rstrip())
    if m and t(line) is not None:
        scans.append((t(line), int(m[1]), m[2]))
if start is not None and scans:
    first = min(s for s, _, _ in scans)
    print(f"agenda-corpus: launch_scan_ms={first - start} (process start -> first scan done)")
    for s, ms, tail in scans:
        rel = "" if tap is None or s < tap else f" (+{s - tap} ms after the tap)"
        print(f"agenda-corpus: scan agenda_scan_ms={ms} {tail}{rel}")
if tap is not None:
    after = [s for s, _, _ in scans if s >= tap]
    if after:
        print(f"agenda-corpus: populate_ms={max(after) - tap} (tap -> last scan done after the tap)")
PY
}

dismiss_crash_dialog() { # the system "keeps stopping" card after `am crash`
    e2e_dump 2>/dev/null | grep -q "keeps stopping" || return 0
    e2e_tap_text "Close app" >/dev/null 2>&1 || true
    sleep 1
}

run_flow() {
    seed_corpus
    adb_e logcat -c 2>/dev/null || true
    adb_e logcat -v threadtime > "$LOGCAT" 2>&1 &
    LOGPID=$!
    sleep 0.5
    e2e_launch "$PKG" || fail "launch"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

    echo "e2e: waiting for the notes home (launch-time agenda scan runs in the background)"
    rc=0; wait_text_or_anr "New note" 120 || rc=$?
    [ "$rc" -ne 1 ] || { echo "e2e: ANR before the Agenda tab was even tapped"; anr_flow; }
    [ "$rc" -eq 0 ] || fail "notes home did not appear"
    e2e_dismiss_cling || true
    sleep 1

    # ---- the measurement: tap -> agenda fully populated ----
    echo "e2e: tapping Agenda (timing from logcat)"
    adb_e shell log -t e2e_agenda "tap_agenda"
    e2e_tap_text "Agenda" || fail "Agenda tab not tappable"
    rc=0; wait_text_or_anr "$PROBE" 1800 || rc=$?
    [ "$rc" -ne 1 ] || anr_flow
    [ "$rc" -eq 0 ] || fail "corpus task \"$PROBE\" never rendered"
    rc=0; wait_header_settled 120 || rc=$?
    [ "$rc" -ne 1 ] || anr_flow
    [ "$rc" -eq 0 ] || fail "agenda header still loading 120 s after the list rendered"
    on_screen "$PROBE" || fail "corpus task not laid out on screen"
    timings "tap_agenda"
    e2e_screenshot_matching_display "agenda-corpus-01-populated" || fail "screenshot agenda-corpus-01-populated failed"
    e2e_assert_status_bar_legible "$E2E_OUT/agenda-corpus-01-populated.png" "agenda-corpus-01" || fail "status bar illegible"

    # Re-activation must not crash, blank, or re-freeze the list.
    e2e_tap_text "Notes" || fail "Notes tab not tappable"
    sleep 1
    adb_e shell log -t e2e_agenda "tap_agenda_again"
    e2e_tap_text "Agenda" || fail "Agenda tab not tappable (2nd)"
    rc=0; wait_text_or_anr "$PROBE" 120 || rc=$?
    [ "$rc" -ne 1 ] || anr_flow
    [ "$rc" -eq 0 ] || fail "corpus task vanished on re-activation"
    rc=0; wait_header_settled 60 || rc=$?
    [ "$rc" -ne 1 ] || anr_flow
    [ "$rc" -eq 0 ] || fail "header still loading 60 s after re-activation"
    e2e_screenshot_matching_display "agenda-corpus-02-reactivated" || fail "screenshot agenda-corpus-02-reactivated failed"
    e2e_assert_status_bar_legible "$E2E_OUT/agenda-corpus-02-reactivated.png" "agenda-corpus-02" || fail "status bar illegible (2)"

    # Fold pool: flip posture with the list up and re-check it.
    if adb_e emu avd name 2>/dev/null | tr -d '\r' | head -1 | grep -q fold; then
        local state; state=$(adb_e shell cmd device_state print-state 2>/dev/null | head -1 | tr -dc '0-9')
        if [ "$state" = "2" ]; then adb_e emu fold >/dev/null 2>&1; else adb_e emu unfold >/dev/null 2>&1; fi
        sleep 5
        rc=0; wait_text_or_anr "$PROBE" 60 || rc=$?
        [ "$rc" -eq 0 ] || fail "corpus task not on screen after posture flip"
        on_screen "$PROBE" || fail "corpus task clipped after posture flip"
        e2e_screenshot_matching_display "agenda-corpus-03-posture-flip" || fail "screenshot agenda-corpus-03-posture-flip failed"
        e2e_assert_status_bar_legible "$E2E_OUT/agenda-corpus-03-posture-flip.png" "agenda-corpus-03" || fail "status bar illegible (3)"
    fi

    # ---- the exit reporter, proven on a real death: Java crash + relaunch ----
    echo "e2e: am crash -> relaunch -> expect process exit reported kind=java_crash"
    adb_e shell am crash "$PKG" >/dev/null 2>&1 || true
    sleep 3
    dismiss_crash_dialog
    e2e_launch "$PKG" || fail "relaunch after am crash"
    wait_log "process exit reported kind=java_crash" 60 || fail "exit reporter did not report the am crash"
    rc=0; wait_text_or_anr "New note" 60 || rc=$?
    [ "$rc" -eq 0 ] || fail "notes home did not return after relaunch"
    echo "e2e: exit reporter verified (java_crash)"

    echo "e2e: flow complete"
}

# The ANR path: evidence, then close + relaunch to prove the reporter
# captures what the crash handler never sees. Always fails the scenario.
anr_flow() {
    local line
    line=$(grep -m1 "ANR in $PKG" "$LOGCAT")
    echo "e2e: ANR detected: $line" >&2
    e2e_dump > "$E2E_OUT/anr-dialog.xml" 2>/dev/null || true
    e2e_screenshot_matching_display "agenda-corpus-anr-dialog" || true
    timings "tap_agenda"
    e2e_tap_text "Close app" >/dev/null 2>&1 || adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    sleep 2
    e2e_launch "$PKG" || true
    if wait_log "process exit reported kind=anr" 90; then
        echo "e2e: exit reporter captured the ANR: $(grep -m1 'process exit reported' "$LOGCAT")"
    else
        echo "e2e: exit reporter did NOT log the ANR within 90s" >&2
    fi
    collect
    fail "ANR (Notes isn't responding) — the system kills the process and no crash handler runs"
}

[ -f "$CORPUS" ] || fail "corpus tarball not found: $CORPUS (set E2E_NOTES_CORPUS)"
e2e_disable_app_sync "$PKG"

# The exit-reporter legs read the app's local diagnostics record (its
# toggle is off by default): launch once, turn it on in Settings, relaunch.
for i in 1 2 3; do
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    e2e_launch "$PKG"
    e2e_wait_text "New note" 40 && break
done
e2e_dismiss_cling || true
e2e_tap_text "Menu"
e2e_tap_text "Settings"
e2e_set_telemetry on || fail "diagnostics toggle never appeared"
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
sleep 1
sleep 3
run_flow
sleep 1

# Crash checks over the whole log. Exactly one FATAL EXCEPTION is
# expected: the `am crash` induced above to prove the exit reporter.
n_fatal=$(grep -c "FATAL EXCEPTION" "$LOGCAT")
[ "$n_fatal" -le 1 ] || { grep -A 40 "FATAL EXCEPTION" "$LOGCAT" | head -120 >&2; fail "unexpected FATAL EXCEPTION in logcat ($n_fatal, expected the 1 induced)"; }
if grep -qE "Fatal signal|DEBUG   : pid: $PKG" "$LOGCAT"; then
    grep -E -B2 -A12 "Fatal signal|backtrace:" "$LOGCAT" | head -80 >&2
    fail "native crash signal in logcat"
fi
anr_seen && fail "ANR in $PKG during the run"

echo "notes agenda-corpus: OK"
