# notes (Android, Kotlin)

Native Kotlin / Jetpack Compose port of the Flutter **the original app** app
([the original app.org](https://the original app.org); the vendored copy once at
A private Org Mode file viewer with
CouchDB sync to the same `notes` database as the `apps/the desktop sync daemon` daemon.
This supersedes the old Room-based `notes` app (removed); it is now the
canonical Android `notes` client (`applicationId com.connor.notes`).

The app implements its own Org Mode parser and Compose renderer from
scratch — there is no Kotlin/Compose equivalent of the Dart `the upstream Flutter package`
package the original app used for parsing + rendering.

## Layout

```
app/src/main/kotlin/com/connor/notes/
  org/                 # Org Mode engine (no Android deps — pure JVM, unit-tested)
    OrgNode.kt         # AST: OrgDocument/Section/Headline/Paragraph/Markup/Link/…
    OrgParser.kt       # recursive-descent block parser
    OrgInline.kt       # inline parser (emphasis, links, timestamps, latex)
    OrgSerializer.kt   # AST → org markup (for saving edits)
    OrgAnalysis.kt     # document analysis + checkbox/stats
    Agenda.kt          # todoEntries + HeadlineId/HeadlineRef (find a task after its line moved)
    NoteEdits.kt       # whole-note edits one at a time (read → change → write under one lock)
    NativeLineReader.kt
  data/                # DataSource hierarchy, RememberedFile, Preferences (DataStore)
  sync/                # CouchDB replication (faithful port of the original's couchdb_sync/)
    CouchClient.kt     # REST client (same plaintext-`content` schema)
    SyncState.kt       # .sync_state.json (last_seq + per-file rev/hash/ancestor)
    Merge.kt           # line-based 3-way merge (diff3-style)
    CouchSync.kt       # bootstrap + longpoll pull + debounced push + 409 merge
    FileDataSource.kt  # DataSource backed by a synced file
    SyncConfig.kt      # credentials from BuildConfig
    NotesTree.kt       # the home's note tree: last settled snapshot first, then the directory
    SyncHold.kt        # e2e-only sync gate (cold-start-cache scenario)
  ui/
    theme/             # Material3 theme (the original's #006058 palette)
    synced/            # app home / launch screen: CouchDB-synced notes list, live status, create
    document/          # DocumentScreen + OrgRenderer (the Compose AST renderer)
    editor/            # plain-text editor (save → push)
    settings/          # theme + policy toggles
    agenda/            # the Agenda tab: TodoScan (vault scan + per-note cache),
                       # AgendaViewModel (list + reader pane; every edit is a
                       # NoteEdits read-modify-write), AgendaSplitScreen
  NotesApp.kt          # app container (Preferences + NotesTree + CouchSync + notesDir + crash handler)
  telemetry/Telemetry.kt  # best-effort event + crash reporting → the_diagnostics_record CouchDB DB
  MainActivity.kt
app/src/test/kotlin/   # JVM unit tests (parser, merge, note listing, engine robustness): ./gradlew :app:test
```

## Server settings

Everything the app talks to is user-entered on device (Settings) and
nothing is baked into the build:

- **CouchDB sync** (Settings > Sync): server URL, database, username,
  device name, and password (Keystore-encrypted at rest). Sync stays
  off until every field is set; SyncEngineController observes the
  settings and recreates the engine in-process on change, so an import
  or edit takes effect immediately. The sync engine needs the
  `_design/notes/_view/by_path` view installed in the database (the
  desktop sync daemon installs it).
- **Attachment upload** (Settings > Attachments): a full upload
  endpoint URL plus a scoped key (Keystore-encrypted). The Attach
  image button stays hidden until both are set. The upload POSTs
  multipart/form-data (field "file") with an `x-api-key` header and
  inserts the returned URL as an org image link.
- **Send to Agent** (Settings > Send to Agent): a full endpoint URL
  plus a scoped token (Keystore-encrypted). The button and overlay
  stay hidden until both are set. Sends queue on disk
  (`files/notes_send/`) and POST multipart with an `x-agent-token`
  header; the queue worker drops queued sends quietly if the settings
  are later emptied.
- Each of the three connection sections has a **Test connection**
  button (`settings/ConnectionTest.kt`): a real request with the
  currently entered (possibly unsaved) values, showing the raw HTTP
  status and body or the raw exception. Sync GETs the database info;
  Attachments uploads a labeled test file; Send to Agent posts a
  labeled test message.
- **Local diagnostics record** (Settings > Diagnostics): off by
  default; when on, events and crash records append to
  `files/telemetry/events.jsonl` locally. Nothing leaves the device.

All settings persist across app updates (same applicationId + signing
key). The device builds/CI need no secrets: assemble works with no
local configuration at all.

## Building
