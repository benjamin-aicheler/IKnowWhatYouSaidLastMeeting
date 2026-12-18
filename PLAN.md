# Implementation Plan: License Notices (AGPL-3.0-or-later)

| Field | Value |
|---|---|
| **Status** | Approved (scope approved by the user in chat, 2026-12-18) |
| **Spec** | [SPEC.md](./SPEC.md) |
| **Issue / Branch** | — / `ai/feature/license-notices` |
| **Author(s)** | Benjamin Aicheler (with Claude Code) |
| **Created** | 2026-12-18 |
| **Last updated** | 2026-12-18 |

## 1. Summary of Approach

Make the project's licensing explicit and visible: declare **AGPL-3.0-or-later** with a copyright notice (README + SPDX headers in Kotlin sources), and add an in-app **About** section to Settings that shows the copyright, the no-warranty / license notice (AGPL §5(d) "Appropriate Legal Notices"), and a source-code link. A new **Licenses** screen lists the app and all bundled third-party components with their full license texts (AGPL-3.0, Apache-2.0, BSD-3-Clause) shipped as raw resources, satisfying the Apache-2.0 §4(a) and BSD-3-Clause binary redistribution conditions without a new dependency.

## 2. Current State Analysis

| Area / file | Current behaviour | Required change |
|---|---|---|
| `LICENSE` | Verbatim AGPL-3.0 text, no copyright holder | Keep verbatim (GitHub license detection); copyright goes to README/SPDX headers |
| `README.md`, `SPEC.md`, `ARCHITECTURE.md`, `AGENTS.md` | "AGPL-3.0" without only/or-later | State `AGPL-3.0-or-later` + copyright |
| `app/src/**/*.kt` | No license headers | Add 2-line SPDX header |
| `ui/settings/SettingsScreen.kt` | No legal notices | Add About section + navigation callback to licenses |
| `MainActivity.kt` | Routes `main`, `details/{id}`, `settings` | Add `licenses` route |
| APK | Only some AndroidX jars carry `META-INF/**/LICENSE.txt` | Ship license texts in `res/raw/` and display them |

## 3. Alternatives Considered

| Option | Pros | Cons | Decision |
|---|---|---|---|
| A: Hand-maintained notice list + raw license texts | No new dependency; tiny; fully offline | Must be updated when runtime deps change | ✅ chosen |
| B: AboutLibraries / `oss-licenses-plugin` | Auto-generated from Gradle graph | New dependency/plugin (Ask-first); plugin pulls Play Services for UI | ❌ rejected |
| C: Prepend copyright to `LICENSE` | Single place | Can break GitHub/licensee detection | ❌ rejected |

## 4. Technical Design

### Components affected

- `ui/about/OpenSourceNotices.kt` (new): `LicenseKind` (name + raw text resource), `OpenSourceNotice` (name, copyright, license), ordered `OPEN_SOURCE_NOTICES` list (app first), `readLicenseText()`.
- `ui/about/LicensesScreen.kt` (new): Scaffold + list of notices with expandable full license text.
- `ui/settings/SettingsScreen.kt`: About section (copyright, license/no-warranty notice, source URL with **View source code**, **Licenses** button) and `onNavigateToLicenses` parameter.
- `MainActivity.kt`: `licenses` route using the existing lifecycle-guarded navigation helpers.

### Data model & storage changes

None (no Room, DataStore, or file-layout changes).

### API / service / worker contract changes

None. **View source code** fires a user-initiated `ACTION_VIEW` intent; no app network traffic.

### Localization & configuration

- New translatable EN/DE strings: About/Licenses titles, license notice, actions, intro, no-browser message.
- Non-translatable strings (`translatable="false"`): copyright line, source URL, component names, copyright holders, license names. License texts stay in original English.
- No ProGuard changes: raw resources are referenced via `R.raw.*` and survive resource shrinking.

## 5. Implementation Steps

### Phase 1: In-app notices

| # | Step | Files / packages | Verification |
|---|---|---|---|
| 1.1 | Raw license texts + `OpenSourceNotices` model + Robolectric test (AGPL raw text == repo `LICENSE`) | `res/raw/`, `ui/about/`, `test/.../ui/about/` | `testDebugUnitTest --tests "*OpenSourceNoticesTest"` |
| 1.2 | `LicensesScreen`, About section in Settings, `licenses` route, EN/DE strings | `ui/about/`, `ui/settings/`, `MainActivity.kt`, `values*/strings.xml` | compile + lint |
| 1.3 | Compose UI test for About section → Licenses navigation | `androidTest/.../SettingsAndNavigationTest.kt` | `compileDebugAndroidTestKotlin` (run on device when available) |

### Phase 2: Declaration & docs

| # | Step | Files / packages | Verification |
|---|---|---|---|
| 2.1 | SPDX headers in all Kotlin sources | `app/src/**/*.kt` | full build |
| 2.2 | README license section, SPEC (FR-16, AC-16, decision log), ARCHITECTURE, AGENTS.md rule for keeping notices current | docs | review |

## 6. Testing Strategy

- **JVM & Robolectric unit tests:** `OpenSourceNoticesTest` — bundled AGPL text equals repository `LICENSE`; every notice resolves non-blank strings and license text; Apache/BSD texts identify their license; app is listed first under AGPL.
- **Instrumented Compose UI tests:** About section shows copyright and license notice; **Licenses** opens the licenses screen listing third-party components; Back returns to Settings.
- **Manual:** Tap **View source code** on device with and without a browser.
- **Mapping:** AC-16 → `OpenSourceNoticesTest`, `SettingsAndNavigationTest.aboutSectionShowsLegalNoticesAndOpensLicenses`.

## 7. Rollout & Compatibility

- **Build & R8 impact:** ~45 KB of raw text added to the APK; verify with `assembleRelease`.
- **Migration steps:** None.

## 8. Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Third-party list drifts when dependencies change | AGENTS.md rule: update `OPEN_SOURCE_NOTICES` whenever runtime dependencies change |
| Bundled AGPL text drifts from `LICENSE` | Unit test compares them byte-for-byte |

## 9. Open Questions

- [x] AGPL-3.0-only vs. or-later → **or-later** (user decision, 2026-12-18)

## 10. Progress Notes

| Date | Note |
|---|---|
| 2026-12-18 | Plan created from license-handling review; items 1–4 approved. |
