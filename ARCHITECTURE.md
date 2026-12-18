# Architecture

**Last updated:** 2026-12-10
**Maintainer(s):** Benjamin Aicheler (`@benjamin-aicheler`)

## 1. Context

- **Business purpose:** **Last Meeting** is a local-first, bring-your-own-key (BYOK) Android application that records meeting audio, transcribes speech to text, and generates structured meeting protocols (summaries, decisions, and action items) through any user-configured OpenAI-compatible API endpoint, with local PDF/audio export and sharing.
- **Users / actors:**
  - **App User (Meeting Organizer / Participant):** Records meetings on their Android device, reviews and titles recordings, triggers AI transcription and protocol generation on demand, and exports or shares artifacts. Intended for individual or professional self-service use without a vendor-operated cloud account.
  - **Meeting Participants:** Individuals whose speech is captured during a recording; the app user is responsible for informing participants and obtaining legal recording consent beforehand.
- **External systems:**
  - **OpenAI or OpenAI-Compatible AI Provider** (e.g., OpenAI, OpenRouter, Google Gemini, Groq, LiteLLM, self-hosted faster-whisper): Processes audio transcription requests, text-based protocol completions, and model-list connectivity checks using the user's own API credentials.
  - **Android Platform & External Target Apps:** System microphone and foreground service manager, `WorkManager` background job scheduler, public device storage (`Downloads/LastMeeting` via `MediaStore`), and third-party apps receiving shared files/text via the Android Sharesheet (`FileProvider`).

```mermaid
flowchart LR
    User["App User"] --> App["Last Meeting (Android App)"]
    Participants["Meeting Participants (Audio)"] -.->|"Microphone"| App
    App -->|"HTTPS: Audio & Text Prompts"| AI["OpenAI-Compatible API Provider"]
    App -->|"PDF & M4A Exports"| Downloads["Device Public Downloads"]
    App -->|"Sharesheet (FileProvider / Text)"| ExtApps["External Apps (Mail, Chat, Drive)"]
```

## 2. Quality Goals & Constraints

| Priority | Quality goal | Description / target |
|---|---|---|
| 1 | **Recording reliability & crash safety** | Audio capture must run uninterrupted when the screen turns off or the app is minimized (`ForegroundService` with `microphone` type). No recording file may be orphaned on crash or process death: meeting rows are created on start and reconciled idempotently on app launch. |
| 2 | **Local-first privacy & explicit data control** | Zero automatic cloud sync, vendor backend, or telemetry. Audio, transcripts, and protocols remain in app-private storage unless the user explicitly invokes AI processing, export, or sharing. All app storage domains are excluded from cloud backup and device-to-device transfer. |
| 3 | **Background AI resilience & state consistency** | Long uploads and LLM completions survive screen-off and transient failures (`WorkManager` + foreground promotion + bounded exponential backoff for HTTP 429/5xx/IO errors), while monotonic generation counters prevent stale or cancelled jobs from overwriting newer state. |
| 4 | **Provider portability (OpenAI-compatible BYOK)** | Supports both Whisper-style multipart `/audio/transcriptions` and multimodal `/chat/completions` (`input_audio`) endpoints via automatic host detection or explicit user override, with customizable models and prompts. |
| 5 | **UI responsiveness & accessibility** | Non-blocking main thread and fast recorder teardown (decoupled from database persistence), Material 3 edge-to-edge UI with List and Calendar views, and screen-reader accessibility semantics. |

**Constraints:**

- **Target platform:** Android 8.0+ (`minSdk = 26`, `targetSdk = 36`, `compileSdk = 37.2`), single-module native Kotlin + Jetpack Compose application.
- **Build toolchain:** JDK 21 is required to run the Gradle daemon (`JavaVersion.VERSION_17` bytecode target).
- **Provider upload limit (25 MB):** OpenAI-compatible transcription endpoints enforce a 25 MB per-request limit. Audio is recorded at 32 kbps / 16 kHz mono AAC (~14.4 MB/hour), and recordings exceeding 25 MB must be split locally into sample-aligned `.m4a` segments prior to upload.
- **Android background execution rules:** Android 12–15+ restrict background foreground-service starts and `dataSync` worker foreground promotion; `RecordingService` requires active `RECORD_AUDIO` permission, and `AiProcessingWorker` degrades gracefully to standard `CONNECTED` `WorkManager` execution when foreground promotion is denied.
- **Legal & regulatory:** Recording conversations requires participant consent under applicable wiretapping/privacy laws (e.g., GDPR / national two-party consent laws); the app displays a mandatory one-time consent and data-upload notice on first launch. No domain-specific compliance regime (such as HIPAA or enterprise MDM) is targeted.
- **Licensing:** Distributed under the **GNU Affero General Public License v3.0 or later (`AGPL-3.0-or-later`)**; every Kotlin source carries an SPDX header. Third-party runtime dependencies are Apache-2.0 or BSD-3-Clause, and their license texts ship in the APK and are shown on the in-app Licenses screen.
- **Zero backend budget:** Pure client-side architecture with no first-party server infrastructure; users supply and fund their own AI provider API keys.

## 3. Building Blocks / Components

```mermaid
flowchart TB
    subgraph UI["UI & Presentation Layer (Compose + MVVM)"]
        Nav["MainActivity & NavHost"]
        Screens["MainScreen / MeetingDetailsScreen / SettingsScreen / LicensesScreen"]
        VMs["MainViewModel / MeetingDetailsViewModel / SettingsViewModel"]
        Player["AudioPlaybackController"]
    end

    subgraph BG["Background Execution Layer"]
        RecService["RecordingService (ForegroundService: microphone)"]
        AiWorker["AiProcessingWorker & AiRetryPolicy (WorkManager)"]
    end

    subgraph Domain["Coordination Layer"]
        Repo["MeetingRepository"]
        Registry["RecordingRegistry"]
    end

    subgraph Data["Data & Integration Layer"]
        RoomDB[("MeetingDatabase / MeetingDao (Room SQLite)")]
        DataStore[("SettingsRepository (Preferences DataStore)")]
        ApiClient["OpenAiApiClient (OkHttp + kotlinx.serialization)"]
    end

    subgraph Utils["Media & Export Utilities"]
        Recorder["AndroidAudioRecorder (MediaRecorder)"]
        Segmenter["AndroidAudioSegmenter (MediaExtractor / MediaMuxer)"]
        Exporter["PdfExporter & DownloadsExporter (PdfDocument / MediaStore)"]
        Sharer["ShareUtil (FileProvider)"]
    end

    Nav --> Screens
    Screens --> VMs
    VMs --> Player
    VMs -->|"Bind & Intents"| RecService
    VMs -->|"Enqueue / Observe Work"| AiWorker
    VMs --> Repo
    VMs --> DataStore
    VMs --> ApiClient
    VMs --> Sharer

    RecService --> Recorder
    RecService --> Repo
    AiWorker --> Repo

    Repo --> Registry
    Repo --> RoomDB
    Repo --> DataStore
    Repo --> ApiClient
    Repo --> Segmenter
    Repo --> Exporter
```

| Component | Location in repo | Responsibility | Depends on |
|---|---|---|---|
| **Application & DI Root** | `app/src/main/java/.../LastMeetingApp.kt` | Manual composition root holding `applicationScope`, `MeetingDatabase`, `SettingsRepository`, `OpenAiApiClient`, and `MeetingRepository`; runs startup cache pruning and recording reconciliation. | `data/*`, `repository/*`, `util/*` |
| **Navigation & Compose UI** | `MainActivity.kt`, `ui/main/`, `ui/details/`, `ui/settings/`, `ui/about/`, `ui/components/`, `ui/theme/` | Renders Material 3 screens (List/Calendar main view, meeting details & player, API settings with About section, licenses) with lifecycle-guarded Compose navigation. | ViewModels, `ShareUtil` |
| **Legal & License Notices** | `ui/about/OpenSourceNotices.kt`, `ui/about/LicensesScreen.kt`, `ui/about/ExternalLink.kt`, `res/raw/license_*.txt` | Hand-maintained list of the app and all release-runtime third-party components with full license texts bundled as raw resources (AGPL copy verified against `LICENSE` by `OpenSourceNoticesTest`); opens the source-code URL via a user-initiated `ACTION_VIEW` intent. | Android resources |
| **ViewModels & UI Helpers** | `ui/main/MainViewModel.kt`, `ui/details/MeetingDetailsViewModel.kt`, `ui/details/AudioPlaybackController.kt`, `ui/details/WorkRunTracker.kt`, `ui/settings/SettingsViewModel.kt` | Exposes reactive `StateFlow`/`SharedFlow` state, binds to `RecordingService`, enqueues/tracks `WorkManager` jobs, manages local audio playback, and validates draft settings. | `MeetingRepository`, `SettingsRepository`, `OpenAiApiClient`, `RecordingService`, `WorkManager` |
| **Meeting Repository & Registry** | `repository/MeetingRepository.kt`, `repository/RecordingRegistry.kt`, `repository/AiGenerationOutcome.kt` | Coordinates meeting lifecycle, startup crash reconciliation, AI transcription/protocol orchestration, generation-guarded state transitions, deletions, and exports. | `MeetingDao`, `SettingsProvider`, `OpenAiApiClient`, `AudioSegmenter`, `PdfExporter`, `AiProcessingWorker` |
| **Audio Recording Service** | `service/RecordingService.kt`, `service/AudioRecorder.kt` | Captures `.m4a` audio in a `microphone` foreground service, manages notifications and elapsed timer, and decouples recorder teardown from detached DB persistence. | `AudioRecorder`, `MeetingRepository` (via `MeetingSessionStore`) |
| **Background AI Worker** | `worker/AiProcessingWorker.kt`, `worker/AiRetryPolicy.kt`, `worker/AiTaskErrorCode.kt` | Executes long-running transcription and protocol jobs under `WorkManager` (`CONNECTED` network constraint, optional `dataSync` foreground promotion, retry classification, completion notifications). | `MeetingRepository`, `LastMeetingApp` |
| **Room Persistence** | `data/db/MeetingDatabase.kt`, `data/db/MeetingDao.kt`, `data/db/MeetingEntity.kt`, `app/schemas/` | Stores meeting metadata, nullable audio path, transcripts, protocols, error messages, and generation counters in SQLite (schema v5 with explicit migrations `1→5`). | AndroidX Room |
| **Preferences Store** | `data/preferences/SettingsRepository.kt` | Persists API endpoint URL, API key, transcription routing mode, model names, custom prompt overrides, `providerConfigRevision`, and consent acknowledgment. | Jetpack DataStore Preferences |
| **AI HTTP Client** | `data/api/OpenAiApiClient.kt` | Executes cancellable OkHttp calls to `/audio/transcriptions`, `/chat/completions` (streaming Base64 audio or text JSON), and `/models`, enforcing URL/key validation and the 25 MB upload guard. | OkHttp 5, `kotlinx.serialization` |
| **Media & Export Utilities** | `util/AudioSegmenter.kt`, `util/PdfExporter.kt`, `util/DownloadsExporter.kt`, `util/ShareUtil.kt`, `util/ExportFileNames.kt`, `util/DateTimeFormatters.kt` | Splits `> 25 MB` M4A files without re-encoding, renders paginated PDFs, writes atomically to `Downloads/LastMeeting`, and launches `FileProvider` Sharesheet intents. | Android Media, Graphics/PDF, `MediaStore`, `FileProvider` |

### Layering & dependency rules

- **Manual composition root:** Dependencies are wired explicitly in `LastMeetingApp` (and `ViewModelProvider.Factory` where arguments are required) without reflection or code-generated DI containers.
- **Unidirectional UI data flow:** Compose screens render `StateFlow` state and send user intents to ViewModels; UI components must not call Room DAOs, DataStore, `MediaRecorder`, or `OkHttpClient` directly.
- **Repository as consistency boundary:** All reads/writes linking `MeetingDatabase`, `filesDir/recordings/`, and `WorkManager` cancellation pass through `MeetingRepository` so file-and-row invariants and generation counters stay atomic.
- **Lifecycle-independent background work:** `RecordingService` and `AiProcessingWorker` never hold references to Activities or Compose state; UI synchronization happens reactively via Room `Flow`s, `WorkManager` `WorkInfo` flows, and bound service `StateFlow`s.
- **Testability seams:** Platform and external boundaries (`AudioRecorder`, `AudioSegmenter`, `SettingsStore`, `MeetingSessionStore`, `OkHttpClient`) are injectable via internal constructors or properties so JVM/Robolectric and instrumented tests run hermetically without live network calls.

## 4. Data

- **Main entities:**
  - **`MeetingEntity` (Room table `meetings`, schema v5):** `id` (PK), `title`, `startTime`, `endTime` (`0` while recording is still running), `audioFilePath` (nullable `String?` so recordings can be deleted while retaining transcript/protocol), `transcript` (nullable), `protocol` (nullable), `createdAt`, `transcriptGeneration` / `protocolGeneration` (monotonic invalidation counters), `isDamaged` (flags interrupted or recovered recordings; cleared if the recording is deleted), and `transcriptError` / `protocolError` (bounded last failure messages).
  - **`ApiSettings` (DataStore `last_meeting_settings`):** `baseUrl`, `apiKey`, `transcriptionMode` (`AUTO`, `AUDIO_TRANSCRIPTIONS`, `CHAT_COMPLETIONS`), `transcriptionModel`, `protocolModel`, `transcriptionPrompt`, `protocolPrompt`, `providerConfigRevision` (monotonic counter incremented when provider settings change), plus `consentNoticeAcknowledged`.
- **Storage:**
  - **Structured data:** Room SQLite database (`last_meeting_db`) in app-private database storage; exported JSON schemas (`1.json`–`5.json`) verify migrations in tests.
  - **Audio recordings:** App-private internal storage at `context.filesDir/recordings/meeting_YYYYMMDD_HHMMSS.m4a` (MPEG-4 container, AAC-LC, 32 kbps, 16 kHz mono).
  - **Configuration:** Jetpack Preferences DataStore (`last_meeting_settings.preferences_pb`) in app-private files storage.
  - **Temporary caches:** `cacheDir/audio_segments/` (ephemeral `< 25 MB` M4A segments created during oversized transcription, deleted in `finally` and swept on startup) and `cacheDir/shared_pdfs/` (unique PDF files backing `FileProvider` Sharesheet grants, retained for 24 hours and pruned on startup).
  - **Public exports:** `Downloads/LastMeeting/` written via `MediaStore` (`IS_PENDING=1` until closed on API 29+) or atomically reserved unique files (API 26–28).
- **Data ownership:**
  - `MeetingRepository` owns the lifecycle consistency between `MeetingDatabase` and `filesDir/recordings/`: active sessions are pinned in `RecordingRegistry`, `reconcileRecordings()` closes interrupted rows or adopts orphan `.m4a` files on startup without ever deleting user audio, `deleteMeeting()` removes the database row only after confirming any `.m4a` file is deleted or absent, and `deleteRecording()` / `deleteTranscript()` / `deleteProtocol()` execute atomic Room transactions that retain the meeting while at least one of recording, transcript, or protocol remains and delete the meeting row (and cancel all AI jobs) once none remain.
  - `SettingsRepository` is the single source of truth for provider settings and consent state.
- **Personal data (PII):**
  - **Where stored:** Meeting voice recordings (potentially sensitive/biometric personal data), titles, transcripts, and protocols are stored locally in app-private storage (`filesDir` and `last_meeting_db`), and in `Downloads/LastMeeting/` only when explicitly exported. The user's API key is stored unencrypted in app-private DataStore and kept only in `SettingsViewModel` memory (`TextFieldState`, excluded from `SavedStateHandle`) while editing.
  - **How protected:** Protected by the Android UID sandbox at rest. Cloud backup and device-to-device transfer are disabled (`android:allowBackup="false"`, `res/xml/data_extraction_rules.xml`, and `res/xml/backup_rules.xml` excluding all nine storage domains). Network transmission occurs only over user-triggered requests to the configured API endpoint (HTTPS by default; plain HTTP triggers an explicit UI warning).
  - **Retention:** Stored locally until explicitly deleted by the user (individual recording, transcript, or protocol deletion—auto-removing the meeting once all three are gone—full meeting deletion, or app uninstall). Temporary audio chunks are deleted immediately after transcription; shared cache PDFs are pruned after 24 hours; data sent to external AI providers is governed by the user's chosen provider's retention policy.

## 5. Key Flows

### Flow 1: Crash-Safe Audio Recording & Stop Finalization

```mermaid
sequenceDiagram
    participant User as App User
    participant VM as MainViewModel
    participant Svc as RecordingService
    participant Rec as AndroidAudioRecorder
    participant Repo as MeetingRepository
    participant DB as Room Database

    User->>VM: Tap Record (after RECORD_AUDIO check)
    VM->>Svc: startForegroundService(ACTION_START_RECORDING)
    Svc->>Svc: startForeground(microphone notification)
    Svc->>Repo: createRecordingFile() and register live path
    Svc->>Rec: configure(m4a), prepare(), start()
    Svc->>Repo: async startMeeting(endTime = 0)
    Repo->>DB: INSERT meetings (endTime = 0, hidden from list)

    User->>Svc: Tap Stop (in app or notification)
    Svc->>Rec: stop() and release()
    Svc->>Svc: Clear stopping state, stopForeground(), stopSelf()
    Svc->>Repo: Detached persistence on applicationScope
    Repo->>DB: UPDATE endTime and isDamaged (with retries)
    Repo->>Repo: Unregister live recording (visible in getAllMeetings)
```

On next app start, `LastMeetingApp.onCreate` runs `MeetingRepository.reconcileRecordings()`, which skips any path currently pinned in `RecordingRegistry`, closes leftover `endTime = 0` rows using the file's `lastModified` timestamp (`isDamaged = true`), deletes unfinished rows whose audio file vanished, and adopts any unreferenced non-empty `.m4a` files in `filesDir/recordings/`.

### Flow 2: Background AI Transcription (with Segmentation & Generation Guard)

```mermaid
sequenceDiagram
    participant User as App User
    participant VM as MeetingDetailsViewModel
    participant WM as AiProcessingWorker
    participant Repo as MeetingRepository
    participant Seg as AndroidAudioSegmenter
    participant API as OpenAiApiClient
    participant DB as Room Database

    User->>VM: Request Transcription (confirm if replacing existing)
    VM->>WM: Enqueue unique work (meetingId, transcriptGeneration, configRevision)
    WM->>WM: Promote to foreground (dataSync, best-effort)
    WM->>Repo: transcribeMeeting(id, generation, configRevision)
    Repo->>DB: Verify transcriptGeneration and Settings configRevision
    Repo->>Seg: segmentIfNeeded(audioFile, 25 MB)
    loop For each M4A segment
        Repo->>DB: Re-check generation and configRevision
        Repo->>API: POST /audio/transcriptions or /chat/completions
        API-->>Repo: Segment transcript text
    end
    Repo->>Seg: cleanup() temporary segment cache
    Repo->>DB: Transaction updateTranscript (if generation matches)
    alt Stored transcript text changed
        DB->>DB: Clear protocol and increment protocolGeneration
        Repo->>WM: Cancel superseded protocol work
    end
    WM-->>VM: WorkInfo SUCCEEDED and completion notification
```

### Flow 3: Text-Only AI Protocol Generation

```mermaid
sequenceDiagram
    participant User as App User
    participant VM as MeetingDetailsViewModel
    participant WM as AiProcessingWorker
    participant Repo as MeetingRepository
    participant API as OpenAiApiClient
    participant DB as Room Database

    User->>VM: Request Protocol (requires existing transcript)
    VM->>WM: Enqueue unique work (meetingId, protocolGeneration, configRevision)
    WM->>Repo: protocolizeMeeting(id, generation, configRevision)
    Repo->>DB: Read meeting and verify protocolGeneration + transcript
    Repo->>API: POST /chat/completions (protocolPrompt + transcript text only)
    API-->>Repo: Generated protocol text
    Repo->>DB: UPDATE protocol WHERE id = :id AND protocolGeneration = :generation
    WM-->>VM: WorkInfo SUCCEEDED and completion notification
```

### Flow 4: Atomic Export & Sharesheet Sharing

```mermaid
sequenceDiagram
    participant User as App User
    participant UI as MeetingDetails Screen and VM
    participant Repo as MeetingRepository
    participant Pdf as PdfExporter and DownloadsExporter
    participant OS as MediaStore and Sharesheet

    alt Download PDF or Audio to Device
        User->>UI: Tap Download (requests WRITE_EXTERNAL_STORAGE on API 26-28)
        UI->>Repo: exportPdf() or exportAudio()
        Repo->>Pdf: Render PdfDocument or stream M4A
        Pdf->>OS: Write to Downloads/LastMeeting (IS_PENDING 1 to 0 on API 29+)
        OS-->>UI: Published path (cleans up incomplete entry on error)
    else Share PDF, Audio, or Plain Text
        User->>UI: Tap Share
        opt Share as PDF
            UI->>Repo: exportPdfToCache() in cacheDir/shared_pdfs/
        end
        UI->>OS: Intent.ACTION_SEND via ShareUtil (FileProvider URI grant)
    end
```

## 6. Interfaces & Integrations

| Interface | Type | Direction | Format / protocol | Docs |
|---|---|---|---|---|
| **Audio Transcriptions API** (`{baseUrl}audio/transcriptions`) | REST / HTTP(S) | Out | `POST` `multipart/form-data` (`file` as `audio/mp4`, `model`, optional custom `prompt`) → JSON `{"text": "..."}`; `Authorization: Bearer` | OpenAI Audio Transcriptions API; `OpenAiApiClient.kt` |
| **Chat Completions API** (`{baseUrl}chat/completions`) | REST / HTTP(S) | Out | `POST` `application/json` (streaming Base64 `input_audio` `m4a` for multimodal transcription, or `system` + `user` text messages for protocol generation) → JSON `choices[0].message.content`; `Authorization: Bearer` | OpenAI Chat Completions API; `OpenAiApiClient.kt` |
| **Models Connectivity Check** (`{baseUrl}models`) | REST / HTTP(S) | Out | `GET` with 15 s end-to-end timeout → JSON `{"data": [{"id": "..."}]}`; `Authorization: Bearer` | OpenAI Models API; `SettingsViewModel.kt` |
| **Public Downloads Storage** | Android `MediaStore` / Filesystem | Out | `application/pdf` and `audio/mp4` written to `Downloads/LastMeeting/` | `DownloadsExporter.kt`, `PdfExporter.kt` |
| **Android Sharesheet** | Android IPC (`Intent.ACTION_SEND`) | Out | Temporary read-granted `content://` URIs via `FileProvider` (`recordings/` and `shared_pdfs/`) or `text/plain` text extras | `AndroidManifest.xml`, `res/xml/file_paths.xml`, `ShareUtil.kt` |
| **Recording Service Control** | Android Service (`Binder` & `Intent`) | Internal / OS → App | `ACTION_START_RECORDING` / `ACTION_STOP_RECORDING` (app UI & notification action) + `LocalBinder` exposing reactive `StateFlow`s | `RecordingService.kt` |

## 7. Deployment & Infrastructure

- **Environments:**
  - **Debug (`debug`):** Local development and CI verification APK (`app-debug.apk`), unminified.
  - **Release (`release`):** Production APK/bundle build type with R8 minification (`isMinifyEnabled = true`) and resource shrinking (`isShrinkResources = true`) configured via `app/proguard-rules.pro`. Because there is no server backend, there are no separate dev/staging/prod cloud environments. No public release has been published yet, and the release signing and distribution channel (e.g., GitHub Releases, F-Droid, or Google Play) is not yet decided.
- **Hosting:** Executes entirely on the user's Android device (Android 8.0+). Source code and CI workflows are hosted on GitHub (`benjamin-aicheler/IKnowWhatYouSaidLastMeeting`).
- **CI/CD pipeline:**
  - **GitHub Actions (`.github/workflows/android-ci.yml`):** Triggered on pushes to `main` and all pull requests (`ubuntu-latest`, Temurin JDK 21). Runs `./gradlew assembleDebug assembleRelease :app:compileDebugAndroidTestKotlin testDebugUnitTest lintDebug --continue` and uploads JUnit reports, Android Lint HTML reports, and `app-debug.apk` as build artifacts.
  - **Dependabot (`.github/dependabot.yml`):** Automated update pull requests for Gradle dependencies and GitHub Actions.
  - **Local build helper (`scripts/build-local.sh`):** Runs the standard local verification gate and sources an optional git-ignored `.build.env` file for machine-specific SDK/Gradle paths.
- **Configuration & secrets management:**
  - **Build-time:** No secrets or API keys are committed to the repository (`local.properties` and `.build.env` are untracked).
  - **Runtime:** End users configure their own API Base URL, API Key, models, and prompts in Settings, persisted locally in app-private DataStore.
- **Monitoring / logging / alerting:**
  - **Diagnostics:** Local Android `Logcat` (`android.util.Log`) only; by design for privacy, no remote crash reporting, analytics, or telemetry SDKs are included.
  - **User notifications:** System notifications surface active recording duration, unexpected recording interruptions, pending database finalizations, ongoing AI background work, and AI completion/failure events, complemented by persisted error banners in `MeetingDetailsScreen`.

## 8. Cross-cutting Concerns

- **Authentication & authorization:**
  - Outbound AI calls authenticate via HTTP `Authorization: Bearer <apiKey>`. Keys are validated to printable ASCII (`0x21..0x7E`) using fixed exception messages so secret substrings are never echoed in logs or UI errors. Base URLs are validated to reject embedded credentials, query parameters, or fragments, and warn on unencrypted `http://`.
  - OS capabilities are gated by runtime permission requests (`RECORD_AUDIO`, `POST_NOTIFICATIONS` on API 33+, `WRITE_EXTERNAL_STORAGE` on API 26–28) and non-exported `FileProvider` URI grants.
- **Error handling:**
  - Explicit `Result<T>` return types across network, repository, segmentation, and export boundaries; `CancellationException` is always rethrown to preserve structured concurrency.
  - Single retry layer: `OkHttpClient` does not multiply application retries; `AiRetryPolicy` retries only transient failures (HTTP `429`, `500..599`, and `IOException`) up to 3 total runs with exponential backoff (30 s / 60 s), while `4xx`, validation, configuration-change, and `> 25 MB` errors fail immediately.
  - Error text from external APIs is stripped of control characters and truncated (300 chars at API boundary, 250 chars in Room).
- **Logging & tracing:**
  - Scoped `android.util.Log` warnings/errors for lifecycle recovery, foreground promotion refusals, and file cleanup failures; neither meeting text nor API keys are logged.
- **Caching:**
  - UI state flows use `stateIn(..., SharingStarted.WhileSubscribed(5000))` to survive brief configuration changes without leaking collectors.
  - Ephemeral disk caches (`cacheDir/audio_segments/` and `cacheDir/shared_pdfs/`) are bounded by immediate post-task cleanup, 24-hour TTL for shared PDFs, and startup sweeps in `LastMeetingApp`.
- **Internationalisation:**
  - Localized in English (`res/values/strings.xml`) and German (`res/values-de/strings.xml`), including UI copy, system notifications, error messages, default AI prompts, locale-aware date/time formatting (`DateTimeFormatters`), Unicode-preserving NFC export filenames (`ExportFileNames`), and RTL layout support.
- **Performance:**
  - 32 kbps / 16 kHz mono AAC recording keeps storage and upload sizes compact (~14.4 MB/hour).
  - `/chat/completions` audio uploads stream Base64 directly to Okio sinks in 12 KB chunks, avoiding large in-memory byte/string allocations.
  - `AndroidAudioSegmenter` splits oversized recordings at sample boundaries via `MediaExtractor`/`MediaMuxer` without decoding or re-encoding audio.
  - `RecordingService` releases `MediaRecorder` and dismisses the foreground notification before awaiting Room persistence on `applicationScope`.

## 9. Architecture Decisions

| ADR | Decision | Status | Date |
|---|---|---|---|
| 0001 | **Record audio as 32 kbps / 16 kHz mono AAC in M4A** so a 1-hour meeting (~14.4 MB) stays well under the 25 MB API upload limit with native speech quality | Accepted | 2026-09-23 |
| 0002 | **Exclude all nine Android storage domains from cloud backup and device transfer, and store the API key unencrypted in app-private DataStore** (avoiding partial audio/DB restores, `AndroidKeyStore` key-loss risk, and Robolectric test limitations) | Accepted | 2026-11 |
| 0003 | **Insert `MeetingEntity` on recording start (`endTime = 0`), detach stop persistence from recorder teardown, and reconcile on startup** so crashes never orphan `.m4a` files and slow DB I/O never holds the microphone notification | Accepted | 2026-11 |
| 0004 | **Generate protocols from stored transcript text only, and support `AUTO` / `AUDIO_TRANSCRIPTIONS` / `CHAT_COMPLETIONS` transcription routing** so audio is uploaded once and both OpenAI Whisper and custom multimodal endpoints work | Accepted | 2026-11-16 |
| 0005 | **Guard AI writes and `WorkManager` jobs with `transcriptGeneration`, `protocolGeneration`, and `providerConfigRevision`** to prevent deleted, superseded, or reconfigured background jobs from corrupting meeting state | Accepted | 2026-11-10 |
| 0006 | **Split `> 25 MB` recordings into temporary sample-aligned M4A segments (`MediaExtractor`/`MediaMuxer`)** and merge sequential transcripts | Accepted | 2026-11-16 |
| 0007 | **Use manual application-scoped dependency injection (`LastMeetingApp`)** instead of Dagger/Hilt to keep a single-module codebase simple, fast to compile, and easy to override in tests | Accepted | 2026-09-23 |
| 0008 | **Make `MeetingEntity.audioFilePath` nullable (Room v5) and enforce non-empty meeting invariant inside Room `@Transaction` deletes** so recordings can be deleted independently while keeping transcripts/protocols and auto-removing meetings once all three artifacts are absent | Accepted | 2026-12-10 |
| 0009 | **Ship in-app legal notices and a hand-maintained third-party license list with bundled raw license texts** instead of a license-generation plugin, keeping the dependency set minimal and the screen fully offline | Accepted | 2026-12-18 |

## 10. Technical Debt & Risks

| Item | Impact | Mitigation / plan |
|---|---|---|
| **Unencrypted API key in app-private DataStore** | On a rooted device, the user's API key could be extracted from app-private storage. | Accepted design trade-off (`AGENTS.md`): all backup/device-transfer domains are blocked, keys never enter `SavedStateHandle` or logs, and users supply revocable personal API keys. |
| **Android 14/15+ `dataSync` foreground service tightening** | Android 15 enforces strict runtime quotas on `dataSync` foreground services, and future Android versions plan to phase out `dataSync` for general network transfers. | `AiProcessingWorker` already treats `setForeground()` refusal as non-fatal and continues as standard `CONNECTED` work; migrate to Android's User-Initiated Data Transfer (UIDT) jobs / `WorkManager` equivalent when required by future `targetSdk` policies. |
| **Hard sample-boundary cuts on `> 25 MB` recordings** | Multi-hour recordings (> ~1.7 hours) split at muxer sample boundaries have no audio overlap between segments, which can occasionally clip a word at a boundary, and transcribe sequentially. | Standard 1-hour meetings (~14.4 MB) never split; `AndroidAudioSegmenter` rebalances trailing segments (`≥ 1 s`) so tiny tail fragments do not fail provider validation. |
| **Single-prompt protocol generation on very long transcripts** | Multi-hour transcripts sent in one `/chat/completions` call may exceed context or max-output token limits on smaller custom models. | `OpenAiApiClient` checks `finish_reason` (`IncompleteCompletionException`) so truncated completions fail explicitly instead of overwriting protocols; map-reduce summarization can be introduced if multi-hour meetings become common. |
| **Single `:app` Gradle module** | All UI, background, and data classes share one compilation unit, so package boundaries are enforced by convention rather than Gradle module visibility. | Maintain strict `internal` visibility and interface seams (`AudioRecorder`, `AudioSegmenter`, `SettingsStore`); split modules only if new form factors or shared libraries are introduced. |

## 11. Glossary

| Term | Meaning |
|---|---|
| **Meeting** | A recorded session represented by a `MeetingEntity` row in Room and one or more retained artifacts (its `.m4a` recording in `filesDir/recordings/`, transcript, and/or protocol); removed automatically when all three artifacts are deleted. |
| **Protocol** | A structured executive summary (topics, decisions, action items) generated by an LLM from a meeting's text transcript. |
| **Generation (`transcriptGeneration` / `protocolGeneration`)** | Monotonic version counter on `MeetingEntity` incremented whenever an AI artifact is deleted or invalidated so older `WorkManager` runs discard their output safely. |
| **Provider Config Revision (`providerConfigRevision`)** | Monotonic counter in `SettingsRepository` incremented whenever endpoint URL, API key, routing mode, or model changes, causing in-flight AI jobs pinned to an older revision to abort cleanly. |
| **Damaged Recording (`isDamaged`)** | Boolean marker on `MeetingEntity` set when `MediaRecorder` encounters a runtime/stop error or when startup reconciliation recovers an interrupted session or orphan `.m4a` file. |
| **Live Recording (`RecordingRegistry`)** | In-memory set of file paths and row IDs actively owned by `RecordingService` in the current process so concurrent startup reconciliation skips them. |
| **Pending Finalization** | In-memory recovery entry (`PendingMeetingFinalization`) retained when audio capture finished on disk but Room persistence failed after automatic retries, allowing manual retry from the UI. |
| **Transcription Mode** | User setting (`AUTO`, `AUDIO_TRANSCRIPTIONS`, `CHAT_COMPLETIONS`) determining whether audio uploads use multipart `/audio/transcriptions` or Base64 `input_audio` `/chat/completions`. |
