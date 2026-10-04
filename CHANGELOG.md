# Changelog

## 2026-10-04 — audiobook_player: volume boost → volume adjust (-25..+25 dB)

Renamed the playback "Volume boost" option to "Volume adjust" and
extended the gain slider from 0..+25 dB to -25..+25 dB so books can be
attenuated too. LoudnessEnhancer handles negative target gain (it's a
gain multiplier), so playback-side changes are just the MIN_GAIN
constant, the slider range, and a signed "±0.0 dB" label format.

## 2026-10-01 — clock: ack push-applied docs (sync status stuck pending)

ClockPushService dropped the ack list SyncEngine.apply returns, so docs
applied from a push payload were never acked to the server — API responses
kept reporting `sync: pending` after the phone had already applied them.
Acks now persist to sync_acks and go out on the next /sync. E2E verified
before this fix: API timer reached the phone via UnifiedPush in ~3 s and
rang on time.

## 2026-10-01 — clock: UnifiedPush registration never ran (silent no-op)

Connector 3.x `UnifiedPush.register` returns silently when no distributor
has been saved for the app yet (`getDistributor(...) ?: return`), so the
clock app never got a push endpoint — API changes only reached the phone on
periodic/app-open sync, minutes late (the 2m E2E timer expired unseen and
became a missed-timer notice). Registration now goes through
`tryUseCurrentOrDefaultDistributor` first, the same pattern as
agent_messenger/devsession/health. Verified the distributor pipeline itself
is alive by pushing to devsession's ntfy.sh endpoint (delivered in 20 s).
Needs a rebuild.

## 2026-09-30 — clock: fix sync never arming + settings tap crash

Two bugs found by inspecting the shipped v6 APK: (1) the app never declared
`android.permission.INTERNET` (upstream clock apps don't use the network), so
every sync/telemetry call failed before leaving the phone — "never synced",
zero HTTP, zero telemetry; (2) `SyncWorker.request()` combined
`setExpedited` with `setInitialDelay`, which throws
"Expedited jobs cannot be delayed" — swallowed at app open (so sync was
never armed) and fatal on the settings Sync-status tap. "Expedited" now just
skips the debounce delay. See
`apps/android/clock/$home_repo/apps/android/learnings/sync-fork-internet-permission-and-expedited-delay.md`.
Needs a rebuild.

## 2026-09-30 — clock: fix launch crash (network on main thread in Telemetry.init)

`Telemetry.init` did a synchronous HttpURLConnection PUT (ensureDb) inside
`App.onCreate` → NetworkOnMainThreadException → the app crashed before the
first frame. DB creation is now lazy on the telemetry thread (ensureDb runs
on the first 404). Also wrapped the async init block (Room open + migration,
preset migration, first sync) in runCatching so a migration failure logs
+ reports instead of crash-looping. Needs a rebuild.

## 2026-09-30 — clock: API + offline-first sync + ntfy fan-out (needs build)

Finished the clock-fork sync work: server `/clock/*` module (CouchDB-backed,
LWW sync feed, Python recurrence port with shared golden vectors, scheduler
with ntfy.sh fan-out and signed action buttons, UnifiedPush wake) is tested
and live; the Android side (Room-persisted timers/stopwatch/presets,
`sync/` package with SyncWorker + ClockPushService + apply engine, missed
notifications, settings UI, `RecurrenceVectorsTest`) is written but NOT yet
built to the phone — run `./gradlew test` + release on the build machine.
Also fixed `scripts/bin/clock` hitting a 307 on the overview call (httpx
`base_url` + empty path resolves to `/clock/`).

## 2026-09-29 — audiobook_player: keep live prepare on redundant setBook

Press-play-to-audio hit 9.5s (2026-09-29 18:05Z): the shipped v95 (built
before the @SingleIn prewarm-churn fix) re-set the playlist 3× at app open,
each set tearing down the in-flight m4b prepare, and the user pressed play
into the last restart. `VoicePlayer.setBook` now no-ops when the same book
is already BUFFERING/READY, so prewarm races, session resumption, and
widget playCurrent reuse the live prepare instead of restarting it. Guard
+ regression test; needs a v96 build to reach the phone.

## 2026-09-24 — podcast_player: fix build, release v59

`PlaybackApi.tryPut` declared `: Boolean` but its last expression
(`client.newCall(req).execute().use { it.isSuccessful }`) was a statement,
not a `return`, so `:app:compileDebugKotlin` failed with "Missing return
statement" and the release script died before shipping. Added the explicit
`return`; `android-release podcast_player` then built and deployed v59 to
the phone sync folder.

## 2026-09-24 — podcast_player: optional cleanup of played episode files

New Settings → Storage toggle "Remove played episode files" (default off).
When on, an app-open cleanup deletes a local file once its episode has been
played to the end more than 24h ago (relpath doc finished=true, updatedAt
older than a day; currently-playing file skipped, replay flips the flag back
within 30s). New `PlaybackApi.allRelpathStates()` feeds it; the walk reuses
`FolderListing.listMediaRecursive`. Manual mark-listened keeps its existing
immediate delete. Telemetry: `played_cleanup`.

## 2026-09-24 — podcast_player: finishing an episode now marks it played

Two bugs kept played-to-end episodes from showing "Listened":

- `PlayerConnection.saveCurrent()` kept its periodic push running while the
  finished episode stayed loaded, writing `finished=false` to the Couch
  relpath doc every 30s and clobbering the end-of-episode `finished=true`
  within a minute. It also re-saved `position=duration` right after
  `positions.clear()`, so a replay would have started at the very end. Now
  STATE_ENDED pushes `finished=true` with position 0.
- `mergeBacklog` put `remoteEp.listened` (API value, computed from guid docs
  only) between the explicit guid doc and the relpath-doc fallback, so its
  non-null `false` masked playback-derived Listened on every feed row. The
  chain is now guid doc → relpath doc, both read straight from Couch.

Follow-up (same day, diagnosed via telemetry after v51): the server side
was correct (`finished=true`, pos 0) but the badge still didn't appear —
BrowserScreen stays composed under the player sheet and its listened
fetch never re-ran while the folder stayed open. The effect is now also
keyed on nowPlaying uri/isPlaying, so finishing an episode refetches the
flags immediately.

## 2026-09-20 — audiobook_player: v90 release build fixes

Release build was failing on three unrelated spots, all fixed to get
v90 compiled and deployed: `CouchSync.kt` was missing its
`kotlinx.coroutines` imports (CoroutineScope/SupervisorJob/launch/
Channel) for the fire-and-forget progress push channel;
`PlaybackService.release()` discarded the `runCatching` result, which
the `-Werror` build treats as an error (now logs via `Logger.w`);
`RemotePositionDialog` relied on a smart cast of a cross-module
nullable property (hoisted to a local).

## 2026-09-19 — audiobook_player: volume boost up to 25 dB

Session: `audiobook-volume-boost` (devsession ead74j). Raised
`VolumeGain.MAX_GAIN` from 9 dB to 25 dB. The boost dialog slider on the
playback screen (⋮ → Volume boost) reads its range from `MAX_GAIN`, so the
new ceiling flows through with no other changes. Note: values this far
above the 9 dB upstream default can clip/distort on quiet speakers pushed
loud — that's inherent to amplification, not a bug.

## 2026-09-19 — notes: autocorrect-on-Enter no longer breaks list continuation

Gboard delivers Enter-with-autocorrect as one edit that rewrites the last
word ("ipad" → "iPad") and appends the newline, with the composing span
already cleared. `parseEnterInsertion` rejected any pre-newline text that
differed from the deleted text, so the bullet/checkbox prefix was never
spliced onto the new line (telemetry `list_cont_miss`: `pad`→`Pad\n`,
`viuld`→`could\n`). The pre-newline-equality check is gone (Enter evidence
is now a single newline with only horizontal ws after it) and
`detectNewlineInsert` gained a diff-hunk fallback guarded to newline-count
+1, so normal typing never diffs. Multi-line pastes are still rejected.


## 2026-09-15 — speed tool row: center-on-activate with ±0.05x arrows

Session: `audiobook-speed-toolbar` (devsession 3zmiyr). Reworked the
playback-speed control below the cover art into a proper tool row
(`ToolRow.kt`). Tapping the speed button now collapses the row to just that
tool centered, grows chevron-left/right companion buttons in on either side
(± 0.05x, clamped 0.5x–3.5x), and keeps the full-width slider underneath.
Deactivating reverses it. Non-selected tools shrink to nothing while the
selected one glides to center (row is always centered between two equal
weighted spacers), so future tools added to the row get the same
activate/deactivate behavior for free.

## 2026-09-13 — narrow editor can never silently drop typed text

Session: `recover-conscience-note` (devsession mh8but). Root incident: the
penance notes typed after ***REMOVED***
a 2026-09-12 evening (the assigned prayers + a scratch note) were typed into the narrow editor on
`* next` and lost — 21 consecutive `note_narrow_save_refused` telemetry
events, zero user-visible signal, buffer discarded on editor close.
Full write-up: `$home_repo/apps/android/learnings/silent-narrow-refusal-data-loss.md`.

### What changed

**1. Refusal made visible (first patch, superseded by 2)**

- `OrgEditor` gained an optional `banner: String?` param — an error-colored
  line rendered above the editor text.
- `NarrowScreen` passes `state.error` as that banner while editing (the
  underlying view isn't composed while the editor is up).

**2. Slot splice — refusals eliminated (the real fix)**

- `spliceSectionEdit` rewritten in `org/OrgTreeUtils.kt` as a span
  replacement: the buffer replaces a path-addressed slot in the parent doc
  (Emacs narrow-to-region semantics). New pieces:
  - `OrgDocument.pathTo(node)` — identity path of a node (child indices).
  - `OrgDocument.replaceSlot(parent, index, nodes)` — rebuild ancestors,
    replace one child with a node list; other paths stay valid.
  - `NarrowSlot(parent, index, level)` — the editor's splice anchor,
    captured once on first autosave, cleared on remote reload.
- Buffer shapes that used to be refused now all save:
  - extra top-level headlines → splice in as siblings at the section's depth;
  - deleted headline → section degrades to slot text (belongs to the
    section above); view reports "saved without a headline";
  - blank buffer → section deleted.
- Whole subtrees re-level together (delta shift), fixing the old bug where
  only the top headline was re-leveled and a child could become a sibling.
- Why path-addressed, not node identity: identity anchors die on every
  rebuild, and re-resolved identities drift once the buffer isn't exactly
  one section — merged prologue text duplicated on every resave
  (regression test `headlinelessResaveDoesNotDuplicate`).
- Remaining null return (stale slot after external restructuring) keeps the
  buffer in the editor with an error banner +
  `note_narrow_save_stale_slot` telemetry. `note_narrow_save_refused` is
  gone. Save exceptions now set `state.error` too.

### Behavior contract

The editor is never the only copy of typed text, except within the 500 ms
autosave debounce. Whatever the buffer holds is what the section's span in
the file becomes — nothing is refused for shape.

### Verification

- JVM harness (no gradle; recipe in
  `$home_repo/apps/android/learnings/jvm-parser-test-without-gradle.md`): 9 assertions over
  `org/*.kt` — all pass.
- `SpliceSectionEditTest` rewritten for the new contract
  (`./gradlew :app:test` on a builds-enabled machine).
- No APK built this session (devsession builds off).
