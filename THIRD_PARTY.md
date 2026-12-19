# Third-party components

All runtime dependencies are Apache-2.0 (or compatible permissive) licensed. No GPL code is used or copied.
Versions are pinned in `gradle/libs.versions.toml`.

| Component | Version | License | Use |
|---|---|---|---|
| AndroidX Core KTX (`androidx.core:core-ktx`) | 1.15.0 | Apache-2.0 | Android helpers |
| AndroidX Activity Compose | 1.9.3 | Apache-2.0 | Compose host activity, permission launchers |
| AndroidX Lifecycle (viewmodel-compose, runtime-compose) | 2.8.7 | Apache-2.0 | ViewModel, lifecycle-aware state |
| Jetpack Compose BOM (ui, material3, material-icons-core) | 2024.12.01 | Apache-2.0 | UI |
| AndroidX Media3 (exoplayer, session) | 1.5.1 | Apache-2.0 | Playback, MediaSession, notification |
| AndroidX DataStore Preferences | 1.1.1 | Apache-2.0 | Settings persistence |
| Kotlin stdlib / kotlinx-coroutines (transitive) | 2.0.21 / via AndroidX | Apache-2.0 | Language runtime |
| Guava (transitive, via Media3) | via Media3 | Apache-2.0 | `ListenableFuture` |
| Vosk Android (`com.alphacephei:vosk-android`) | 0.3.47 | Apache-2.0 | Offline speech recognition |
| JNA (`net.java.dev.jna:jna`, transitive via Vosk) | 5.13.0 | Apache-2.0 (dual LGPL-2.1/Apache-2.0; used under Apache-2.0) | Native bridge for Vosk |
| Vosk model `vosk-model-small-fa-0.42` | 0.42 | Apache-2.0 | Persian acoustic/language model, downloaded by CI into the APK (not in git) |
| Material Design icons (path data in `ui/AppIcons.kt`) | — | Apache-2.0 | Pause / skip / shuffle / repeat / mic / note icons |

Test-only:

| Component | Version | License |
|---|---|---|
| JUnit 4 | 4.13.2 | EPL-1.0 |

Build-only (not shipped): Android Gradle Plugin 8.7.3, Kotlin Gradle plugin + Compose compiler plugin 2.0.21, Gradle 8.9 (all Apache-2.0).

Design references followed (no code copied): Media3 documentation and demo app, Google's Universal Android Music Player (UAMP), Vosk Android demo, all Apache-2.0.
