# Code Review Template

How to review **Last Meeting** (`IKnowWhatYouSaidLastMeeting`) and write the report. The report skeleton is in [Report Template](#report-template) at the end. Saving the report and acting on findings follows [AGENTS.md](./AGENTS.md) ("Workflow" → **Code reviews**).

## 1. Scope and Preparation

- Review the diff against `main` (`git diff main...HEAD`) unless you were asked to review a specific PR, file set, or the whole codebase. Record the commit SHA: all line numbers in the report refer to it.
- Read [AGENTS.md](./AGENTS.md) first. Its sections serve as the baseline checklist (see [What to Check](#4-what-to-check)), so this template does not duplicate every rule. Read the relevant sections of [SPEC.md](./SPEC.md) and [ARCHITECTURE.md](./ARCHITECTURE.md) for the code under review.
- Run `./gradlew assembleDebug assembleRelease :app:compileDebugAndroidTestKotlin testDebugUnitTest lintDebug --continue` (or `./scripts/build-local.sh` when release shrinking is unaffected) and record the results. If the diff changes only Markdown files, skip Gradle tasks and record `"not run, Markdown only"`. If you cannot run a task, state why.
- Do not review generated outputs under `build/`, Gradle wrapper binaries (`gradle/wrapper/`), or historical Room schema JSON snapshots (`app/schemas/.../1.json`–`4.json`) as editable code—read historical schemas only to verify migrations.

## 2. Severity and Review Status

Severity measures impact, not category: a bug can be High or Low. [AGENTS.md](./AGENTS.md) requires user approval before applying High and Medium fixes unless explicitly instructed otherwise, so assign severity carefully.

| Severity | Meaning | Examples |
|---|---|---|
| **High** | Blocks merging. Exploitable security/privacy leak, audio or meeting data loss, action applied to the wrong meeting, app crash or broken core flow (recording, transcription, protocolization, export, deletion), or violation of a "🚫 Never" rule in [AGENTS.md](./AGENTS.md). | API key written to `SavedStateHandle`/logs/URL, missing one of the 9 backup/device-transfer domain exclusions, deleting a `MeetingEntity` row when deleting its `.m4a` file failed, orphaned or overwritten recording file |
| **Medium** | Wrong behavior in a realistic scenario, resource/coroutine leak, broken concurrency/invalidation guard, or violation of an [AGENTS.md](./AGENTS.md) convention that causes bugs. Changed behavior without tests. | Swallowing `CancellationException`, unreleased `MediaRecorder`/`MediaPlayer`/`MediaExtractor`/`MediaMuxer`, updating transcript/protocol without checking `transcriptGeneration`/`protocolGeneration` or `providerConfigRevision`, blocking `RecordingService` stop teardown on Room I/O, missing key in `values-de/strings.xml` |
| **Low** | No wrong behavior. Readability, naming, minor duplication, comments, or documentation gaps. | Unused helper parameter, duplicated formatting snippet, stale KDoc comment |

The review status follows directly from the findings:

- **Critical Issues:** at least one High finding.
- **Needs Work:** at least one Medium finding, no High findings.
- **Pass:** only Low findings, or none.

## 3. Findings

Write each finding in this format:

```markdown
**BUG-01 [High | Medium | Low] [Title]** (`app/src/main/java/io/github/benjamin_aicheler/lastmeeting/.../File.kt:line`)
* **Problem:** What is wrong and what it causes.
* **Scenario:** Concrete input, lifecycle event, or race → wrong result. For example: start transcription on meeting 1, delete the transcript while `AiProcessingWorker` is uploading → worker finishes and writes the deleted transcript back into Room.
* **Verified:** Yes (how: unit test, Gradle run, caller/SQL trace) | Plausible (what remains unconfirmed)
* **Fix:** The specific change, with a short Kotlin/XML sketch if helpful.
```

- **IDs:** One prefix per section (`SEC`, `BUG`, `PERF`, `ARCH`, `ERR`, `TEST`), numbered from `01` within each report. Action items and follow-up commits/PRs reference findings by ID.
- **Evidence:** Every finding needs a concrete scenario. If you cannot construct one, put the question under **Open Questions** or omit it. Before reporting a missing check, verify it is not already enforced by callers, `MainActivity` NavHost lifecycle helpers, `MeetingRepository` generation/config-revision guards, `MeetingDao` SQL `WHERE` clauses, `AndroidManifest.xml`, or `app/proguard-rules.pro`.
- **One root cause, one finding:** Group additional locations of the same root issue under a single finding. Place each finding in the section of its primary impact, ordered from highest to lowest severity.
- **Safe to share:** Never paste real API keys, `Authorization` headers, personal audio/transcripts, or machine-specific secret paths into a report. Use placeholders.

## 4. What to Check

Each review area checks the corresponding [AGENTS.md](./AGENTS.md) sections plus Android- and project-specific invariants:

- **Security & privacy:** "Security & Data Protection" and "🚫 Never". Also verify:
  - `android:allowBackup="false"`, `res/xml/data_extraction_rules.xml`, and `res/xml/backup_rules.xml` retain all nine storage domain exclusions (`BackupPolicyTest`).
  - `RecordingService` and `FileProvider` remain `android:exported="false"`, and `res/xml/file_paths.xml` exposes only `recordings/` and `shared_pdfs/`.
  - API keys are validated to printable ASCII (`0x21..0x7E`) with fixed error messages, kept out of `SavedStateHandle`/`rememberSaveable` (`SettingsViewModel.apiKeyState`), and never logged.
  - Base URLs reject embedded credentials, query parameters, and fragments, and surface warnings on plain `http://`.
  - Untrusted API error payloads are stripped of control characters and bounded before logging or Room persistence.
- **Bugs, lifecycle & concurrency:** "Known Pitfalls" and "Code Conventions". Also verify:
  - `CancellationException` is always rethrown before broad `catch (e: Exception)` blocks.
  - `RecordingService` state transitions (`stateLock`, `RecordingRegistry`, `endTime = 0` on start, detached stop persistence on `applicationScope`, `PendingMeetingFinalization`) cannot orphan `.m4a` files, duplicate rows, or block a subsequent recording.
  - AI tasks check `transcriptGeneration`, `protocolGeneration`, and `providerConfigRevision` before/across segment uploads and in `MeetingDao` guarded `UPDATE` statements; replacing a transcript prompts for confirmation and invalidates protocols only when stored transcript text changes.
  - Native/platform resources (`MediaRecorder`, `MediaPlayer`, `MediaExtractor`, `MediaMuxer`, `PdfDocument`, `Cursor`, I/O streams) are always closed/released in `finally` / `.use {}`.
  - Compose navigation uses lifecycle-guarded helpers (`navigateFromIfCurrentAndResumed`, `navigateUpFromEntry`), and Android API 26–36 branches (`MediaStore` `IS_PENDING` on API 29+ vs. `WRITE_EXTERNAL_STORAGE` on API 26–28, `POST_NOTIFICATIONS` on API 33+, `setForeground()` refusal on Android 12–15+) behave safely across SDK levels.
- **Performance & memory:**
  - `.m4a` uploads stream Base64 in 3-byte-aligned chunks (`createStreamingAudioRequestBody`) or stream via `MultipartBody`—never loading full audio files into heap memory.
  - `> 25 MB` audio splitting muxes compressed samples on `Dispatchers.IO` without decoding/re-encoding, writing temporary files to `cacheDir/audio_segments/` (never `filesDir/recordings/`).
  - `RecordingService` releases the microphone and dismisses its foreground notification before awaiting database I/O, and uses system notification chronometers rather than per-second notification updates.
- **Architecture & code quality:** "Code Conventions" and [ARCHITECTURE.md](./ARCHITECTURE.md) §3 ("Layering & dependency rules"):
  - Unidirectional flow: Compose UI → ViewModel → `MeetingRepository` / `RecordingService` / `WorkManager` (no direct DAO, DataStore, or `OkHttpClient` calls from composables).
  - Manual DI in `LastMeetingApp` with injectable interfaces (`AudioRecorder`, `AudioSegmenter`, `SettingsStore`, `MeetingSessionStore`) for hermetic tests.
  - `@Serializable` network DTOs stay under `io.github.benjamin_aicheler.lastmeeting.data.api` (covered by `app/proguard-rules.pro` under R8 release minification).
  - Dynamically wired classes/resources (`AndroidManifest.xml`, Room `@Entity`/`@Dao`, `WorkManager` workers, `@Serializable` companions) are not misidentified as dead code.
- **Error handling & logging:**
  - Typed `kotlin.Result<T>` across `OpenAiApiClient`, `MeetingRepository`, `AudioSegmenter`, and `PdfExporter`.
  - Single retry layer in `AiRetryPolicy` / `WorkManager` (HTTP `429`, `5xx`, `IOException`; max 3 runs, 30 s / 60 s backoff) with no duplicate retry loop in `OkHttpClient`.
  - Truncated LLM completions (`finish_reason` other than `stop` / `end_turn`) fail explicitly (`IncompleteCompletionException`) without overwriting existing stored text.
- **Tests & documentation:**
  - Behavioral changes and bug fixes include hermetic JVM/Robolectric unit tests (`app/src/test/`) and/or Compose/media instrumentation tests (`app/src/androidTest/`).
  - Room schema changes include an explicit `Migration`, exported schema JSON in `app/schemas/`, and migration tests (`MeetingGenerationPersistenceTest`).
  - Every new or changed user-facing string is updated in both `app/src/main/res/values/strings.xml` and `app/src/main/res/values-de/strings.xml`, and accessibility semantics/touch targets (`≥ 48 dp`) are preserved.
  - [SPEC.md](./SPEC.md), [ARCHITECTURE.md](./ARCHITECTURE.md), and [AGENTS.md](./AGENTS.md) are updated when requirements, flows, or conventions change, and `[Planned]` tags are resolved once implemented.
  - Behavior-preserving refactors follow [REFACTOR_RULES.md](./REFACTOR_RULES.md).
  - "⚠️ Ask first" changes were approved: dependencies (`gradle/libs.versions.toml`, `app/build.gradle.kts`), Room schema/migrations, DataStore keys, Android permissions/backup XML rules, `minSdk`/`targetSdk`, and `.github/workflows/android-ci.yml`.

## 5. Deliberate Choices: Don't Flag

These patterns are intentional and documented in [AGENTS.md](./AGENTS.md), [ARCHITECTURE.md](./ARCHITECTURE.md), and [SPEC.md](./SPEC.md). If you believe one needs revisiting, raise it under **Open Questions**, not as a defect finding:

- **Unencrypted API key in app-private DataStore (`SettingsRepository`):** `AndroidKeyStore` was evaluated and rejected (only guards against rooted extraction, lacks Robolectric support in CI, and adds key-loss risk); protection relies on app-private sandbox isolation plus all nine backup/device-transfer exclusions (`ARCHITECTURE.md` ADR 0002, `SPEC.md` §15).
- **API key draft held in `SettingsViewModel.apiKeyState` (`TextFieldState`) outside `SettingsUiState` / `SavedStateHandle`:** Keeps unsaved edits across configuration changes in ViewModel memory without serializing plaintext secrets into Android saved-instance-state bundles.
- **All nine `<exclude>` storage domains in both `backup_rules.xml` and `data_extraction_rules.xml` alongside `android:allowBackup="false"`:** Required because Android traverses `file`, `database`, `sharedpref`, and `device_*` domains independently, and some devices permit Android 12+ device transfer despite `allowBackup="false"` (`BackupPolicyTest`).
- **Inserting `MeetingEntity` with `endTime = 0` on recording start and detaching stop persistence on `applicationScope`:** Ensures crashed recordings remain reachable while preventing slow database I/O from holding the microphone or foreground notification (`ARCHITECTURE.md` ADR 0003).
- **`deleteMeeting()` retaining the Room row if deleting the `.m4a` file fails:** Prevents leaving an unreachable orphaned audio file on disk without a UI handle to retry deletion.
- **Protocol generation sending only `protocolPrompt` + stored `transcript` text to `/chat/completions`:** Audio is intentionally uploaded only once during transcription (`SPEC.md` FR-10, `ARCHITECTURE.md` ADR 0004).
- **Omitting the built-in transcription instruction prompt on multipart `/v1/audio/transcriptions`:** Whisper-style multipart endpoints treat `prompt` as prior transcript/vocabulary hints rather than instructions; `ApiSettings.resolveTranscriptionPrompt` omits it unless custom prompt text was entered.
- **`AiProcessingWorker.promoteToForeground()` catching and logging `Exception` without failing the worker:** Android 12+ background restrictions and Android 14/15+ `dataSync` limits can refuse `setForeground()`; downgrading to standard `CONNECTED` `WorkManager` execution is intentional.
- **No retry interceptor on `OkHttpClient`:** All transient retries are owned by `AiRetryPolicy` + `WorkManager` so retry attempts are never multiplied.
- **Manual DI in `LastMeetingApp` (and `internal` constructor/property test seams):** Deliberately chosen over Dagger/Hilt for fast builds and simple hermetic testing in a single-module app (`ARCHITECTURE.md` ADR 0007).
- **Creating a unique temp file per share in `cacheDir/shared_pdfs/` (with 24 h retention):** Ensures earlier Sharesheet recipients with active `FileProvider` URI grants do not have their PDF overwritten by a subsequent share.

## Report Template

Copy the block below to `reviews/YYYY-MM-DD_HH-MM-SS_review.md`, fill it in, and remove placeholder text. A section without findings should state `"No issues found."`

````markdown
# 🤖 Code Review Report

## 📋 Metadata

* **Date:** [YYYY-MM-DD HH:MM:SS, local time, matching the file name]
* **Reviewer:** [Agent and model, or person]
* **Scope:** [Branch, PR #n, file set, or whole codebase]
* **Commit:** [Short SHA that line numbers refer to]
* **Reviewed Files/Packages:** [Files or globs]
* **Not Reviewed:** [What was excluded and why, or "Nothing"]
* **Main Purpose of Code:** [What this change does, in 1–2 sentences]
* **Build & Tests:** `./gradlew assembleDebug assembleRelease :app:compileDebugAndroidTestKotlin testDebugUnitTest lintDebug` [passed | failed | not run, because …]
* **Review Status:** [Pass | Needs Work | Critical Issues]
* **Findings:** [n High, n Medium, n Low]

## 📝 Summary

[2–4 sentences: overall code health, the most important risks, and what is done well.]

## 🚨 1. Security & Privacy

[Findings SEC-01, SEC-02, … in the format of §3, or "No issues found."]

## 🐛 2. Bugs, Lifecycle & Concurrency

[Findings BUG-01, …, or "No issues found."]

## ⚡ 3. Performance & Memory

[Findings PERF-01, …, or "No issues found."]

## 🏗️ 4. Architecture & Code Quality

[Findings ARCH-01, …, or "No issues found."]

## 🛡️ 5. Error Handling & Logging

[Findings ERR-01, …, or "No issues found."]

## 🧪 6. Tests, Localization & Documentation

[Findings TEST-01, …, or "No issues found."]

## ❓ 7. Open Questions

* [A question about intent or design that the review cannot settle from code/docs alone, with its location. Or "None."]

## 🎯 8. Action Items

### 🔴 High (blocks merging)
* [ ] **SEC-01** [One-line summary of the fix]

### 🟡 Medium
* [ ] **BUG-01** [One-line summary of the fix]

### 🟢 Low
* [ ] **ARCH-01** [One-line summary of the fix]
````
