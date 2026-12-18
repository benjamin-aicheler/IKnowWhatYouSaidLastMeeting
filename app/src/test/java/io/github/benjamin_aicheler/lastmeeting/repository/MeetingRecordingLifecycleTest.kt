// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.repository

import androidx.room.Room
import io.github.benjamin_aicheler.lastmeeting.LastMeetingApp
import io.github.benjamin_aicheler.lastmeeting.data.db.MeetingDao
import io.github.benjamin_aicheler.lastmeeting.data.db.MeetingDatabase
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = LastMeetingApp::class, sdk = [34])
class MeetingRecordingLifecycleTest {

    private lateinit var app: LastMeetingApp
    private lateinit var database: MeetingDatabase
    private lateinit var dao: MeetingDao
    private lateinit var repository: MeetingRepository
    private lateinit var recordingsDir: File

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as LastMeetingApp
        database = Room.inMemoryDatabaseBuilder(app, MeetingDatabase::class.java).build()
        dao = database.meetingDao()
        recordingsDir = File(app.filesDir, "recordings-${System.nanoTime()}").apply { mkdirs() }
        repository = MeetingRepository(
            context = app,
            meetingDao = dao,
            settingsRepository = app.settingsRepository,
            recordingsDir = recordingsDir
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun aRunningRecordingStaysOutOfTheMeetingList() = runBlocking {
        val id = repository.startMeeting(recording("running.m4a"), startTime = 1_000L)

        assertTrue(repository.allMeetings.first().isEmpty())
        assertEquals(0L, dao.getMeetingByIdDirect(id)?.endTime ?: -1L)
    }

    @Test
    fun finishingARecordingPublishesIt() = runBlocking {
        val id = repository.startMeeting(recording("finished.m4a"), startTime = 1_000L)

        repository.finishMeeting(id, endTime = 61_000L)

        val meeting = repository.allMeetings.first().single()
        assertEquals(id, meeting.id)
        assertEquals(1_000L, meeting.startTime)
        assertEquals(61_000L, meeting.endTime)
    }

    @Test
    fun reconciliationClosesAnInterruptedRecording() = runBlocking {
        val audioFile = recording("interrupted.m4a")
        audioFile.setLastModified(5_000_000L)
        val id = repository.startMeeting(audioFile, startTime = 1_000L)

        assertEquals(1, repository.reconcileRecordings())

        val meeting = dao.getMeetingByIdDirect(id)
        assertEquals(5_000_000L, meeting?.endTime ?: -1L)
        assertTrue(meeting?.isDamaged == true)
        assertTrue(repository.allMeetings.first().any { it.id == id })
    }

    @Test
    fun reconciliationDropsARecordingWhoseAudioIsGone() = runBlocking {
        val missing = File(recordingsDir, "vanished.m4a")
        val id = repository.startMeeting(missing, startTime = 1_000L)

        assertEquals(1, repository.reconcileRecordings())

        assertNull(dao.getMeetingByIdDirect(id))
        assertTrue(repository.allMeetings.first().isEmpty())
    }

    @Test
    fun reconciliationAdoptsARecordingWithoutARow() = runBlocking {
        val orphan = recording("meeting_20260101_120000.m4a")
        orphan.setLastModified(7_000_000L)

        assertEquals(1, repository.reconcileRecordings())

        val meeting = repository.allMeetings.first().single()
        assertEquals(orphan.absolutePath, meeting.audioFilePath)
        assertEquals(7_000_000L, meeting.startTime)
        assertEquals(7_000_000L, meeting.endTime)
        assertTrue(meeting.isDamaged)
    }

    @Test
    fun reconciliationIsIdempotent() = runBlocking {
        recording("meeting_20260102_120000.m4a")
        repository.startMeeting(recording("interrupted.m4a"), startTime = 1_000L)

        assertEquals(2, repository.reconcileRecordings())
        assertEquals(0, repository.reconcileRecordings())
        assertEquals(2, repository.allMeetings.first().size)
    }

    @Test
    fun reconciliationSkipsRegisteredLiveRecordingWhileRecoveringEarlierSession() = runBlocking {
        val crashedFile = recording("interrupted_prev.m4a").apply { setLastModified(5_000L) }
        val crashedId = repository.startMeeting(crashedFile, startTime = 1_000L)
        val orphanFile = recording("orphan_prev.m4a").apply { setLastModified(6_000L) }

        val liveFile = repository.createRecordingFile(recordingsDir).apply {
            writeText("live audio")
            setLastModified(9_000L)
        }
        val liveId = repository.startMeeting(liveFile, startTime = 8_000L)

        assertEquals(2, repository.reconcileRecordings())

        assertEquals(0L, dao.getMeetingByIdDirect(liveId)?.endTime ?: -1L)
        val visibleDuringRecording = repository.allMeetings.first()
        assertEquals(2, visibleDuringRecording.size)
        assertTrue(visibleDuringRecording.none { it.audioFilePath == liveFile.absolutePath })
        assertEquals(5_000L, dao.getMeetingByIdDirect(crashedId)?.endTime ?: -1L)
        assertTrue(visibleDuringRecording.any { it.audioFilePath == orphanFile.absolutePath })

        repository.finishMeeting(liveId, endTime = 68_000L)

        val visibleAfterStop = repository.allMeetings.first()
        assertEquals(3, visibleAfterStop.size)
        val liveRows = visibleAfterStop.filter { it.audioFilePath == liveFile.absolutePath }
        assertEquals(1, liveRows.size)
        assertEquals(8_000L, liveRows.single().startTime)
        assertEquals(68_000L, liveRows.single().endTime)
    }

    @Test
    fun reconciliationSkipsLiveFileBeforeItsRowIsInserted() = runBlocking {
        val liveFile = repository.createRecordingFile(recordingsDir).apply {
            writeText("live audio")
            setLastModified(10_000L)
        }

        assertEquals(0, repository.reconcileRecordings())
        assertTrue(repository.allMeetings.first().isEmpty())

        val liveId = repository.startMeeting(liveFile, startTime = 9_000L)
        assertTrue(repository.allMeetings.first().isEmpty())

        repository.finishMeeting(liveId, endTime = 70_000L)

        val meetings = repository.allMeetings.first()
        assertEquals(1, meetings.size)
        assertEquals(liveId, meetings.single().id)
        assertEquals(9_000L, meetings.single().startTime)
        assertEquals(70_000L, meetings.single().endTime)
        assertEquals(1, dao.getAllAudioPaths().count { it == liveFile.absolutePath })
    }

    @Test
    fun reconciliationSkipsEmptyFilesAndKeepsNonemptyInterruptedRecordingsDamagedAcrossRepeatedRuns() = runBlocking {
        val emptyOrphan = File(recordingsDir, "empty_orphan.m4a").apply { createNewFile() }
        val emptyInterruptedFile = File(recordingsDir, "empty_interrupted.m4a").apply { createNewFile() }
        val emptyInterruptedId = repository.startMeeting(emptyInterruptedFile, startTime = 1_000L)

        val nonemptyOrphan = recording("nonempty_orphan.m4a").apply { setLastModified(6_000L) }
        val nonemptyInterruptedFile = recording("nonempty_interrupted.m4a").apply { setLastModified(8_000L) }
        val nonemptyInterruptedId = repository.startMeeting(nonemptyInterruptedFile, startTime = 2_000L)

        assertEquals(3, repository.reconcileRecordings())
        assertEquals(0, repository.reconcileRecordings())

        assertNull(dao.getMeetingByIdDirect(emptyInterruptedId))
        val knownPaths = dao.getAllAudioPaths()
        assertTrue(emptyOrphan.absolutePath !in knownPaths)
        assertTrue(emptyInterruptedFile.absolutePath !in knownPaths)

        // Reconciliation never deletes files from storage.
        assertTrue(emptyOrphan.exists())
        assertTrue(emptyInterruptedFile.exists())

        val meetings = repository.allMeetings.first()
        assertEquals(2, meetings.size)
        assertTrue(meetings.all { it.isDamaged })
        assertEquals(
            setOf(nonemptyInterruptedFile.absolutePath, nonemptyOrphan.absolutePath),
            meetings.map { it.audioFilePath }.toSet()
        )

        val adoptedOrphanId = meetings.single { it.audioFilePath == nonemptyOrphan.absolutePath }.id
        assertTrue(repository.deleteMeeting(nonemptyInterruptedId).isSuccess)
        assertTrue(repository.deleteMeeting(adoptedOrphanId).isSuccess)
        assertTrue(repository.allMeetings.first().isEmpty())
    }

    @Test
    fun retryPendingFinalizationsRecoversFailedUpdateWithoutDuplicates() = runBlocking {
        val failUpdates = AtomicBoolean(true)
        val flakyDao = object : MeetingDao by dao {
            override suspend fun finishMeeting(id: Long, endTime: Long, isDamaged: Boolean) {
                if (failUpdates.get()) {
                    throw IOException("SQLite write locked")
                }
                dao.finishMeeting(id, endTime, isDamaged)
            }
        }
        val flakyRepo = MeetingRepository(
            context = app,
            meetingDao = flakyDao,
            settingsRepository = app.settingsRepository,
            recordingsDir = recordingsDir
        )

        val audioFile = recording("pending_update.m4a")
        val rowId = flakyRepo.startMeeting(audioFile, startTime = 10_000L)
        val pending = PendingMeetingFinalization(
            rowId = rowId,
            audioFilePath = audioFile.absolutePath,
            startWallTime = 10_000L,
            endTime = 45_000L,
            isDamaged = false
        )
        flakyRepo.recordPendingFinalization(pending)

        // While DB refuses writes, retry keeps the audio, unfinished row, and pending notice.
        assertFalse(flakyRepo.retryPendingFinalizations())
        assertTrue(audioFile.exists())
        assertEquals(0L, dao.getMeetingByIdDirect(rowId)?.endTime)
        assertTrue(flakyRepo.allMeetings.first().isEmpty())
        assertEquals(listOf(pending), flakyRepo.pendingFinalizations.value)

        // Once DB recovers, even concurrent manual retries publish exactly one undamaged meeting
        // with the original endTime and clear pendingFinalizations.
        failUpdates.set(false)
        val results = listOf(
            async { flakyRepo.retryPendingFinalizations() },
            async { flakyRepo.retryPendingFinalizations() }
        ).awaitAll()
        assertTrue(results.all { it })
        assertTrue(flakyRepo.pendingFinalizations.value.isEmpty())

        val visible = flakyRepo.allMeetings.first()
        assertEquals(1, visible.size)
        val saved = visible.single()
        assertEquals(rowId, saved.id)
        assertEquals(45_000L, saved.endTime)
        assertFalse(saved.isDamaged)
        assertEquals(1, dao.getAllAudioPaths().size)

        // Re-submitting the same pending entry and retrying again must remain idempotent.
        flakyRepo.recordPendingFinalization(pending)
        assertTrue(flakyRepo.retryPendingFinalizations())
        assertTrue(flakyRepo.pendingFinalizations.value.isEmpty())
        assertEquals(1, flakyRepo.allMeetings.first().size)
    }

    @Test
    fun retryPendingFinalizationsWithoutInitialRowIdIsIdempotent() = runBlocking {
        val audioFile = recording("pending_create.m4a")
        val pending = PendingMeetingFinalization(
            rowId = null,
            audioFilePath = audioFile.absolutePath,
            startWallTime = 20_000L,
            endTime = 50_000L,
            isDamaged = true
        )
        repository.recordPendingFinalization(pending)

        assertTrue(repository.retryPendingFinalizations())
        assertTrue(repository.pendingFinalizations.value.isEmpty())

        val first = repository.allMeetings.first().single()
        assertEquals(20_000L, first.startTime)
        assertEquals(50_000L, first.endTime)
        assertTrue(first.isDamaged)

        // Retrying again with the same path cannot insert a second row.
        repository.recordPendingFinalization(pending)
        assertTrue(repository.retryPendingFinalizations())
        assertEquals(1, repository.allMeetings.first().size)
    }

    @Test
    fun reconciliationPreservesFinishedMeetingsWithoutAudioAndStillAdoptsOrphans() = runBlocking {
        val textOnlyId = dao.insertMeeting(
            io.github.benjamin_aicheler.lastmeeting.data.db.MeetingEntity(
                title = "Transcript only",
                startTime = 1_000L,
                endTime = 2_000L,
                audioFilePath = null,
                transcript = "Saved transcript",
                protocol = null
            )
        )
        val orphan = recording("orphan_after_audio_delete.m4a").apply { setLastModified(7_000_000L) }

        assertEquals(1, repository.reconcileRecordings())
        assertEquals(0, repository.reconcileRecordings())

        val kept = dao.getMeetingByIdDirect(textOnlyId)!!
        assertNull(kept.audioFilePath)
        assertEquals("Saved transcript", kept.transcript)
        assertEquals(listOf(orphan.absolutePath), dao.getAllAudioPaths())
        assertEquals(2, repository.allMeetings.first().size)
    }

    private fun recording(name: String): File =
        File(recordingsDir, name).apply { writeText("audio") }
}
