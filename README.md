# MoodPlayer (Phase 1)

Offline Android music player controlled by Persian voice commands. Phase 1 of a mood-based AI music assistant.
User guide (Persian): [README.fa.md](README.fa.md). Licenses: [THIRD_PARTY.md](THIRD_PARTY.md).

## Developer notes

- **No local build environment is assumed.** Everything builds on GitHub Actions (`.github/workflows/build-apk.yml`):
  `gradle assembleDebug testDebugUnitTest lintDebug` with Gradle 8.9 (no wrapper), AGP 8.7.3, Kotlin 2.0.21, JDK 17.
  The APK is uploaded as `moodplayer-debug-<shortsha>`; the job summary shows its size.
- **Signing:** `debug.keystore` (alias `androiddebugkey`, passwords `android`) is committed on purpose so every CI build has
  the same signature and installs over the previous one. It is a public debug key, never use it for release.
- **versionCode** = `GITHUB_RUN_NUMBER`, so it increases monotonically. `BuildConfig.GIT_SHA` is the head commit.
- **Vosk model:** `vosk-model-small-fa-0.42` is downloaded by CI (cached with `actions/cache`) into
  `app/src/main/assets/model-fa/` plus a `uuid` marker used by `StorageService.unpack`. It is git-ignored.
  To run the vocabulary test locally, put the unzipped model there.
- **Vocabulary check:** this model has **no `graph/words.txt`**; the vocabulary is the output symbol table inside
  `graph/Gr.fst`. `VocabularyModelTest` parses the OpenFST header and fails if any word in `CommandVocabulary.kt` is
  missing (CI sets `REQUIRE_VOSK_MODEL=1`, so a missing model fails instead of skipping).
- **ABIs:** only `arm64-v8a` and `armeabi-v7a` are packaged (Vosk native libs) to keep the APK smaller.

## Layout

```
app/src/main/java/com/example/moodplayer/
  MoodPlayerApp.kt      Application + AppGraph (manual DI)
  data/                 Track, TrackRepository (MediaStore), SettingsRepository (DataStore), QueueSource
  playback/             PlaybackService (MediaSessionService), PlayerConnection (MediaController), PlayerCommandExecutor
  voice/                VoiceEngine, VoskVoiceEngine, VoiceController, CommandParser, CommandVocabulary,
                        PersianNormalizer, WakeWordService (microphone FGS)
  ui/                   Compose screens + MainViewModel
  diag/                 AppLog (ring buffer), CrashHandler
```

Phase 2 hook: `QueueSource.buildQueue(QueueRequest)`; today only `AllSongsQueueSource` exists.
