# the Kotlin port

Native Kotlin / Jetpack Compose port of the Flutter **the original app** app
A private Org Mode notes app with CouchDB sync to
the same `notes` database as the Flutter the original app, the Kotlin `notes` app, and
the `apps/the desktop sync daemon` daemon.

Unlike the Flutter the original app (which depends on the Dart `the upstream Flutter package` package for
parsing + rendering), this app implements its own Org Mode parser and Compose
renderer from scratch — there is no Kotlin/Compose equivalent of
`the upstream Flutter package`.

## Layout

```
app/src/main/kotlin/com/connor/notes/
  org/                 # Org Mode engine (no Android deps — pure JVM, unit-tested)
    OrgNode.kt         # AST: OrgDocument/Section/Headline/Paragraph/Markup/Link/…
    OrgParser.kt       # recursive-descent block parser
    OrgInline.kt       # inline parser (emphasis, links, timestamps, latex)
    OrgSerializer.kt   # AST → org markup (for saving edits)
    OrgAnalysis.kt     # document analysis + checkbox/stats
    NativeLineReader.kt
  data/                # DataSource hierarchy, RememberedFile, Preferences (DataStore)
  sync/                # CouchDB replication (faithful port of the original's couchdb_sync/)
    CouchClient.kt     # REST client (same plaintext-`content` schema)
    SyncState.kt       # .sync_state.json (last_seq + per-file rev/hash/ancestor)
    Merge.kt           # line-based 3-way merge (diff3-style)
    CouchSync.kt       # bootstrap + longpoll pull + debounced push + 409 merge
    FileDataSource.kt  # DataSource backed by a synced file
    SyncConfig.kt      # credentials from BuildConfig
  ui/
    theme/             # Material3 theme (the original's #006058 palette)
    synced/            # app home / launch screen: CouchDB-synced notes list, live status, create
    document/          # DocumentScreen + OrgRenderer (the Compose AST renderer)
    editor/            # plain-text editor (save → push)
    settings/          # theme + policy toggles
  NotesApp.kt          # app container (Preferences + CouchSync + notesDir + crash handler)
  telemetry/Telemetry.kt  # best-effort event + crash reporting → the original app_kotlin_telemetry CouchDB DB
  MainActivity.kt
app/src/test/kotlin/   # JVM unit tests (parser, merge, note listing, engine robustness): ./gradlew :app:test
```

## Sync credentials

Same as the other clients — baked into `BuildConfig` via
`app/build.gradle.kts` (`COUCH_URL`, `COUCH_DB`, `COUCH_USER`,
`COUCH_PASSWORD`, `COUCH_DEVICE`). Rotate in lockstep with
`apps/android/notes/app/build.gradle.kts`, the Flutter original's
`lib/src/couchdb_sync/config.dart`, `apps/the desktop sync daemon`, and `secrets.yaml`.

## NEVER BUILD

Same rule as the rest of `apps/android/`: APKs are built on a separate
machine. Do not run `./gradlew` here — make source changes, commit, and hand
off. (Unit tests via `./gradlew :app:test` are fine on the build machine.)

## Status / scope

Faithful port of the architecture and the sync/conflict layer. **Implemented:**
parsing + rendering of the full org construct set; the synced/document/editor/
settings/agenda/narrow screens; full bidirectional CouchDB replication
with 3-way merge; DataStore-backed preferences; in-document search (plain +
regex, with match highlighting and prev/next navigation over a flattened
LazyColumn); sparse-tree filtering (TODO/tag/priority/custom chips); narrow-to-
section (with edit-back that splices the edited section into the parent doc);
undo/redo; checkbox toggle **with `[/]`/`[%]`/`[N/M]` cookie recalculation**
and save-back; remote image rendering (Coil) with a pinch-to-zoom viewer;
local/relative image inlining; `#+INCLUDE` transclusion (recursive, re-leveled);
`[cite:@key]` citation rendering **+ tap-to-resolve via a hand-rolled BibTeX
reader against `#+BIBLIOGRAPHY:`**; timestamp tap-to-edit (date+time pickers);
agenda computation (SCHEDULED/DEADLINE with repeater expansion); local agenda
notifications (hourly WorkManager + NotificationManager channel, configurable
lead time + test button); background CouchDB sync (periodic WorkManager);
wakelock (FLAG_KEEP_SCREEN_ON); saveable scroll restoration; **org-protocol
`capture` + Android share-sheet** (headless `CaptureActivity` appends to a
configurable capture note); **launcher quick actions** (New note / top recent);
**open `.org` files via VIEW intent** (file/content/http, with deep-link
handling); **launcher-shortcut + intent-driven navigation**; `#+LINK:`
abbreviation expansion; reader mode (clean view); per-doc text scale + font
family; first-run remote-image prompt; an About dialog; text selection within
rows; and an editor toolbar (bold/italic/underline/strike/code/link/date/list/
indent) with Ctrl-S/Ctrl-W shortcuts and a discard-changes guard.

**Still deferred (by request):** OpenPGP section encryption, in-app purchases
(store monetization only). **Localization is intentionally absent — the app is
English-only by design.** The Org parser is a read-oriented subset; it does
not yet round-trip every org edge case losslessly, and LaTeX renders as raw
monospace (no JVM math renderer). Relative `.org` file links open only for
remote-http sources; SAF-relative resolution for `content://` files is not
wired (native sources return an error from `resolveRelative`).
