# notes (Android, Kotlin)

The native Android `notes` client — a Kotlin / Jetpack Compose port of
an Org Mode file viewer, an Org Mode file viewer, with CouchDB sync to the
shared `notes` database.

This is a from-scratch reimplementation: it ships its own Org Mode parser and
Compose renderer (no Kotlin equivalent of the Flutter `the upstream Flutter package` package
exists) and a faithful port of the original's CouchDB replication engine, including
the line-based 3-way merge for offline edits.

## Build

Standard Android Gradle project. APKs are built on the build host
(`./gradlew :app:assembleRelease` → `app/build/outputs/apk/release/
app-release-unsigned.apk`). Unit tests for the parser and merge logic run on
any JVM:

```
./gradlew :app:test
```

## Sync

Replicates against the same `notes` CouchDB database used by the
`the desktop sync daemon` daemon (`device: phone-1`). Telemetry/crash
reports go to a separate `the_diagnostics_record` DB. Credentials are
injected via `BuildConfig` (see `app/build.gradle.kts`, gitignored).

### Deletes

A deleted note stays in the database as a tombstone holding its last
content. The app removes its local copy when a tombstone arrives and
never re-uploads a stale local copy over one. If you edit a note on
this device after it was deleted elsewhere, the delete wins and the
note stays deleted, but your edit is preserved in the tombstone's
content on the server instead of being lost. A note with a previously
deleted name comes back only when you explicitly create it again.
