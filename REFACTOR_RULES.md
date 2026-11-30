# Strict Refactoring Ruleset

When executing tasks from an active `REFACTOR_PLAN.md` at the repo root, or any other refactor that must not change behavior, you must strictly follow these rules. For a refactor outside a plan, "the task" is the change you were asked to make, and the characterization rule applies to every structural change.

## 1. Scope & Execution Boundaries
- **Single-Task Lock:** Execute ONLY the specific task ID assigned in the current prompt. Never perform "drive-by" cleanups in unrelated files.
- **Diff Size Cap:** Keep changes small and focused (target < 200 changed lines per pass). If a task exceeds this, stop and split it into smaller sub-tasks.
- **Separate Mechanical from Structural:** Never mix formatting/import cleanup with logic restructuring in the same pass.

## 2. Behavior & Contract Preservation
- **Contracts Are Immutable:** Do NOT change public/cross-package method signatures, function parameter orders, return types, OpenAI HTTP payloads, `Intent` actions/extras, `WorkManager` input/output keys, Room database schemas (`app/schemas/`), DataStore preference keys, or string resource keys unless explicitly authorized in the task's scope.
- **Preserve Defensive Logic:** Never delete `CancellationException` rethrows, generation/config-revision checks, `RecordingRegistry` locks, retry policies, foreground fallback catches, backup domain exclusions, or error sanitization/bounds to make code look shorter.
- **No Paradigm Rewrites:** Do NOT rewrite working coroutine/state-machine flows into different paradigms, swap manual DI (`LastMeetingApp`) or Compose state patterns, or introduce new third-party dependencies.

## 3. Dead Code & Dynamic Wiring Safety
- **Never Guess on Android / Serialization Wiring:** Do NOT delete classes, interfaces, methods, or resources that lack direct Kotlin callers when wired dynamically via `AndroidManifest.xml` (`Activity`, `Service`, `FileProvider`), `@Serializable` DTOs kept by `app/proguard-rules.pro`, Room `@Entity`/`@Dao` annotations, `WorkManager` reflection, or XML/string resources. Flag them for human review instead.
- **Only Remove Proven Dead Code:** Only delete unreferenced `private` helpers, unused local variables, and unused imports within the target file.

## 4. Test-Gated Workflow (Mandatory)
1. **Pre-Flight Check:** Run `./scripts/build-local.sh` BEFORE making any edits. If compilation, unit tests, or lint are currently failing, stop and report the failure immediately.
2. **Characterization First:** If the target component lacks unit or instrumentation tests and the task involves structural changes, write characterization tests (`app/src/test/` or `app/src/androidTest/`) that lock in current inputs, outputs, and edge-case behaviors BEFORE modifying production code.
3. **Post-Edit Verification:** After applying changes, run the full CI quality gate (`./gradlew assembleDebug assembleRelease :app:compileDebugAndroidTestKotlin testDebugUnitTest lintDebug`).
4. **Revert on Failure:** If any test fails, R8 release shrinking breaks, or lint/compiler warnings increase, fix the regression immediately or revert your changes—never weaken or delete existing assertions to make tests pass.
