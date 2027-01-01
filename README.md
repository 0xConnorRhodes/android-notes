# notes (Android)

A native org-mode notes app for Android: browse, read, and edit org
files on device, with optional CouchDB sync. Kotlin and Jetpack
Compose, with its own Org Mode parser and renderer. Inspired by the
orgro app; the parser and renderer are written from scratch.

## Functions

- Org notes from a local folder: document view (headings, folding,
  lists, tables, links, timestamps, logbook/clock lines, properties
  drawers) and a plain-text editor with syntax highlight overlay.
- Narrowing: long-press a heading to open just its sub-tree; fold and
  unfold inside the narrowed view.
- Agenda tab: TODO entries across the vault with a reader pane,
  per-note scan cache, and tap-to-edit.
- Scheduling and deadlines: a schedule/deadline overlay with calendar
  and time pickers, exact-alarm notifications for due tasks, and a
  date-only reminder hour setting.
- CouchDB sync (optional): user-entered server settings, longpoll
  pull, debounced push, line-based three-way merge for offline edits,
  and tombstone deletes. Off until configured.
- Daily note shortcut: opens today's note (`dn/<yymmdd>.org`), seeding
  a templated placeholder if it has not synced yet.
- Capture: shares and org-protocol captures land in a target note.
- Search, tag picker, link picker, refile, and editor toolbar
  customization.
- Image attachments: uploads through a user-configured endpoint and
  inserts the returned URL as an org image link (off until configured).
- Send to Agent: sends the note (or a selected region, with voice) to
  a user-configured endpoint with a scoped token (off until
  configured).
- Local diagnostics record (off by default): events and crash records
  append to a file on the device only.

## Server settings

Sync, attachment upload, and Send to Agent are configured once in
Settings; secrets are stored Keystore-encrypted and nothing is baked
into the build. Sync requires the database to carry the
`_design/notes/_view/by_path` view.

## Build

Standard Android Gradle project (JDK 17, AGP 8.x, compileSdk 35):

```
./gradlew :app:assembleDebug
./gradlew :app:test
```

Unit tests cover the parser, the sync merge/tombstone engine, and UI
transform logic on the JVM; the e2e scenarios under
`scripts/android-e2e/` drive the built APK on an emulator.

## TLS on old Android

Android 7.0 through 9 (the minSdk floor up to API 28) cannot negotiate
the key exchange and signature algorithms current server certificates
are issued with, and their built-in root stores predate several current
certificate authorities. On those levels the app bundles its own TLS
stack halves and installs them at process start, before any network
code runs (`app/src/main/kotlin/com/connor/notes/net/Tls.kt`):

- the Conscrypt provider (`org.conscrypt:conscrypt-android`), inserted
  as the highest-priority security provider so every TLS connection in
  the process uses it;
- the Mozilla root certificate set as an asset
  (`app/src/main/assets/tls/mozilla-roots.pem`), the bundle curl
  publishes at https://curl.se/ca/cacert.pem (the set Firefox ships),
  verified against the publisher's SHA-256 file at download time. The
  trust manager anchors exactly on these certificates; hostname
  verification stays on everywhere and there is no accept-all path.

On Android 10 (API 29) and above the platform TLS stack and root store
stay exactly as they are: nothing is inserted and nothing is wired, so
a modern Android level is unaffected beyond APK size.

Refresh the roots with `scripts/refresh-mozilla-roots.sh`: it
downloads the current bundle, checks it against the published
checksum, and replaces the asset and its `.sha256` sidecar. Review the
diff (certificates added and removed), then build and release as
usual; no code changes are needed for a refresh. Unit tests fail the
build on a missing or truncated bundle.

## Settings import over ADB

The same settings bundle the in-app import takes (Settings > Import
settings) can be applied over adb, so a script or agent can bootstrap a
fresh install without touching the screen. Two surfaces, both explicit
component only (no intent filters):

```sh
# silent path (needs the one-time grant; result bundle + logcat):
adb shell content call --uri content://.adbimport \
    --method import --arg "$(cat settings-blob.json)"

# or the approval screen (field names only, one Import tap):
adb shell am start -n /.AdbImportActivity \
    --es content "$(cat settings-blob.json)"

adb logcat -d -s AdbSettingsImport
```

(The blob is passed as one device-side command with the JSON in single
quotes; `--es path /path/on/device` also works when the file is
somewhere the app can read — its own dirs only, on modern Android.)

How it stays safe:

- Only the adb shell (or root) can reach the silent path: a provider
  call carries the sender's Binder uid, and the provider refuses every
  other caller outright, so no other app on the device can trigger an
  import, silently or with a tap.
- The silent path additionally needs the one-time grant: "Allow future
  ADB imports without asking" on the approval screen (or Allow/Revoke
  in the import section), flipped in person once. Without it the
  provider refuses with `reason=needs_grant`, and the screen always
  shows the field-names-only summary and the same one approval tap as
  the in-app import — an activity cannot verify who started it, so
  the tap is the gate there.
- Values never reach the screen or the log: summaries name fields,
  results name sections plus the raw probe outcome (OK (HTTP 200) or
  the same error the section's own Test connection button shows).
  A malformed file's error is shown raw on screen; the logcat line
  carries the reason only.
- After applying, the filled sections are probed exactly like the
  in-app import and the raw outcomes are shown; the content call
  returns `result=applied|rejected`, `reason=…`, `fields=…` (sorted),
  and `test.<section>=ok|fail`, and logcat carries `RESULT APPLIED
  fields=…`, `TEST <section> ok|fail`, and `RESULT REJECTED reason=…`
  under the `AdbSettingsImport` tag for scripts to read.

Threat model, plainly: ADB access on an unlocked, authorized device is
already game over for anything on it, so the gate is not against adb
itself — it is against every other app on the device (which can never
reach this surface) and against a rogue adb host applying settings
silently (which needs the one-time grant, granted on the screen, in
person). Rotate a token, revoke the grant, and a stale host is back to
needing the tap.

