# TODO

<!--
HOW TO USE THIS FILE (instructions for the AI agent):
- This is the working task list derived from the approved PLAN.md.
- Work on ONE task at a time, top to bottom within "Next Up", unless the user says otherwise.
- Before starting a task: move it to "In Progress".
- After finishing a task: verify it (tests/lint pass), tick the checkbox, move it to "Done"
  with the date and a short note (e.g. commit hash or files changed).
- If you discover new work, add it to "Backlog" – do not silently expand the current task.
- If a task is blocked, move it to "Blocked" with the reason and what is needed.
- Keep entries short. Reference PLAN step IDs (e.g. [1.2]) and spec IDs (e.g. FR-1, AC-2).
-->

**Related:** [SPEC.md](./SPEC.md) · [PLAN.md](./PLAN.md) · [ARCHITECTURE.md](./ARCHITECTURE.md)
**Last updated:** 2026-12-18

## 🔄 In Progress

- [ ] [1.1] Raw license texts + `OpenSourceNotices` model + unit test

## ⏭️ Next Up

- [ ] [1.2] `LicensesScreen`, Settings About section, `licenses` route, EN/DE strings (FR-16)
- [ ] [1.3] Compose UI test for About → Licenses (AC-16)
- [ ] [2.1] SPDX headers in Kotlin sources
- [ ] [2.2] README / SPEC / ARCHITECTURE / AGENTS.md updates

## ⛔ Blocked

- [ ] <!-- Task – blocked by: <reason> – needs: <what/who> -->

## 📋 Backlog

- [ ] 

## 🐛 Bugs / Follow-ups Found During Work

- [ ] 

## ✅ Done

- [x] <!-- YYYY-MM-DD – [1.0] Task description – note / commit -->

## Definition of Done (applies to every task)

- [ ] Code implemented according to [PLAN.md](./PLAN.md) and conventions in [AGENTS.md](./AGENTS.md)
- [ ] Unit and/or instrumentation tests added or updated and passing (`./gradlew testDebugUnitTest`)
- [ ] Full CI quality gate passing (`./gradlew assembleDebug assembleRelease :app:compileDebugAndroidTestKotlin testDebugUnitTest lintDebug`)
- [ ] English (`values/strings.xml`) and German (`values-de/strings.xml`) string resources kept in sync
- [ ] Documentation (`SPEC.md`, `ARCHITECTURE.md`, `AGENTS.md`) updated if behavior or flows changed
- [ ] No secrets, API keys, `.build.env`, `local.properties`, or personal data committed
