#!/usr/bin/env bash
# notes agenda-corpus — the Agenda tab against a REALISTIC vault, not a
# 3-task fixture.
#
# Why (Connor, 2026-11-27): the Agenda tab crashed on his phone and was
# very slow when it did populate. Every other agenda scenario seeds two or
# three tasks, so neither the crash nor the multi-second scan could show
# up here. This scenario seeds alarge vault (NOTE: ~1.7k notes,
# ~2.5 MB, the shape of the real one) and then:
#
#   1. taps Agenda and waits for the list to populate, timing tap ->
#      populated (wall clock; printed as `agenda-corpus: populate_ms=N`).
#      This is the repeatable measurement for perf work on the scan.
#   2. asserts the expected task rows are on screen (bounds-checked —
#      the pager keeps the other tab composed off-screen).
#   3. hard-fails on any FATAL EXCEPTION in logcat, and dumps the trace.
#
# The corpus is a tar.gz of a `notes/` directory, from
# $E2E_NOTES_CORPUS (default /tmp/notes-corpus.tgz). It is extracted into
# the app's files/notes/ with run-as. Sync stays off (e2e_no_sync) so the
# corpus never reaches CouchDB.
#
# Usage: E2E_NOTES_CORPUS=/path/notes-corpus.tgz android-e2e notes agenda-corpus
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
CORPUS="${E2E_NOTES_CORPUS:-/tmp/notes-corpus.tgz}"
# The FIRST row of the real corpus's agenda in list order (sort is
# keyword, then path, then line — see AgendaViewModel.reload). "Populated"
# means this row is laid out on screen, i.e. the list rendered its top,
# not just that the scan finished. Override when the corpus changes.
PROBE="${E2E_AGENDA_PROBE:-rotate Firefox sync password}"

fail() { echo "e2e: FAIL - $1" >&2; e2e_dump > "$E2E_OUT/fail.xml" 2>/dev/null || true; exit 1; }

[ -f "$CORPUS" ] || fail "corpus tarball not found: $CORPUS (set E2E_NOTES_CORPUS)"

seed_corpus() {
    adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
    sleep 1
    adb_e shell "run-as $PKG sh -c 'mkdir -p files && rm -rf files/notes'"
    adb_e push "$CORPUS" /data/local/tmp/notes-corpus.tgz >/dev/null || fail "push corpus"
    # run-as cannot read /data/local/tmp on every API level reliably; pipe
    # the tarball through stdin instead so no world-readable copy lingers.
    adb_e shell "run-as $PKG sh -c 'cat > files/notes-corpus.tgz'" < "$CORPUS" || fail "stage corpus"
    adb_e shell "run-as $PKG sh -c 'cd files && tar -xzf notes-corpus.tgz && rm -f notes-corpus.tgz'" || fail "extract corpus"
    local n
    n=$(adb_e shell "run-as $PKG sh -c 'find files/notes -name \"*.org\" | wc -l'" | tr -dc '0-9')
    echo "e2e: seeded $n org files into files/notes"
    [ "${n:-0}" -ge 1000 ] || fail "corpus too small ($n files) — not a realistic vault"
    adb_e shell rm -f /data/local/tmp/notes-corpus.tgz >/dev/null 2>&1 || true
}

# e2e_node_bounds does a SUBSTRING match on text/desc (unlike the exact
# match in its doc comment): prints "x1 y1 x2 y2" of the first hit.
on_screen() { # SUBSTRING
    local b x1 y1 x2 y2 w h
    b=$(e2e_node_bounds "$1" 2>/dev/null) || return 1
    read -r x1 y1 x2 y2 <<< "$b"
    read -r w h <<< "$(e2e_disp_size)"
    [ "${x2:-0}" -gt 0 ] && [ "${x1:-0}" -lt "$w" ] && [ "${y2:-0}" -gt 0 ] && [ "${y1:-0}" -lt "$h" ]
}

run_flow() {
    seed_corpus
    e2e_launch "$PKG" || fail "launch"
    adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    e2e_wait_text "New note" 90 || fail "notes home did not appear"
    e2e_dismiss_cling
    sleep 1

    # ---- the measurement: tap -> agenda fully populated ----
    # "Fully populated" = the header count stops being the loading ellipsis
    # AND a real corpus task row is laid out on screen. Polled at 100 ms.
    # ---- the measurement: tap -> agenda fully populated ----
    # "Fully populated" = the header count stops being the loading ellipsis
    # AND a real corpus task row is laid out on screen.
    #
    # INSTRUMENT CAVEAT (2026-11-27): a uiautomator-dump poll reported
    # populate_ms=298381 for this flow. uiautomator dump waits for the UI
    # to idle before returning, so that number conflates scan time with
    # the dump's own blocking and is NOT a usable baseline. The poll here
    # therefore tails logcat instead (non-blocking), and the authoritative
    # number is the app's own `agenda_scan_ms=` line, emitted by
    # AgendaViewModel.reload when the list lands.
    echo "e2e: tapping Agenda (timing tap -> populated)"
    adb_e logcat -c 2>/dev/null || true
    local t0 t1 ms i line
    t0=$(date +%s%3N)
    e2e_tap_text "Agenda" || fail "Agenda tab not tappable"
    # Poll logcat for the app's own completion line (non-blocking, 50 ms).
    for i in $(seq 1 1800); do   # 90 s cap
        if adb_e logcat -d 2>/dev/null | grep -q "agenda_scan_ms="; then break; fi
        sleep 0.05
    done
    t1=$(date +%s%3N)
    line=$(adb_e logcat -d 2>/dev/null | grep "agenda_scan_ms=" | tail -1)
    ms=$((t1 - t0))
    echo "agenda-corpus: tap_to_settled_ms=$ms"
    echo "agenda-corpus: $line"
    [ -n "$line" ] || fail "no agenda_scan_ms line in logcat within 90 s"
    # The app's number is the measurement; the wall clock above includes
    # logcat -d polling overhead and is reported for sanity only.
    echo "agenda-corpus: populate_ms=$(echo "$line" | sed -E 's/.*agenda_scan_ms=([0-9]+).*/\1/')"
    e2e_wait_text "$PROBE" 60 || fail "corpus task did not render after scan"
    e2e_screenshot_matching_display "agenda-corpus-01-populated"
    e2e_assert_status_bar_legible "$E2E_OUT/agenda-corpus-01-populated.png" "agenda-corpus-01" || fail "status bar illegible"
    on_screen "$PROBE" || fail "corpus task \"$PROBE\" never populated on screen (${ms}ms)"
    ! e2e_text_on_screen "…" || fail "agenda still loading after ${ms}ms"

    # Second tap cycle: the list must already be there (warm), and a
    # re-activation must not crash or blank it.
    e2e_tap_text "Notes" || fail "Notes tab not tappable"
    sleep 1
    e2e_tap_text "Agenda" || fail "Agenda tab not tappable (2nd)"
    e2e_wait_text "$PROBE" 30 || fail "corpus task vanished on re-activation"
    e2e_screenshot_matching_display "agenda-corpus-02-reactivated"
    e2e_assert_status_bar_legible "$E2E_OUT/agenda-corpus-02-reactivated.png" "agenda-corpus-02" || fail "status bar illegible (2)"
    echo "e2e: flow complete (populate_ms=$ms)"
}

e2e_disable_app_sync "$PKG"
adb_e logcat -c 2>/dev/null || true
sleep 5
run_flow
sleep 1

if adb_e logcat -d 2>/dev/null | grep -q "FATAL EXCEPTION"; then
    adb_e logcat -d | grep -A 40 "FATAL EXCEPTION" | head -90 >&2
    fail "FATAL EXCEPTION in logcat"
fi
# A native crash (SIGSEGV / SIGABRT) never reaches the uncaught-exception
# handler, so it produces no FATAL EXCEPTION line — check the tombstones
# summary too, since "crash with nothing in telemetry" is exactly that.
if adb_e logcat -d 2>/dev/null | grep -qE "Fatal signal|DEBUG   : pid: $PKG|Process $PKG.*died.*signal"; then
    adb_e logcat -d | grep -E -B2 -A12 "Fatal signal|backtrace:" | head -80 >&2
    fail "native crash signal in logcat"
fi

echo "notes agenda-corpus: OK"
