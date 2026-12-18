// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.repository

import androidx.room.Room
import io.github.benjamin_aicheler.lastmeeting.LastMeetingApp
import io.github.benjamin_aicheler.lastmeeting.data.db.MeetingDao
import io.github.benjamin_aicheler.lastmeeting.data.db.MeetingDatabase
import io.github.benjamin_aicheler.lastmeeting.data.db.MeetingEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = LastMeetingApp::class, sdk = [34])
class MeetingRepositoryDeleteTest {

    private lateinit var app: LastMeetingApp
    private lateinit var database: MeetingDatabase
    private lateinit var dao: MeetingDao

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as LastMeetingApp
        database = Room.inMemoryDatabaseBuilder(app, MeetingDatabase::class.java).build()
        dao = database.meetingDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun keepsTheMeetingWhenTheAudioFileCannotBeDeleted() = runBlocking {
        val audioFile = File(app.filesDir, "kept.m4a").apply { writeText("audio") }
        val id = dao.insertMeeting(meeting(audioFile))
        val cancelledIds = mutableListOf<Long>()

        val result = repository(
            deleteAudioFile = { false },
            onMeetingDeleted = { cancelledIds += it }
        ).deleteMeeting(id)

        assertTrue(result.isFailure)
        assertNotNull(dao.getMeetingByIdDirect(id))
        assertTrue(audioFile.exists())
        assertTrue(cancelledIds.isEmpty())
    }

    @Test
    fun removesTheMeetingAfterTheAudioFileIsGone() = runBlocking {
        val audioFile = File(app.filesDir, "deleted.m4a").apply { writeText("audio") }
        val id = dao.insertMeeting(meeting(audioFile))
        val cancelledIds = mutableListOf<Long>()

        val result = repository(
            deleteAudioFile = File::delete,
            onMeetingDeleted = { cancelledIds += it }
        ).deleteMeeting(id)

        assertTrue(result.isSuccess)
        assertNull(dao.getMeetingByIdDirect(id))
        assertFalse(audioFile.exists())
        assertTrue(cancelledIds == listOf(id))
    }

    @Test
    fun removesTheMeetingWhenTheAudioFileIsAlreadyGone() = runBlocking {
        val missingFile = File(app.filesDir, "missing.m4a")
        val id = dao.insertMeeting(meeting(missingFile))
        val cancelledIds = mutableListOf<Long>()

        val result = repository(
            deleteAudioFile = File::delete,
            onMeetingDeleted = { cancelledIds += it }
        ).deleteMeeting(id)

        assertTrue(result.isSuccess)
        assertNull(dao.getMeetingByIdDirect(id))
        assertTrue(cancelledIds == listOf(id))
    }

    @Test
    fun removesTheMeetingWhenAudioWasAlreadyDeleted() = runBlocking {
        var deleteFileCalls = 0
        val id = dao.insertMeeting(
            MeetingEntity(
                title = "Text-only meeting",
                startTime = 0L,
                endTime = 1L,
                audioFilePath = null,
                transcript = "Saved transcript",
                protocol = "Saved protocol"
            )
        )
        val cancelledIds = mutableListOf<Long>()

        val result = repository(
            deleteAudioFile = {
                deleteFileCalls++
                true
            },
            onMeetingDeleted = { cancelledIds += it }
        ).deleteMeeting(id)

        assertTrue(result.isSuccess)
        assertNull(dao.getMeetingByIdDirect(id))
        assertEquals(0, deleteFileCalls)
        assertEquals(listOf(id), cancelledIds)
    }

    @Test
    fun deleteRecordingKeepsMeetingAndArtifactsWhileClearingAudioAndCancellingTranscription() = runBlocking {
        val audioFile = File(app.filesDir, "keep-meeting.m4a").apply { writeText("audio") }
        val id = dao.insertMeeting(
            MeetingEntity(
                title = "Kept meeting",
                startTime = 0L,
                endTime = 1L,
                audioFilePath = audioFile.absolutePath,
                transcript = "Saved transcript",
                protocol = "Saved protocol",
                isDamaged = true,
                transcriptError = "Previous error"
            )
        )
        val cancelledTranscripts = mutableListOf<Pair<Long, Long>>()
        val cancelledProtocols = mutableListOf<Pair<Long, Long>>()
        val cancelledMeetings = mutableListOf<Long>()

        val result = repository(
            deleteAudioFile = File::delete,
            onTranscriptDeleted = { mid, gen -> cancelledTranscripts += mid to gen },
            onProtocolDeleted = { mid, gen -> cancelledProtocols += mid to gen },
            onMeetingDeleted = { cancelledMeetings += it }
        ).deleteRecording(id)

        assertTrue(result.isSuccess)
        assertFalse(result.getOrThrow().meetingRemoved)
        assertFalse(audioFile.exists())
        val updated = dao.getMeetingByIdDirect(id)
        assertNotNull(updated)
        assertNull(updated!!.audioFilePath)
        assertFalse(updated.hasAudio)
        assertFalse(updated.isDamaged)
        assertNull(updated.transcriptError)
        assertEquals(1L, updated.transcriptGeneration)
        assertEquals("Saved transcript", updated.transcript)
        assertEquals("Saved protocol", updated.protocol)
        assertEquals(listOf(id to 0L), cancelledTranscripts)
        assertTrue(cancelledProtocols.isEmpty())
        assertTrue(cancelledMeetings.isEmpty())
    }

    @Test
    fun deleteRecordingRemovesMeetingWhenNoTranscriptOrProtocolExists() = runBlocking {
        val audioFile = File(app.filesDir, "last-recording.m4a").apply { writeText("audio") }
        val id = dao.insertMeeting(meeting(audioFile))
        val cancelledTranscripts = mutableListOf<Pair<Long, Long>>()
        val cancelledMeetings = mutableListOf<Long>()

        val result = repository(
            deleteAudioFile = File::delete,
            onTranscriptDeleted = { mid, gen -> cancelledTranscripts += mid to gen },
            onMeetingDeleted = { cancelledMeetings += it }
        ).deleteRecording(id)

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().meetingRemoved)
        assertFalse(audioFile.exists())
        assertNull(dao.getMeetingByIdDirect(id))
        assertTrue(cancelledTranscripts.isEmpty())
        assertEquals(listOf(id), cancelledMeetings)
    }

    @Test
    fun deleteRecordingKeepsAudioReferenceWhenFileCannotBeDeleted() = runBlocking {
        val audioFile = File(app.filesDir, "locked.m4a").apply { writeText("audio") }
        val id = dao.insertMeeting(
            meeting(audioFile).copy(transcript = "Transcript", isDamaged = true)
        )
        val cancelledTranscripts = mutableListOf<Pair<Long, Long>>()
        val cancelledMeetings = mutableListOf<Long>()

        val result = repository(
            deleteAudioFile = { false },
            onTranscriptDeleted = { mid, gen -> cancelledTranscripts += mid to gen },
            onMeetingDeleted = { cancelledMeetings += it }
        ).deleteRecording(id)

        assertTrue(result.isFailure)
        assertTrue(audioFile.exists())
        val kept = dao.getMeetingByIdDirect(id)!!
        assertEquals(audioFile.absolutePath, kept.audioFilePath)
        assertTrue(kept.isDamaged)
        assertEquals(0L, kept.transcriptGeneration)
        assertTrue(cancelledTranscripts.isEmpty())
        assertTrue(cancelledMeetings.isEmpty())
    }

    @Test
    fun deleteTranscriptThenProtocolRemovesMeetingOnceLastArtifactIsDeleted() = runBlocking {
        val id = dao.insertMeeting(
            MeetingEntity(
                title = "No audio meeting",
                startTime = 0L,
                endTime = 1L,
                audioFilePath = null,
                transcript = "Transcript",
                protocol = "Protocol"
            )
        )
        val cancelledTranscripts = mutableListOf<Pair<Long, Long>>()
        val cancelledProtocols = mutableListOf<Pair<Long, Long>>()
        val cancelledMeetings = mutableListOf<Long>()
        val repo = repository(
            deleteAudioFile = File::delete,
            onTranscriptDeleted = { mid, gen -> cancelledTranscripts += mid to gen },
            onProtocolDeleted = { mid, gen -> cancelledProtocols += mid to gen },
            onMeetingDeleted = { cancelledMeetings += it }
        )

        val transcriptResult = repo.deleteTranscript(id)
        assertNotNull(transcriptResult)
        assertFalse(transcriptResult!!.meetingRemoved)
        val afterTranscript = dao.getMeetingByIdDirect(id)!!
        assertNull(afterTranscript.transcript)
        assertEquals("Protocol", afterTranscript.protocol)
        assertEquals(listOf(id to 0L), cancelledTranscripts)
        assertTrue(cancelledMeetings.isEmpty())

        val protocolResult = repo.deleteProtocol(id)
        assertNotNull(protocolResult)
        assertTrue(protocolResult!!.meetingRemoved)
        assertNull(dao.getMeetingByIdDirect(id))
        assertTrue(cancelledProtocols.isEmpty())
        assertEquals(listOf(id), cancelledMeetings)
    }

    @Test
    fun deleteTranscriptRemovesMeetingWhenOnlyTranscriptRemains() = runBlocking {
        val id = dao.insertMeeting(
            MeetingEntity(
                title = "Transcript only",
                startTime = 0L,
                endTime = 1L,
                audioFilePath = null,
                transcript = "Transcript",
                protocol = null
            )
        )
        val cancelledMeetings = mutableListOf<Long>()

        val result = repository(
            deleteAudioFile = File::delete,
            onMeetingDeleted = { cancelledMeetings += it }
        ).deleteTranscript(id)

        assertNotNull(result)
        assertTrue(result!!.meetingRemoved)
        assertNull(dao.getMeetingByIdDirect(id))
        assertEquals(listOf(id), cancelledMeetings)
    }

    private fun repository(
        deleteAudioFile: (File) -> Boolean,
        onTranscriptDeleted: (Long, Long) -> Unit = { _, _ -> },
        onProtocolDeleted: (Long, Long) -> Unit = { _, _ -> },
        onMeetingDeleted: (Long) -> Unit = {}
    ) = MeetingRepository(
        context = app,
        meetingDao = dao,
        settingsRepository = app.settingsRepository,
        deleteAudioFile = deleteAudioFile,
        onTranscriptDeleted = onTranscriptDeleted,
        onProtocolDeleted = onProtocolDeleted,
        onMeetingDeleted = onMeetingDeleted
    )

    private fun meeting(audioFile: File) = MeetingEntity(
        title = "Meeting",
        startTime = 0L,
        endTime = 1L,
        audioFilePath = audioFile.absolutePath
    )
}
