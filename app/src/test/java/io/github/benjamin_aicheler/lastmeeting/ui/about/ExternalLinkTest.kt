// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.ui.about

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import io.github.benjamin_aicheler.lastmeeting.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ExternalLinkTest {

    private val app = RuntimeEnvironment.getApplication()
    private val sourceUrl = app.getString(R.string.source_code_url)

    @Test
    fun opensSourceCodeUrlInViewerWhenOneIsInstalled() {
        shadowOf(app).checkActivities(true)
        val browser = ComponentName("com.example.browser", "com.example.browser.Main")
        shadowOf(app.packageManager).apply {
            addActivityIfNotPresent(browser)
            addIntentFilterForActivity(
                browser,
                IntentFilter(Intent.ACTION_VIEW).apply {
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addDataScheme("https")
                }
            )
        }

        assertTrue(app.openExternalLink(sourceUrl))

        val started = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(sourceUrl, started.dataString)
    }

    @Test
    fun reportsFailureInsteadOfCrashingWhenNoViewerIsInstalled() {
        shadowOf(app).checkActivities(true)

        assertFalse(app.openExternalLink(sourceUrl))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun sourceCodeUrlPointsToPublicHttpsRepository() {
        assertTrue(sourceUrl.startsWith("https://github.com/"))
    }
}
