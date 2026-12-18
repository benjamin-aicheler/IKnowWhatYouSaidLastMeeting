# AGENTS.md

## Project Overview

**Last Meeting** is a local-first, bring-your-own-key (BYOK) Android application that records meeting audio, transcribes it, and generates structured meeting protocols via OpenAI or any OpenAI-compatible API endpoint, with local PDF/audio export and sharing. All recordings and generated artifacts stay in private on-device storage unless the user explicitly triggers AI processing, exports, or shares them.

- **Purpose:** Reliable background audio recording and privacy-preserving, on-demand AI transcription and protocol generation without a vendor cloud backend.
- **Primary users / consumers:** Individual and professional Android users supplying their own OpenAI-compatible API keys (cloud or self-hosted).
- **Status:** Implemented `v1.0` baseline (pre-public release; licensed under `AGPL-3.0-or-later`).
- **Owner / team:** Benjamin Aicheler (`@benjamin-aicheler`).

## Tech Stack

| Area | Technology | Version |
|---|---|---|
| Language | Kotlin (JVM target `17`; Gradle daemon JDK `21`) | `2.4.21` |
| Framework | Android SDK (`minSdk 26`, `targetSdk 36`, `compileSdk 37.2`), Jetpack Compose (`BOM`), Material 3, Navigation Compose | `BOM 2026.11.01`, `Nav 2.10.2` |
| Database / storage | Room SQLite (schema `v5`, KSP `2.3.14`), Jetpack DataStore Preferences, app-private `.m4a` files | `Room 2.8.5`, `DataStore 1.3.0` |
| Networking & JSON | OkHttp + `kotlinx-serialization-json` | `5.5.1`, `1.13.0` |
| Background work | Android `ForegroundService` (`microphone`) + AndroidX `WorkManager` (`dataSync`) | `WorkManager 2.12.0` |
| Package / build manager | Gradle Wrapper + Android Gradle Plugin (`gradle/libs.versions.toml`) + Dependabot | `Gradle 9.9.2`, `AGP 9.5.3` |
| Testing | JUnit 4, Robolectric, `androidx.work:work-testing`, Espresso, Compose UI Test JUnit4 | `JUnit 4.13.2`, `Robolectric 4.18.1` |
| CI/CD | GitHub Actions (`.github/workflows/android-ci.yml`) | `ubuntu-latest`, Temurin JDK `21` |
| Hosting / runtime | On-device Android `8.0+` client only (zero server backend) | Android `8.0–16+` |

## Setup & Commands

```bash
# Default local verification gate (assembleDebug + compileDebugAndroidTestKotlin + unit tests + lint)
./scripts/build-local.sh

# Full CI quality gate (includes R8-minified release build)
./gradlew assembleDebug assembleRelease :app:compileDebugAndroidTestKotlin testDebugUnitTest lintDebug --continue

# Install debug APK onto a connected device or running emulator
./gradlew installDebug

# Run all JVM / Robolectric unit tests
./gradlew testDebugUnitTest

# Run a single unit test class or method
./gradlew testDebugUnitTest --tests "io.github.benjamin_aicheler.lastmeeting.OpenAiApiClientTest"
./gradlew testDebugUnitTest --tests "io.github.benjamin_aicheler.lastmeeting.OpenAiApiClientTest.<testMethod>"

# Run instrumented Android / Compose UI tests (requires connected device or emulator)
./gradlew connectedDebugAndroidTest

# Lint check (generates app/build/reports/lint-results-debug.html)
./gradlew lintDebug

# Type-check / compile all Kotlin source sets without packaging
./gradlew :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :app:compileDebugAndroidTestKotlin

# Build debug and release APKs
./gradlew assembleDebug assembleRelease
```

**Prerequisites:**
- **JDK 21** on `PATH` (enforced by `gradle/gradle-daemon-jvm.properties`; set `JAVA_HOME` only if multiple JDKs are installed).
- **Android SDK** via `ANDROID_HOME` or `sdk.dir` in an untracked `local.properties` (keep the SDK outside `/tmp` and `build/` so it survives `./gradlew clean`).
- **Gradle cache** in `~/.gradle` (`GRADLE_USER_HOME`); machine-specific overrides (`ANDROID_HOME`, `GRADLE_USER_HOME`) can live in an optional, git-ignored `.build.env` at the repo root (auto-sourced by `./scripts/build-local.sh`).
- Prefer incremental builds; run `clean` only when warranted, and run the single failing Gradle task alone when troubleshooting.

## Project Structure

```text
/
├── app/
│   ├── schemas/                         # Exported Room JSON schemas (1.json–5.json); committed & tested
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml      # Permissions, backup exclusions, services, FileProvider
│       │   ├── java/io/github/benjamin_aicheler/lastmeeting/
│       │   │   ├── LastMeetingApp.kt    # Manual DI composition root & startup reconciliation
│       │   │   ├── MainActivity.kt      # Entry activity & lifecycle-guarded Compose NavHost
│       │   │   ├── data/                # Room DB/DAO/Entity, DataStore SettingsRepository, OpenAiApiClient
│       │   │   ├── repository/          # MeetingRepository & RecordingRegistry (domain consistency boundary)
│       │   │   ├── service/             # RecordingService (foreground mic capture) & AudioRecorder
│       │   │   ├── ui/                  # Compose screens, ViewModels, AudioPlaybackController, theme
│       │   │   ├── util/                # AudioSegmenter, PdfExporter, DownloadsExporter, ShareUtil
│       │   │   └── worker/              # AiProcessingWorker, AiRetryPolicy, AiTaskErrorCode
│       │   └── res/                     # values/ (EN), values-de/ (DE), xml/ (backup & FileProvider rules)
│       ├── test/                        # Hermetic JVM & Robolectric unit tests
│       └── androidTest/                 # Instrumented Compose UI, a11y, PDF layout, and media muxer tests
├── gradle/                              # Version catalog (libs.versions.toml) & daemon JVM config
└── scripts/build-local.sh               # Local Gradle wrapper helper sourcing optional .build.env
```

For architecture details see [ARCHITECTURE.md](./ARCHITECTURE.md).

## Code Conventions

- **Naming & localization:** Group code by architectural package (`ui`, `repository`, `service`, `worker`, `data`, `util`). Never hardcode user-facing strings—update both English (`app/src/main/res/values/strings.xml`) and German (`app/src/main/res/values-de/strings.xml`) in the same change.
- **Error handling & coroutines:** Return `kotlin.Result<T>` across `OpenAiApiClient`, `MeetingRepository`, `AudioSegmenter`, and `PdfExporter`. Always rethrow `CancellationException` before catching `Exception`. Keep network retries exclusively in `AiRetryPolicy` / `WorkManager` (HTTP `429`, `5xx`, `IOException`; max 3 runs with 30 s / 60 s exponential backoff)—never add a second retry loop in `OkHttpClient`.
- **Logging:** Use `android.util.Log` for lifecycle/recovery diagnostics only. Never log API keys, `Authorization` headers, audio bytes, transcripts, or protocols; strip control characters and bound error strings (`OpenAiApiClient.MAX_API_ERROR_MESSAGE_CHARS`, `MeetingRepository.MAX_PERSISTED_ERROR_CHARS`).
- **Testing expectations:** Every bug fix or behavioral change requires unit tests (`app/src/test/`) or instrumentation tests (`app/src/androidTest/`). Room schema edits require an explicit `Migration`, exported schema JSON in `app/schemas/`, and migration tests (`MeetingGenerationPersistenceTest`).
- **Comments & docs:** Comment non-obvious *why* invariants (concurrency, crash recovery, Android SDK version quirks), not *what* the code does. Update `SPEC.md` and `ARCHITECTURE.md` whenever requirements or runtime flows change.
- **License headers:** Start every new Kotlin source file with `// SPDX-FileCopyrightText: 2026 Benjamin Aicheler` and `// SPDX-License-Identifier: AGPL-3.0-or-later`, followed by a blank line.
- **Patterns to follow:** Manual DI via `LastMeetingApp` with injectable interfaces (`AudioRecorder`, `AudioSegmenter`, `SettingsStore`, `MeetingSessionStore`) for hermetic tests; lifecycle-guarded navigation (`MainActivity.kt`); generation-guarded SQL updates (`MeetingDao.kt`) paired with `providerConfigRevision` checks (`MeetingRepository.kt`).
- **Patterns to avoid:** Never put plaintext API key drafts in `SavedStateHandle` or `rememberSaveable` (keep in `SettingsViewModel.apiKeyState`); never load full `.m4a` files into heap memory (stream Base64 in 3-byte-aligned chunks or use `MultipartBody`); never block `RecordingService` stop/release or foreground notification teardown on Room database I/O.

## Workflow

- **Before starting:** Read [SPEC.md](./SPEC.md) and [ARCHITECTURE.md](./ARCHITECTURE.md). For non-trivial features, draft [PLAN.md](./PLAN.md), wait for user approval (`Status: Approved`), and track work in [TODO.md](./TODO.md). For behavior-preserving refactors, strictly follow [REFACTOR_RULES.md](./REFACTOR_RULES.md).
- **Branching:** Sync `main` first (`git checkout main && git pull origin main`), then create an isolated branch: `ai/feature/issue-<number>-<description>` or `ai/feature/<description>`.
- **Commits:** Follow Conventional Commits (`feat:`, `fix:`, `docs:`, `refactor:`, `test:`, `build:`, `chore:`). Keep commits small, atomic, and focused.
- **Before committing / pushing:** Run the full CI quality gate (`./gradlew assembleDebug assembleRelease :app:compileDebugAndroidTestKotlin testDebugUnitTest lintDebug`) and confirm everything passes.
- **Pull requests:** Push with `git push -u origin <branch-name>` and open a PR via `gh pr create`. Before merging or starting the next task, fold `[Planned]` deltas into `SPEC.md`/`ARCHITECTURE.md` and reset `PLAN.md` and `TODO.md` to their clean templates.
- **Code reviews:** Follow [CODEREVIEWTEMPLATE.md](./CODEREVIEWTEMPLATE.md), save reports to `reviews/YYYY-MM-DD_HH-MM-SS_review.md`, and wait for user approval before applying High or Medium fixes unless instructed otherwise.
- **Change size:** Keep changes small and focused. No unrequested drive-by refactorings.

## Boundaries

### ✅ Always
- Keep English (`values/strings.xml`) and German (`values-de/strings.xml`) string resources in sync.
- Preserve crash-safe recording invariants: insert `MeetingEntity` with `endTime = 0` on start, pin live sessions in `RecordingRegistry`, detach stop DB persistence on `applicationScope`, and keep `reconcileRecordings()` idempotent without ever deleting `.m4a` files.
- Guard AI task writes and cancellations with `transcriptGeneration`, `protocolGeneration`, and `providerConfigRevision`, and require user confirmation before replacing an existing transcript.
- Keep `OPEN_SOURCE_NOTICES` (`ui/about/OpenSourceNotices.kt`) and its bundled `res/raw/license_*.txt` texts in sync with the release runtime classpath whenever dependencies change, and keep `res/raw/license_agpl_3_0.txt` identical to `LICENSE` (`OpenSourceNoticesTest`).
- Preserve atomic Downloads export semantics (`IS_PENDING=1` until stream close on API 29+; unique file reservation and incomplete-file cleanup on API 26–28).

### ⚠️ Ask first
- Adding or replacing dependencies in `gradle/libs.versions.toml` or `app/build.gradle.kts`.
- Changing the Room database schema (`MeetingEntity`), migrations, or DataStore preference keys.
- Modifying Android permissions, backup/data-extraction XML rules, `minSdk`/`targetSdk`, or `.github/workflows/android-ci.yml`.

### 🚫 Never
- Commit secrets, API keys, `.build.env`, `local.properties`, or personal recordings/transcripts.
- Push directly to `main` or weaken/delete assertions to make a failing test pass.
- Modify `CLAUDE.md` (write project rules and conventions to `AGENTS.md` instead).
- Edit historical Room schema files (`app/schemas/.../1.json`–`5.json`) retroactively or edit generated files under `build/`.
- Clear `audioFilePath` in `deleteRecording()` or delete a `MeetingEntity` row in `deleteMeeting()` when deleting its `.m4a` file failed (would leave an unreachable orphan file on disk).
- Introduce telemetry, analytics, crash-reporting SDKs, or automatic background network uploads.

## Security & Data Protection

- **Local-first PII handling:** Voice recordings (`filesDir/recordings/`), transcripts/protocols (`last_meeting_db`), and settings (`last_meeting_settings`) stay in app-private storage and are transmitted only when the user explicitly triggers an AI job, export, or share.
- **Backup & device-transfer lockdown:** `android:allowBackup="false"`, `res/xml/data_extraction_rules.xml` (Android 12+), and `res/xml/backup_rules.xml` (Android ≤ 11) must each retain all nine storage domain exclusions (`root`, `file`, `database`, `sharedpref`, `external`, `device_root`, `device_file`, `device_database`, `device_sharedpref`), verified by `BackupPolicyTest`.
- **Credential handling:** The user's API key is intentionally stored unencrypted in app-private DataStore (AndroidKeyStore was rejected due to key-loss risk and lack of Robolectric support in CI). Validate keys to printable ASCII (`0x21..0x7E`) with fixed error messages so raw keys never leak, and reject Base URLs containing credentials, query parameters, or fragments.

## Known Pitfalls

- **`root` backup exclusion alone does not protect files or Room DB:** Android traverses `file`, `database`, `sharedpref`, and `device_*` domains independently; removing any of the nine exclusions leaks private data and fails `BackupPolicyTest`.
- **`/audio/transcriptions` vs. `/chat/completions` prompt behavior:** Multipart `/v1/audio/transcriptions` treats `prompt` as prior text/vocabulary hints rather than instructions—omit the built-in instruction prompt on multipart requests unless the user entered custom prompt text (`ApiSettings.resolveTranscriptionPrompt`).
- **Protocol generation is strictly text-only:** Never re-upload the `.m4a` recording for protocol generation; send only `protocolPrompt` + stored `transcript` text to `/v1/chat/completions`.
- **Keep temporary files out of `filesDir/recordings/`:** Any `.m4a` placed in `filesDir/recordings/` without a DB row will be adopted as a damaged meeting by `reconcileRecordings()`. Always write temporary `> 25 MB` audio segments to `cacheDir/audio_segments/` and shared PDFs to unique temp files in `cacheDir/shared_pdfs/` (so earlier Sharesheet URI grants keep their content).
- **Android 12–15+ foreground worker restrictions:** `AiProcessingWorker.setForeground()` (`dataSync`) can be refused when started from the background; always catch and downgrade gracefully to regular `CONNECTED` `WorkManager` work instead of failing the job.
- **R8 minification on `@Serializable` DTOs:** `release` enables R8 shrinking; keep API serialization classes under `io.github.benjamin_aicheler.lastmeeting.data.api` (matched by `app/proguard-rules.pro`) and verify with `./gradlew assembleRelease`.

## Further Documentation

- [ARCHITECTURE.md](./ARCHITECTURE.md) – system design, components, data model, and runtime flows
- [SPEC.md](./SPEC.md) – product requirements, acceptance criteria, and decision log
- [PLAN.md](./PLAN.md) – single-task implementation plan template
- [TODO.md](./TODO.md) – active working task list
- [REFACTOR_RULES.md](./REFACTOR_RULES.md) – strict behavior-preserving refactoring ruleset
- [CODEREVIEWTEMPLATE.md](./CODEREVIEWTEMPLATE.md) – code review checklist, deliberate choices, and report template
- [README.md](./README.md) – user-facing overview and quickstart
