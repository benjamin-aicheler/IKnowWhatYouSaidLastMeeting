# Implementation Plan: <!-- Feature / Task Name -->

<!--
HOW TO USE THIS FILE (instructions for the AI agent):
- This is a SINGLE-TASK working document describing HOW a proposed SPEC.md change will be implemented.
- Before writing: read SPEC.md (including [Planned] deltas), ARCHITECTURE.md and AGENTS.md, and explore the relevant code.
- Overwrite/fill this file for the active task only, propose the plan, and wait for the user's review. Do NOT start coding until Status is "Approved".
- Break work into small, independently verifiable phases/steps. Each step should leave the codebase compiling and tests passing (`./scripts/build-local.sh`).
- Reference concrete files, classes, functions and packages. Mark assumptions clearly.
- Transfer actionable steps into TODO.md once the plan is approved.
- Remove placeholder HTML comments while working on the active plan.
- ON COMPLETION (before merging the PR, or before starting the next task): finalize `[Planned]` changes in SPEC.md (and ARCHITECTURE.md if architecture/flows changed), then reset this file and TODO.md back to their clean templates from `main` (git history preserves finished plans).
-->

| Field | Value |
|---|---|
| **Status** | Draft <!-- Inactive/Template when Draft with placeholders or Done; Active when Approved / In Progress --> |
| **Spec** | [SPEC.md](./SPEC.md) |
| **Issue / Branch** | <!-- #number / ai/feature/... --> |
| **Author(s)** | |
| **Created** | <!-- YYYY-MM-DD --> |
| **Last updated** | <!-- YYYY-MM-DD --> |

## 1. Summary of Approach

<!-- 3–5 sentences: the chosen technical solution in a nutshell. -->

## 2. Current State Analysis

<!-- Relevant existing code, components and patterns. What can be reused? What must change? -->

| Area / file | Current behaviour | Required change |
|---|---|---|
| | | |

## 3. Alternatives Considered

| Option | Pros | Cons | Decision |
|---|---|---|---|
| A: | | | ✅ chosen / ❌ rejected |
| B: | | | |

## 4. Technical Design

### Components affected

-

### Data model & storage changes

<!-- Room entity/DAO changes, explicit Migration + exported app/schemas/*.json, DataStore keys, file/cache layout -->

### API / service / worker contract changes

<!-- OpenAI HTTP payloads, RecordingService intents/binder state, WorkManager input/output keys, FileProvider paths -->

### Localization & configuration

<!-- English (values/strings.xml) & German (values-de/strings.xml) keys, Settings defaults, ProGuard/R8 rules -->

## 5. Implementation Steps

<!-- Small, ordered, verifiable steps. Each step: what, where, how to verify. -->

### Phase 1: <!-- name -->

| # | Step | Files / packages | Verification |
|---|---|---|---|
| 1.1 | | | <!-- e.g. ./gradlew testDebugUnitTest --tests "..." passes, lintDebug clean --> |
| 1.2 | | | |

### Phase 2: <!-- name -->

| # | Step | Files / packages | Verification |
|---|---|---|---|
| 2.1 | | | |

## 6. Testing Strategy

- **JVM & Robolectric unit tests (`app/src/test/`):** <!-- Repository, ViewModels, RecordingService, AiProcessingWorker (work-testing), Room migrations, OpenAiApiClient, locale-independent assertions -->
- **Instrumented Android / Compose UI tests (`app/src/androidTest/`):** <!-- Compose UI & a11y semantics, NavHost lifecycle guards, PDF layout, MediaExtractor/MediaMuxer segmentation, MediaStore exports -->
- **Manual / device & endpoint checks:** <!-- e.g. screen-off foreground recording, Android API 26–36 permission flows, live OpenAI-compatible endpoint test -->
- **Test data:** <!-- synthetic audio/text only; no personal recordings, PII, or real API keys -->
- **Mapping to acceptance criteria:** <!-- AC-* → test class/method -->

## 7. Rollout & Compatibility

- **Build & R8 impact:** <!-- e.g. assembleRelease R8 shrinking, app/proguard-rules.pro, AndroidManifest permissions/backup rules -->
- **Migration steps:** <!-- e.g. Room schema migration (N -> N+1), DataStore legacy key fallback, WorkManager legacy job handling -->
- **Upgrade / failure recovery:** <!-- e.g. startup reconciliation, backward-compatible defaults, graceful foreground fallback -->
- **Diagnostics & user feedback:** <!-- e.g. scoped Logcat tags, system notifications, persisted error banners -->

## 8. Risks & Mitigations

| Risk | Mitigation |
|---|---|
| | |

## 9. Open Questions

- [ ] 

## 10. Progress Notes

<!-- Short dated log of deviations from the plan, discoveries and decisions during implementation. -->

| Date | Note |
|---|---|
| | |
