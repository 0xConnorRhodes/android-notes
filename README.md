# notes (Android)

Markdown notes editor for the example.com notes sync system. Mirrors
the architecture of `apps/android/movie_player` (Compose + OkHttp + scoped
storage, single `app` module, no Jetpack Navigation — back-stack managed
in `MainActivity`).

## Architecture

```
UI (Compose)  ─▶  NotesRepository  ─▶  Room (notes.db, source of truth for UI)
                       ▲                       │
                       │                       │ (dirty rows)
                  SyncWorker  ◀──  WorkManager (15-min periodic + on-demand)
                       │
                       ▼
                  NotesApi  ─▶  couch.example.com/notes  ─▶  CouchDB
```

All reads come from Room. All writes go to Room first with `dirty = true`;
the worker drains them to CouchDB and pulls remote changes. Offline
editing just works — the queue is the local DB itself.

## Sync model

The worker talks directly to CouchDB's HTTP API. CouchDB is canonical.

- **PUT** new notes (client-generated UUID `_id`); on success the local row
  is swapped from `local-<uuid>` to the CouchDB id and `_rev`.
- **PUT** dirty existing notes with `_rev` for optimistic concurrency.
- **PUT** dirty tombstones (soft-delete via `deleted: true` field).
- On **409** (rev mismatch): re-GET the current doc from CouchDB and accept
  the server's version (last-writer-wins for MVP). Conflict-file preservation
  is a later phase.
- **Pull** via `GET /notes/_changes?since=<seq>&include_docs=true`. The
  watermark is CouchDB's `last_seq` (server-authoritative, monotonic — no
  clock-based race conditions). First sync uses `_all_docs` for bulk pull.

## Build

From `apps/android/notes/`:

```sh
./gradlew assembleRelease
# APK: app/build/outputs/apk/release/app-release-unsigned.apk
```

Bump `versionCode` in `app/build.gradle.kts` for each release. The APK
gets to the phone via the syncthing `Sync` folder (same pattern as
movie_player).

## Config

- `COUCH_URL`, `COUCH_USER`, and `COUCH_PASSWORD` are baked into
  `BuildConfig` at build time via `app/build.gradle.kts`. The password
  matches the `couchdb/adminPassword` sops secret on the build host.
