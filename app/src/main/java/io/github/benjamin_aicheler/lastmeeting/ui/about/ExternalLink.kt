// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.ui.about

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri

/**
 * Opens [url] in an external viewer on explicit user request.
 *
 * Returns `false` instead of crashing on devices without a browser (e.g. kiosk/work profiles), so the
 * caller can show feedback; the URL also stays visible as text for manual copying.
 */
internal fun Context.openExternalLink(url: String): Boolean = try {
    // NEW_TASK keeps this callable from non-Activity contexts and opens the viewer in its own task.
    startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: ActivityNotFoundException) {
    false
}
