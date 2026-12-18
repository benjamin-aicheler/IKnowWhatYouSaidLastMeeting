// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.ui.details

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.benjamin_aicheler.lastmeeting.LastMeetingApp
import io.github.benjamin_aicheler.lastmeeting.MainActivity
import io.github.benjamin_aicheler.lastmeeting.R
import io.github.benjamin_aicheler.lastmeeting.data.db.MeetingEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RecordingDeletionTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private lateinit var app: LastMeetingApp
    private var seededMeetingId: Long = 0L
    private lateinit var audioFile: File

    @Before
    fun setUp() {
        app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as LastMeetingApp
        audioFile = File.createTempFile("rec-del-ui-", ".m4a", app.cacheDir).apply { writeText("audio") }
    }

    @After
    fun tearDown() {
        if (seededMeetingId > 0L) {
            runBlocking { app.database.meetingDao().deleteMeeting(seededMeetingId) }
        }
        audioFile.delete()
    }

    @Test
    fun deleteRecordingKeepsMeetingAndTranscriptWhileDisablingTranscribe() {
        dismissConsentNoticeIfVisible()
        val title = "Keep transcript after audio delete"
        seedAndOpen(
            MeetingEntity(
                title = title,
                startTime = System.currentTimeMillis(),
                endTime = System.currentTimeMillis(),
                audioFilePath = audioFile.absolutePath,
                transcript = "Saved transcript text"
            )
        )

        compose.onNodeWithContentDescription(app.getString(R.string.action_delete_recording)).performClick()
        compose.onNodeWithText(app.getString(R.string.confirm_delete_recording)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.action_delete)).performClick()

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(app.getString(R.string.no_audio_recording))
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse(audioFile.exists())
        compose.onNodeWithContentDescription(app.getString(R.string.action_delete_recording)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.action_transcribe)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.action_protocolize)).performScrollTo().assertIsEnabled()
        compose.onNodeWithText("Saved transcript text").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun deleteLastRemainingRecordingWarnsAndNavigatesBackToMain() {
        dismissConsentNoticeIfVisible()
        val title = "Last recording delete"
        seedAndOpen(
            MeetingEntity(
                title = title,
                startTime = System.currentTimeMillis(),
                endTime = System.currentTimeMillis(),
                audioFilePath = audioFile.absolutePath,
                transcript = null,
                protocol = null
            )
        )

        compose.onNodeWithContentDescription(app.getString(R.string.action_delete_recording)).performClick()
        compose.onNodeWithText(app.getString(R.string.confirm_delete_recording_last_item)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.action_delete)).performClick()

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(app.getString(R.string.title_meetings)).fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse(audioFile.exists())
        assertNull(runBlocking { app.database.meetingDao().getMeetingByIdDirect(seededMeetingId) })
        seededMeetingId = 0L
    }

    @Test
    fun deleteLastRemainingTranscriptWarnsAndNavigatesBackToMain() {
        dismissConsentNoticeIfVisible()
        val title = "Last transcript delete"
        seedAndOpen(
            MeetingEntity(
                title = title,
                startTime = System.currentTimeMillis(),
                endTime = System.currentTimeMillis(),
                audioFilePath = null,
                transcript = "Only remaining text",
                protocol = null
            )
        )

        compose.onNodeWithContentDescription(app.getString(R.string.action_delete_transcript))
            .performScrollTo()
            .performClick()
        compose.onNodeWithText(app.getString(R.string.confirm_delete_transcript_last_item)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.action_delete)).performClick()

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(app.getString(R.string.title_meetings)).fetchSemanticsNodes().isNotEmpty()
        }
        assertNull(runBlocking { app.database.meetingDao().getMeetingByIdDirect(seededMeetingId) })
        seededMeetingId = 0L
    }

    private fun seedAndOpen(meeting: MeetingEntity) {
        runBlocking {
            seededMeetingId = app.database.meetingDao().insertMeeting(meeting)
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(meeting.title).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(meeting.title).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(app.getString(R.string.title_meeting_details))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun dismissConsentNoticeIfVisible() {
        val acknowledgeText = app.getString(R.string.consent_notice_acknowledge)
        if (compose.onAllNodesWithText(acknowledgeText).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithText(acknowledgeText).performClick()
        }
    }
}
