# Specification: Last Meeting

| Field | Value |
|---|---|
| **Status** | Implemented |
| **Author(s)** | Benjamin Aicheler (`@benjamin-aicheler`) |
| **Stakeholders** | Benjamin Aicheler (Maintainer), End Users (Meeting Organizers & Participants) |
| **Ticket / Epic** | Baseline Product Specification (`v1.0`) |
| **Created** | 2026-09-23 |
| **Last updated** | 2026-12-18 |

## 1. Summary

**Last Meeting** is a local-first, bring-your-own-key (BYOK) Android application that records meeting audio, creates verbatim transcripts, and generates structured meeting protocols (summaries, key topics, decisions, and action items) using OpenAI or any OpenAI-compatible AI endpoint. All audio recordings, transcripts, and protocols remain in private on-device storage unless the user explicitly triggers AI processing, exports files to `Downloads`, or shares them via the Android Sharesheet.

## 2. Background & Problem

Taking thorough notes while actively participating in or leading a meeting splits attention and leads to missed decisions or action items. Existing commercial AI meeting assistants typically require vendor accounts, recurring subscriptions, mandatory cloud storage of sensitive audio, or virtual bots that cannot capture in-person conversations.

Users who already have access to OpenAI or compatible AI endpoints (including regional cloud providers or self-hosted Whisper/LLM servers) need a dependable Android recorder that continues working when the screen turns off, recovers cleanly from interruptions, keeps sensitive recordings strictly local by default, and produces shareable transcripts and protocols on demand.

## 3. Goals

- Record meeting speech reliably in a compact format without stopping when the screen locks or the app moves to the background, and without losing or orphaning recordings on unexpected interruptions.
- Allow users to generate transcripts and structured protocols on demand via OpenAI or any OpenAI-compatible API endpoint using their own credentials, models, and customizable system prompts.
- Enforce strict local-first privacy: zero vendor backend, zero telemetry, zero automatic uploads, and full exclusion from cloud backups and device-to-device transfers.
- Provide fast browsing (List and Calendar views), in-app seekable audio playback, formatted PDF and audio exports to `Downloads`, and native Android Sharesheet sharing.
- Deliver complete English and German localization across UI, notifications, errors, and default AI prompts.

### Non-Goals (explicitly out of scope)

- Operating a first-party backend server, user account system, cross-device cloud sync, or subscription billing.
- Joining video calls (Zoom, Microsoft Teams, Google Meet) as a virtual bot or capturing restricted internal call/system audio streams.
- Live streaming transcription while a recording is still in progress (transcription and protocol generation run post-recording on explicit user request).
- Voiceprint enrollment or biometric speaker identification beyond what the user's chosen AI model infers from audio.
- Remote analytics, usage tracking, or third-party crash-reporting SDKs.
- Additional UI and default-prompt localizations beyond English and German in the near term (expected in a later milestone).

## 4. Users & Use Cases

| User / role | Need | Use case |
|---|---|---|
| **Meeting Organizer / Participant** | Record an in-person or speakerphone meeting hands-free and turn it into an accurate summary and action list afterward. | Starts recording, locks phone screen for a 1-hour meeting, stops recording, generates a transcript and protocol, and shares the protocol PDF with attendees. |
| **Privacy-Conscious / BYOK User** | Control exactly when and where meeting data leaves the device, including using alternative or self-hosted OpenAI-compatible servers. | Configures a custom API Base URL (e.g., OpenRouter, Gemini, Groq, LiteLLM, faster-whisper), selects the matching transcription endpoint mode, tests connectivity, and processes selected meetings only. |
| **Reviewer / Archivist** | Find past meetings quickly by date, replay key moments, or permanently remove sensitive data (including freeing audio storage while retaining written notes). | Switches to Calendar view to filter by date, plays and seeks audio, renames the meeting, exports a PDF archive, deletes the audio recording while keeping the transcript/protocol, or deletes a transcript, protocol, or entire meeting. |

### User Stories

- As a **meeting participant**, I want **audio recording to continue when my screen turns off and to be recovered automatically if interrupted** so that **a long conversation is never lost**.
- As a **privacy-conscious user**, I want **clear notice about participant consent and local-first storage, with backups disabled** so that **recordings and API keys never leave my device unexpectedly**.
- As a **BYOK user**, I want **to configure an OpenAI-compatible Base URL, API key, transcription mode, model names, and system prompts—and test my connection** so that **I can use OpenAI, third-party providers, or self-hosted endpoints**.
- As a **meeting organizer**, I want **to transcribe recordings (including meetings larger than 25 MB) and generate a protocol from the text transcript in the background** so that **processing finishes reliably with the screen off and audio is only uploaded once**.
- As a **meeting organizer**, I want **to edit meeting titles, listen to recordings, copy text, export PDFs/audio to `Downloads`, and share via the Android Sharesheet** so that **meeting outcomes are easy to review and distribute**.
- As a **user managing confidential records**, I want **to delete an audio recording, transcript, protocol, or entire meeting after confirmation—keeping the meeting as long as at least one artifact remains and removing it once none remain** so that **unwanted artifacts and any running AI jobs for them are immediately removed without losing written notes**.

## 5. Functional Requirements

| ID | Requirement | Priority |
|---|---|---|
| FR-1 | **First-Launch Privacy & Consent Notice:** Show a mandatory one-time dialog on the main screen explaining local storage, explicit API uploads, and the user's responsibility to obtain participant consent before recording; persist acknowledgment across launches. | Must |
| FR-2 | **Persistent Foreground Recording:** Record mono speech audio as `.m4a` (AAC in MPEG-4, 32 kbps at 16 kHz) with start and end timestamps, continuing uninterrupted when the screen turns off or the app is minimized, accompanied by an ongoing system notification showing elapsed time and a **Stop Recording** action. | Must |
| FR-3 | **Crash-Safe Recording Lifecycle & Recovery:** Create an unfinished meeting record as soon as recording starts (hidden from the meetings list until stopped), decouple recorder stop teardown from database saving, provide a manual **Retry save** action if saving fails, and automatically reconcile interrupted rows or orphaned `.m4a` files on app startup (flagging interrupted/recovered recordings as damaged). | Must |
| FR-4 | **Meetings List & Calendar Views:** Display completed meetings sorted newest-first on the main screen with a toggle between **List View** and an interactive monthly **Calendar View** that highlights days with meetings and filters the list by selected date (with an **All Dates** reset). | Must |
| FR-5 | **Meeting Title Management:** Default new meeting titles to a localized timestamp (e.g., `Meeting 2026-11-30 14:30`) and allow inline editing and saving of non-blank custom titles on the Meeting Details screen. | Must |
| FR-6 | **In-App Audio Playback:** Provide Play/Pause playback and an interactive seek bar on the Meeting Details screen when an audio recording is present, respecting system audio focus and displaying a visible warning when a recording is marked as damaged; show an empty state without audio actions when the recording has been deleted. | Must |
| FR-7 | **AI Provider & Prompt Settings:** Allow configuring and persisting API Base URL (default `https://api.openai.com/v1/`), API Key (masked input with show/hide toggle), Transcription Endpoint Mode (`Automatic`, `Audio Transcriptions`, `Chat Audio`), Transcription Model (default `gpt-4o-mini-transcribe`), Protocol Model (default `gpt-4o-mini`), and Transcription/Protocol System Prompts (each with **Reset to default** and an unsaved-changes discard prompt on back navigation). | Must |
| FR-8 | **Base URL Validation & Connection Test:** Validate the Base URL inline (rejecting invalid schemes/hosts, embedded credentials, query parameters, and fragments, and warning on unencrypted `http://`) and provide a **Test Connection** button that verifies `{baseUrl}models` within 15 seconds. | Should |
| FR-9 | **Background Audio Transcription:** Transcribe a meeting's `.m4a` recording in the background (surviving screen-off) via `/audio/transcriptions` or `/chat/completions` according to configured mode; omit the instruction-style default prompt on `/audio/transcriptions` unless custom hints are set; automatically split recordings `> 25 MB` into `< 25 MB` segments and merge transcripts in order; confirm before replacing an existing transcript and clear/invalidate an existing protocol only if the transcript text changes. Disable transcription when the meeting's audio recording has been deleted. | Must |
| FR-10 | **Background Text-Only Protocol Generation:** Generate a structured protocol in the background (surviving screen-off) via `/chat/completions` using the configured protocol model, protocol system prompt, and the meeting's stored transcript text without re-uploading audio (including when the audio recording has been deleted); prompt the user to transcribe first if no transcript exists while audio is present, and disable protocol generation when neither a transcript nor an audio recording remains. | Must |
| FR-11 | **Result Inspection, Error Visibility & Copy:** Render stored transcript and protocol text as selectable text on the Meeting Details screen, display bounded error messages if the latest AI task failed, post system notifications when background AI tasks finish, and provide one-tap **Copy** to clipboard. | Should |
| FR-12 | **Export to Device Downloads:** Allow downloading the audio recording (`.m4a`, when present) and exporting the transcript or protocol as cleanly formatted, paginated PDF documents into `Downloads/LastMeeting/` without leaving partial files on failure. | Must |
| FR-13 | **Sharing via Android Sharesheet:** Allow sharing the audio file (`.m4a`, when present), the transcript (as plain text or PDF), and the protocol (as plain text or PDF) to external apps via the system Sharesheet. | Must |
| FR-14 | **Individual & Full Deletions:** Decouple meeting lifetime from the audio recording: allow deleting the audio recording individually, deleting the transcript individually, deleting the protocol individually, or deleting the entire meeting (all remaining subitems + database record), each behind an explicit confirmation dialog. Deleting an audio recording keeps the meeting and its existing transcript/protocol (stopping playback, clearing `isDamaged` and `transcriptError`, and cancelling any in-flight transcription while allowing text-only protocol jobs to finish). Deleting the last remaining artifact (when none of recording, transcript, or protocol remains) warns the user in the confirmation dialog, automatically deletes the meeting record, cancels all AI jobs for the meeting, and navigates back to the main screen. | Must |
| FR-15 | **English & German Localization:** Localize all UI strings, notifications, error messages, date/time representations, and default AI prompts in English (`en`) and German (`de`). | Must |
| FR-16 | **Legal & License Notices:** Show an **About** section in Settings with the copyright notice, the AGPL-3.0-or-later license and no-warranty statement, and the source-code URL (with a **View source code** action that opens an external viewer on request), plus a **Licenses** screen listing the app and every bundled third-party component with its copyright holder, license name, and full original license text available offline. | Must |

## 6. Non-Functional Requirements

| ID | Category | Requirement |
|---|---|---|
| NFR-1 | Performance | Audio encoding at 32 kbps / 16 kHz mono AAC keeps 1 hour of speech at ~14.4 MB (well below the 25 MB upload limit). Stopping a recording must release the microphone and dismiss the active recording notification without waiting on database I/O. Multimodal Base64 uploads and container splitting must stream/mux on background threads without loading entire recordings into memory. |
| NFR-2 | Security / privacy | Zero telemetry, analytics, or automatic cloud sync. Cloud backup (`allowBackup="false"`) and Android 12+ device-to-device transfer must exclude all nine app storage domains. Plaintext API keys must never be persisted into Android saved-instance-state bundles, logs, or user-visible exception strings. |
| NFR-3 | Availability | Recording, playback, browsing, title editing, PDF generation, and deletion operate 100% offline. Network-bound AI jobs wait for connectivity, retry transient failures (HTTP `429`, `5xx`, network I/O) up to 3 total attempts with exponential backoff (30 s / 60 s), and fail immediately on `4xx`, configuration, or validation errors. |
| NFR-4 | Accessibility | All icon actions, password visibility toggles, seek controls, and calendar day cells (`≥ 48 dp` touch targets with meeting-presence descriptions) must expose screen-reader semantics, and layouts must support RTL directions and avoid FAB overlap with list items. |
| NFR-5 | Compatibility | Support Android 8.0 (`API 26`) through Android 16 (`targetSdk = 36`), using `MediaStore` pending-publication exports on Android 10+ (`API 29+`), runtime `WRITE_EXTERNAL_STORAGE` on Android 8–9 (`API 26–28`), and runtime `POST_NOTIFICATIONS` on Android 13+ (`API 33+`). |

## 7. Acceptance Criteria

- **AC-1 (FR-1):** Given a fresh app install, when the user opens the main screen, then the Privacy & Recording Consent dialog is displayed; when the user taps **Got it**, then the dialog closes and is not shown on subsequent launches.
- **AC-2 (FR-2):** Given `RECORD_AUDIO` permission is granted, when the user starts a recording and turns off the device screen or switches apps, then audio capture continues uninterrupted, an ongoing notification displays elapsed time, and tapping **Stop Recording** (in-app or in the notification) finalizes a playable `.m4a` meeting in the list.
- **AC-3 (FR-3):** Given an active recording is interrupted by process death, when the app next launches, then the unfinished meeting is closed using the audio file's last-modified timestamp, marked as damaged, and shown in the meetings list rather than leaving an orphaned file on disk.
- **AC-4 (FR-4):** Given completed meetings exist on different dates, when the user switches from **List** to **Calendar** view and taps a highlighted day, then only meetings from that date are listed until **All Dates** (or another day) is selected.
- **AC-5 (FR-5):** Given an existing meeting on the Meeting Details screen, when the user edits the title to a non-blank string and taps **Save**, then the updated title persists in both the details view and the main list; blank titles are ignored.
- **AC-6 (FR-6):** Given a meeting with a valid `.m4a` file, when the user taps **Play** and drags the seek bar, then playback starts from the selected position and pauses cleanly on **Pause** or audio-focus loss; if `isDamaged` is true, a damaged-recording warning is shown.
- **AC-7 (FR-7):** Given the user edits fields on the Settings screen, when the user presses Back without saving, then a confirmation dialog asks whether to discard unsaved changes; when the user taps **Save Settings**, then settings persist and any in-flight AI jobs queued under older provider settings are invalidated.
- **AC-8 (FR-8):** Given a Base URL and API Key entered in Settings, when the URL contains credentials/query parameters or an invalid scheme, then inline validation blocks saving and testing; when the URL is valid and the user taps **Test Connection**, then the app queries `{baseUrl}models` and reports success or a specific failure reason within 15 seconds.
- **AC-9 (FR-9):** Given a configured API endpoint and a recorded meeting (including a recording `> 25 MB`), when the user triggers **Transcribe** and locks the screen, then the audio (split into `< 25 MB` segments if needed) is transcribed in the background and saved to the meeting; if a transcript already existed, a confirmation dialog is shown first, the old transcript is kept if transcription fails, and an existing protocol is cleared only if the new transcript text differs.
- **AC-10 (FR-10):** Given a meeting without a transcript, when the user taps **Protocolize**, then the app prompts the user to transcribe first without making a network call; given a meeting with a transcript, when the user taps **Protocolize**, then a structured protocol is generated from the transcript text alone and stored on the meeting.
- **AC-11 (FR-11):** Given a meeting with a stored transcript or protocol, when the user selects text or taps **Copy**, then the text is copied to the system clipboard and a confirmation toast is shown; if an AI job fails permanently, the failure reason is displayed on the corresponding card.
- **AC-12 (FR-12):** Given a meeting with audio, transcript, or protocol, when the user triggers **Download Audio** or **Export PDF** (granting storage permission first on Android 8–9), then a complete `.m4a` or paginated `.pdf` file is published in `Downloads/LastMeeting/` with Unicode-safe naming, and failed writes leave no incomplete published entry behind.
- **AC-13 (FR-13):** Given a meeting with audio, transcript, or protocol, when the user chooses **Share Audio**, **Share as Text**, or **Share as PDF**, then the Android Sharesheet opens with the corresponding text or temporary read-granted `FileProvider` URI without invalidating earlier shared PDFs.
- **AC-14 (FR-14):** Given a meeting on the Meeting Details screen:
  - When a transcript and/or protocol exists and the user confirms **Delete Recording**, then playback stops, the `.m4a` file is deleted from storage, `audioFilePath` is cleared, `isDamaged` and `transcriptError` are cleared, any running transcription job is cancelled and cannot repopulate, audio actions and **Transcribe** are disabled/hidden, and the meeting stays with its transcript/protocol intact (and **Protocolize** remains usable if a transcript exists).
  - When no transcript or protocol exists and the user confirms **Delete Recording**, or when the user confirms **Delete Transcript** or **Delete Protocol** on the last remaining artifact of a meeting, then the confirmation dialog warns that the meeting will also be removed, the meeting record is automatically deleted, all AI jobs for the meeting are cancelled, and the app navigates back to the main screen.
  - When at least one other artifact remains and the user confirms **Delete Transcript** or **Delete Protocol**, then only that artifact is cleared and any running AI job for it is cancelled and cannot repopulate it.
  - When the user confirms **Delete Meeting**, then any existing `.m4a` file is deleted from storage, all AI jobs for the meeting are cancelled, the record is removed, and the app navigates back to the main screen.
- **AC-15 (FR-15):** Given the device locale is set to German (`de`) or English (`en`), when the user navigates all screens, notifications, and default prompts, then all user-visible text and date/time formats appear in the active language.
- **AC-16 (FR-16):** Given the Settings screen, when the user scrolls to **About**, then the copyright, license/no-warranty notice, and source-code URL are shown; when the user taps **Licenses**, then a screen lists the app (AGPL-3.0-or-later) and all bundled third-party components, each able to show its full license text offline; when no app can open the source-code link, a message is shown instead of crashing.

## 8. User Experience / Interface

### Screen Flows

1. **Main Screen (`Meetings`):**
   - **First launch:** Modal Privacy & Recording Consent dialog (`Got it`).
   - **Top bar:** App title and **Settings** gear button.
   - **Recovery banner (conditional):** Shown if a stopped recording's database save is still pending, with a **Retry save** button.
   - **View selector:** Segmented toggle switching between **List** and **Calendar** (month navigation, day dots/selection, **All Dates** chip).
   - **Primary action:** Floating Action Button (**Record** / **Stop Recording**) with live elapsed timer while recording.
2. **Meeting Details Screen:**
   - **Top bar:** Back button and **Delete Meeting** icon (with confirmation dialog).
   - **Header card:** Meeting title with inline **Edit Title** mode, localized start date/time, and `MM:SS` duration.
   - **Audio card:** When an audio recording is present, shows **Play / Pause** button, **Download Audio**, **Share Audio**, **Delete Recording** icon (with context-aware confirmation dialog), interactive seek slider, and conditional damaged-recording notice; when the recording has been deleted, displays a deleted/empty placeholder without audio controls.
   - **AI action row:** **Transcribe** (disabled when no audio recording is present) and **Protocolize** (disabled when neither a transcript nor an audio recording is present) buttons (showing progress indicators while running).
   - **Transcript & Protocol cards:** Selectable body text (or empty placeholder), persisted error banner if the last run failed, and actions for **Copy**, **Export PDF**, **Share** (`Share as Text` / `Share as PDF`), and **Delete** (with context-aware confirmation dialog indicating if deleting the last remaining item will also remove the meeting).
3. **Settings Screen:**
   - **Inputs:** OpenAI-Compatible API Base URL (with live validation/HTTP warning), masked API Key (with visibility toggle), Transcription Endpoint Mode dropdown (`Automatic`, `Audio Transcriptions`, `Chat Audio`), Transcription Model Name, Protocol Model Name, Transcription System Prompt (+ **Reset to default**), and Protocol System Prompt (+ **Reset to default**).
   - **Actions:** **Test Connection** and **Save Settings**, plus an unsaved-changes confirmation dialog on back navigation.
   - **About:** Copyright, AGPL-3.0-or-later license and no-warranty notice, source-code URL, **View source code**, and **Licenses**.
4. **Licenses Screen:**
   - **Top bar:** Back button.
   - **Content:** Intro text and one card per component (the app first, then third-party libraries) with copyright holder, license name, and **Show / Hide license text** (original English wording).

### External API Contract

- **Multipart Transcription (`Automatic` on `api.openai.com`, or `Audio Transcriptions` mode):**
  - `POST {baseUrl}audio/transcriptions` with `Authorization: Bearer <apiKey>` and `multipart/form-data` fields: `file` (`audio/mp4` `.m4a`, `≤ 25 MB`), `model`, and optional `prompt` (sent only when the user customized the transcription prompt).
  - Expects JSON `{"text": "<transcript>"}`.
- **Multimodal Chat Transcription (`Automatic` on non-OpenAI hosts, or `Chat Audio` mode):**
  - `POST {baseUrl}chat/completions` with `Authorization: Bearer <apiKey>` and JSON user message containing `{"type": "text", "text": "<prompt>"}` and `{"type": "input_audio", "input_audio": {"data": "<base64>", "format": "m4a"}}`.
  - Expects JSON `choices[0].message.content` with complete `finish_reason` (`stop` or `end_turn`).
- **Protocol Generation (all hosts):**
  - `POST {baseUrl}chat/completions` with `Authorization: Bearer <apiKey>` and JSON `messages` (`system` protocol prompt + `user` transcript text).
  - Expects non-blank JSON `choices[0].message.content` with complete `finish_reason`.
- **Connection Test:**
  - `GET {baseUrl}models` with `Authorization: Bearer <apiKey>`; expects JSON object containing a `data` array of objects with non-blank string `id` fields.

## 9. Data & Integrations

- **Data involved:**
  - Meeting metadata, timestamps, transcripts, protocols, error messages, damaged flags, and invalidation counters in local SQLite storage.
  - Recorded `.m4a` audio files in app-private storage (`filesDir/recordings/`).
  - User API settings and consent-notice acknowledgment in app-private Preferences storage.
  - Ephemeral `.m4a` split segments (`< 25 MB`) and temporary shared `.pdf` files in app cache storage (automatically cleaned up).
  - User-initiated `.pdf` and `.m4a` exports in `Downloads/LastMeeting/`.
- **Systems affected / integrations:**
  - User-configured OpenAI-compatible HTTP(S) API provider.
  - Android `MediaRecorder` / `MediaExtractor` / `MediaMuxer`, Foreground Services, Notifications, `WorkManager`, `MediaStore`, and Sharesheet (`FileProvider`).
- **Personal data (PII) & GDPR considerations:**
  - Meeting audio, transcripts, and protocols contain spoken personal data and potentially confidential business information.
  - No data is collected by the app developer or transmitted automatically. The app user controls whether and to which API provider data is sent, and is reminded on first launch to obtain informed consent from all participants prior to recording.
  - Cloud backup and device-to-device transfer are completely disabled across all storage domains so neither recordings nor API credentials are extracted unencrypted off the device.

## 10. Edge Cases & Error Handling

- **Interrupted or crashed recording:** If `MediaRecorder` reports a runtime error or the app process is killed mid-recording, captured audio is preserved, finalized on stop or next app launch, and marked `isDamaged = true` with a user notification/warning. Empty (`0`-byte) failed recordings are discarded cleanly.
- **Database save failure after recording stops:** Audio remains safe on disk; the user receives a notification and in-app banner with a manual **Retry save** button that is idempotent against duplicates.
- **Recordings exceeding 25 MB:** Automatically split at sample boundaries into temporary `< 25 MB` `.m4a` segments (with trailing segments rebalanced to `≥ 1 s`), transcribed sequentially, and joined with paragraph breaks; if splitting fails or a segment still exceeds 25 MB, the job fails immediately with a clear error message.
- **Silent recordings & incomplete LLM responses:** Silent segments do not crash multimodal chat transcription, but if an entire recording produces no text or the API returns a truncated `finish_reason` (e.g., token limit or content filter), existing stored transcripts/protocols remain untouched and an explicit error is recorded.
- **Settings changed during queued/running AI work:** Saving updated provider settings (URL, key, mode, or models) increments the configuration revision; in-flight jobs pinned to an older revision abort safely without overwriting meeting data.
- **Deletion failure on disk:** Deleting a recording or deleting a meeting updates/removes its database record only if the `.m4a` file is absent or successfully deleted; if file deletion fails, the meeting and its audio reference stay intact with an error toast so the user retains a handle to retry and no orphan `.m4a` file is left on disk.
- **Export write or cleanup failure:** Failed Downloads exports roll back pending `MediaStore` rows (Android 10+) or delete reserved partial files (Android 8–9) and notify the user.
- **Concurrent PDF shares:** Each PDF share writes a uniquely named cache file (pruned after 24 hours) so earlier Sharesheet targets retain valid read access to their own file.

## 11. Dependencies & Constraints

- **Hardware & OS:** Android 8.0 (`API 26`) or higher device with microphone capability.
- **External AI Service:** Users must provide their own reachable OpenAI-compatible API endpoint and valid API key to use transcription or protocol generation.
- **Upload Limit:** External transcription endpoints enforce a 25 MB single-request payload ceiling.
- **License:** GNU Affero General Public License v3.0 or later (`AGPL-3.0-or-later`), Copyright © 2026 Benjamin Aicheler. Bundled third-party components are Apache-2.0 or BSD-3-Clause licensed (both AGPLv3-compatible); their notices ship in-app (FR-16).
- **Operational Model:** Strictly client-side with zero backend infrastructure and zero third-party telemetry.

## 12. Success Metrics

| Metric | Baseline | Target | How measured |
|---|---|---|---|
| **Lost or orphaned non-empty recordings on crash/stop** | Unprotected file writes leave unreachable audio | `0` orphaned or lost non-empty `.m4a` files | Automated recording lifecycle & recovery race unit tests |
| **1-hour meeting audio size vs. 25 MB upload cap** | Uncompressed speech exceeds 100 MB/hour | ~14.4 MB/hour (`< 60%` of 25 MB limit) | Encoder specification (32 kbps, 16 kHz mono AAC) & segmentation tests |
| **Backup / device-transfer storage leakage** | Android default backup includes app data | `0` storage domains backed up or transferred | Automated manifest & backup XML policy unit test (`BackupPolicyTest`) |
| **Stale AI overwrites after deletion or settings update** | Background jobs could overwrite newer state | `0` stale write-backs | Generation & config-revision unit and instrumentation tests |
| **CI quality gate health on `main`** | Ad-hoc manual builds | `100%` pass rate across debug/release builds, unit tests, and Android Lint | GitHub Actions `CI Quality Gate` workflow |

## 13. Risks

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| **User records a conversation without legally required participant consent** | Medium | High | Display mandatory first-launch consent notice (`FR-1`) and persistent foreground recording notification (`FR-2`). |
| **Custom OpenAI-compatible provider differs in endpoint support (`/audio/transcriptions`, `/chat/completions`, or `/models`)** | Medium | Medium | Offer explicit Transcription Endpoint Mode override (`FR-7`), customizable model names, and clear diagnostic messages in Connection Test (`FR-8`). |
| **OS background restrictions interrupt long multi-segment AI uploads** | Medium | Medium | Run AI tasks via network-constrained `WorkManager` with foreground service promotion, exponential retry on transient errors, and completion notifications (`FR-9`, `FR-10`, `NFR-3`). |
| **Unintended API token spend when re-transcribing meetings** | Low | Medium | Never trigger AI requests automatically; require explicit confirmation warning about API cost and protocol removal before replacing an existing transcript (`FR-9`). |
| **Plaintext API key extraction on a rooted device** | Low | Medium | Block all cloud backup and device-transfer domains, mask key input, exclude key drafts from saved instance state and logs (`NFR-2`), and rely on revocable personal API keys. |

## 14. Open Questions

- [ ] Which distribution channel(s) and signing workflow will be chosen for the initial public release (e.g., GitHub Releases APK, F-Droid, or Google Play Store)?

## 15. Decision Log

| Date | Decision | Reason | Decided by |
|---|---|---|---|
| 2026-09-23 | Record speech as `.m4a` (AAC, 32 kbps, 16 kHz mono) | Keeps a 1-hour meeting at ~14.4 MB—well under the 25 MB upload cap—while maintaining clear speech intelligibility and native Android support | Benjamin Aicheler |
| 2026-09-23 | License project under AGPL-3.0 | Ensures open-source reciprocity for modifications and network/distributed derivatives | Benjamin Aicheler |
| 2026-11-09 | Generate protocols strictly from text transcripts rather than re-uploading audio | Avoids uploading large audio files twice, reduces API latency/cost, and works with standard text-only chat models | Benjamin Aicheler |
| 2026-11-12 | Require confirmation before replacing a transcript and invalidate protocols only when transcript text changes | Protects users from accidental duplicate API charges and prevents stale protocols from mismatching updated transcripts | Benjamin Aicheler |
| 2026-11-16 | Support `Automatic`, `Audio Transcriptions`, and `Chat Audio` modes plus automatic `> 25 MB` audio segmentation | Enables compatibility across OpenAI, Whisper-compatible servers (Groq, LiteLLM, faster-whisper), and multimodal chat endpoints while supporting multi-hour meetings | Benjamin Aicheler |
| 2026-11-20 | Disable cloud backup/device transfer across all nine storage domains and store API key unencrypted in app-private storage | Prevents partial restores and unencrypted cloud/transfer leaks while avoiding Android Keystore fragility and untestability | Benjamin Aicheler |
| 2026-11-30 | Confirm permanent pure client-side BYOK scope with zero telemetry, defer additional languages past near-term milestones, and leave initial release channel open | Aligns architecture and specification with privacy-first, self-service product goals and realistic near-term scope | Benjamin Aicheler |
| 2026-12-10 | Decouple meeting entries from audio recordings (`audioFilePath: String?` in Room v5) and auto-delete a meeting when none of recording, transcript, or protocol remains | Lets users remove large or sensitive `.m4a` audio files while keeping generated transcripts and protocols, while preventing empty placeholder meetings from accumulating | Benjamin Aicheler |
| 2026-12-18 | License as `AGPL-3.0-or-later` (SPDX headers in sources) and ship in-app legal notices plus a hand-maintained third-party license list with full texts | Removes the only/or-later ambiguity, satisfies AGPL §5(d) appropriate legal notices and Apache-2.0/BSD-3-Clause redistribution conditions without adding a license-plugin dependency | Benjamin Aicheler |
