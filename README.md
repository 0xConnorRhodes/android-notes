# the Kotlin port

A native Kotlin / Jetpack Compose client — an Org
Mode file viewer — with CouchDB sync to the shared `notes` database.

This is a from-scratch reimplementation: it ships its own Org Mode parser and
Compose renderer (no Kotlin equivalent of the Flutter `the upstream Flutter package` package
exists) and a faithful port of the original's CouchDB replication engine, including
the line-based 3-way merge for offline edits.

## Build

Standard Android Gradle project. APKs are built on a separate machine
(`./gradlew :app:assembleRelease`). Unit tests for the parser and merge logic
run on any JVM:

```
./gradlew :app:test
```

## Sync

Replicates against the same `notes` CouchDB database used by the Flutter
the original app, the native `notes` app, and the `the desktop sync daemon` daemon. Credentials are
injected via `BuildConfig` (see `app/build.gradle.kts`).
