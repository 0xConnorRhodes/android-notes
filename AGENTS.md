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

## Sync credentials

Same as the other clients — baked into `BuildConfig` via
`app/build.gradle.kts` (`COUCH_URL`, `COUCH_DB`, `COUCH_USER`,
`COUCH_PASSWORD`, `COUCH_DEVICE`). `app/build.gradle.kts` is gitignored
(secrets); rotate the password in lockstep with `apps/the desktop sync daemon` and
`secrets.yaml` (`couchdb/adminPassword`). The device id is `phone-1`.

## Building

APKs are built on **the build host** (the toolchain is `modules/android-dev.nix`:
JDK 17 Temurin, Gradle, Android SDK build-tools 35.0.0 + platform 35). From
`apps/android/notes/`:

```
./gradlew :app:assembleRelease
# → app/build/outputs/apk/release/app-release-unsigned.apk
```

Unit tests run on any JVM: `./gradlew :app:test`.

The toolchain was previously disabled on the build host over OOM concerns; the
gradle daemon is RAM-heavy on this 8 GB box, so watch memory (see
`$home_repo/apps/android/learnings/oom-kill-on-release-build.md` in the audiobook_player for the
related failure). Close other large processes before building.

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
notifications (AlarmManager exact alarms — `setExactAndAllowWhileIdle`,
chain-scheduled ≤8, re-registered on fire/save/pull/boot/time-change, with
inexact fallback without the Android-12+ permission, an 08:00 default for
date-only tasks, and the hourly worker demoted to a never-early catch-up
sweep; test button); background CouchDB sync (periodic WorkManager);
wakelock (FLAG_KEEP_SCREEN_ON); saveable scroll restoration; **org-protocol
`capture` + Android share-sheet** (headless `CaptureActivity` appends to a
configurable capture note); **launcher quick actions** (Capture / Quick Note /
New Task / Daily Note / New note); **org mobile-capture flow** (launcher long-press → searchable
list of notes tagged `mobile-capture` → empty `* ` buffer → exit appends a new
headline section at the end of the chosen note);
**create-from-search** (shared by the home list search and the
note-search overlay opened from an open note, viewer, editor, or
narrow view: a round accent "+" button inside the search field, before
the clear button, creates a note named after the query with spaces
replaced by hyphens + `.org` in the notes root and opens it in the
editor; the no-results screen offers the same action as a
`Create note "<query>"` row under the "No notes match" text; the results
list is never modified; hidden when a note already has that exact
filename, ignoring case, or the query has a path separator; see
`ui/SearchCreate.kt`);
**open `.org` files via VIEW intent** (file/content/http, with deep-link
handling); **launcher-shortcut + intent-driven navigation**; `#+LINK:`
abbreviation expansion; **grayscale-aware high-contrast theming** (while the
phone's accessibility grayscale mode is on, the app switches to Modus
Operandi/Vivendi, Emacs's WCAG-AAA themes, live via a Settings.Secure
ContentObserver); reader mode (clean view); per-doc text scale + font
family; first-run remote-image prompt; an About dialog; text selection within
rows; an editor toolbar (bold/italic/underline/strike/code/link/date/list/
indent) with Ctrl-S/Ctrl-W shortcuts and a discard-changes guard; and **image
attachments via S2** (editor toolbar photo-picker → `api.example.com/
upload` → `[[s2 url]]` inserted at the caret; see `attach/AttachmentUploader.kt`).

**Still deferred (by request):** OpenPGP section encryption, in-app purchases
(store monetization only). **Localization is intentionally absent — the app is
English-only by design.** The Org parser is a read-oriented subset; it does
not yet round-trip every org edge case losslessly, and LaTeX renders as raw
monospace (no JVM math renderer). Relative `.org` file links open only for
remote-http sources; SAF-relative resolution for `content://` files is not
wired (native sources return an error from `resolveRelative`).
