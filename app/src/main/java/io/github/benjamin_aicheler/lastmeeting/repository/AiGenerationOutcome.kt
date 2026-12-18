// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.repository

sealed interface AiGenerationOutcome {
    data class Stored(val text: String) : AiGenerationOutcome
    data object Discarded : AiGenerationOutcome
}
