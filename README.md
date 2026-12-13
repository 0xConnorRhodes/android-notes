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
