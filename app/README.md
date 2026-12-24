# App

Native Android client (Kotlin/Compose, min SDK 26). Two Gradle modules:

- `core/`: pure Kotlin, no Android imports. The SQLDelight schemas, the repositories over the
  content pack and the user database, FSRS scheduling, and the widget and reminder logic.
- `androidApp/`: the Compose UI, the widget and notification, pack installation, photo text
  recognition, and the Android SQLite drivers.

## Build

Needs JDK 17 and an Android SDK (`ANDROID_HOME`). The app bundles `core.db`, `ids.db` and
`hsk-levels.json`, which the [pipeline](../pipeline/README.md) builds and git ignores. Copy them
in before building an APK you mean to run:

```bash
cp ../pipeline/data/build/{core.db,ids.db,hsk-levels.json} androidApp/src/main/assets/
./gradlew :core:test
./gradlew :androidApp:assembleDebug
```

The APK lands in `androidApp/build/outputs/apk/debug/`. `HanziRepositoryTest` reads the pack
straight from `../pipeline/data/build/` and is skipped when it isn't there; every other test runs
on in-memory databases.

## Design notes

- **Two packs, two drivers.** `ids.db` holds the GPL cjkvi-ids rows and stays its own file.
  ATTACH is avoided because Android and JDBC both pool connections, and an ATTACH applies to
  one connection only. Anything that needs both files is merged in Kotlin.
- **The pack is never migrated.** It ships at `PRAGMA user_version = 1`, matching the SQLDelight
  schema version, so Android opens it without firing `onCreate` or `onUpgrade`. A new pack
  replaces the old file. The user database is separate and does migrate.
- **SQLite comes from requery.** Search uses FTS5, which Android's own SQLite is built without on
  many devices.
- **Audio is the device's Mandarin voice.** Only the primary reading of a 多音字 gets a speaker,
  because an engine reads a bare character with its commonest pronunciation. A device without a
  Mandarin voice shows no speakers.
