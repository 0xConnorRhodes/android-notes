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
                  NotesApi  ─▶  api.example.com/notes  ─▶  Mongo
```

All reads come from Room. All writes go to Room first with `dirty = true`;
the worker drains them to the server and pulls remote changes. Offline
editing just works — the queue is the local DB itself.

## Sync model

Same algorithm as `apps/the desktop sync daemon/sync_notes.py` on traveller:

- **POST** new notes (local-id prefix `local-`); on success the row is
  swapped to use the server's ObjectId.
- **PUT** dirty existing notes with `base_rev` for optimistic concurrency.
- **DELETE** dirty tombstones.
- On **409 PathInUse** (POST): pull the existing note at that path and
  replace the local row.
- On **409 RevMismatch** (PUT/DELETE): for MVP, accept the server's version
  (last-writer-wins). Conflict-file preservation is a later phase.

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

- `NOTES_API_BASE` and `API_SERVER_KEY` are baked into `BuildConfig` at
  build time via `app/build.gradle.kts`. Key matches the
  `api/serverKey` sops secret (same one traveller and the build host use).
