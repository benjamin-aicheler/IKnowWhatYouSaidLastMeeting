// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.ui.details

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.benjamin_aicheler.lastmeeting.LastMeetingApp
import io.github.benjamin_aicheler.lastmeeting.R
import io.github.benjamin_aicheler.lastmeeting.data.db.ArtifactDeleteResult
import io.github.benjamin_aicheler.lastmeeting.data.db.MeetingDao
import io.github.benjamin_aicheler.lastmeeting.data.db.MeetingDatabase
import io.github.benjamin_aicheler.lastmeeting.data.db.MeetingEntity
import io.github.benjamin_aicheler.lastmeeting.repository.AiGenerationOutcome
import io.github.benjamin_aicheler.lastmeeting.repository.MeetingRepository
import io.github.benjamin_aicheler.lastmeeting.worker.AiProcessingWorker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = LastMeetingApp::class, sdk = [34])
class MeetingDetailsViewModelDeletionTest {

    private lateinit var app: LastMeetingApp
    private lateinit var database: MeetingDatabase
    private lateinit var previousRepository: MeetingRepository
    private lateinit var workManager: WorkManager
    private val viewModelStore = ViewModelStore()

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as LastMeetingApp
        previousRepository = app.meetingRepository
        database = Room.inMemoryDatabaseBuilder(app, MeetingDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .setTaskExecutor(SynchronousExecutor())
                .setWorkerFactory(object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters
                    ) = object : Worker(appContext, workerParameters) {
                        override fun doWork() = Result.success()
                    }
                })
                .build()
        )
        workManager = WorkManager.getInstance(app)
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        app.meetingRepository = previousRepository
        database.close()
        WorkManagerTestInitHelper.closeWorkDatabase()
    }

    @Test
    fun deleteMeetingCancelsBothAiTasksForTargetMeetingOnly() = runBlocking {
        val dao = database.meetingDao()
        val fileA = File.createTempFile("del-a-", ".m4a", app.filesDir).apply { writeText("audioA") }
        val fileB = File.createTempFile("del-b-", ".m4a", app.filesDir).apply { writeText("audioB") }
        try {
            app.meetingRepository = MeetingRepository(
                context = app,
                meetingDao = dao,
                settingsRepository = app.settingsRepository,
                deleteAudioFile = File::delete
            )
            val idA = dao.insertMeeting(
                MeetingEntity(
                    title = "Meeting A",
                    startTime = 1L,
                    endTime = 2L,
                    audioFilePath = fileA.absolutePath,
                    transcript = "Transcript A"
                )
            )
            val idB = dao.insertMeeting(
                MeetingEntity(
                    title = "Meeting B",
                    startTime = 3L,
                    endTime = 4L,
                    audioFilePath = fileB.absolutePath,
                    transcript = "Transcript B"
                )
            )

            AiProcessingWorker.enqueue(app, idA, AiProcessingWorker.TASK_TRANSCRIBE, 0L, 0L).result.get()
            AiProcessingWorker.enqueue(app, idA, AiProcessingWorker.TASK_PROTOCOLIZE, 0L, 0L).result.get()
            AiProcessingWorker.enqueue(app, idB, AiProcessingWorker.TASK_TRANSCRIBE, 0L, 0L).result.get()
            AiProcessingWorker.enqueue(app, idB, AiProcessingWorker.TASK_PROTOCOLIZE, 0L, 0L).result.get()

            val viewModel = MeetingDetailsViewModel(app, idA).also { viewModelStore.put("a", it) }
            val eventDeferred = CompletableDeferred<DetailsUiEvent>()
            val collector = launch(Dispatchers.Main.immediate) {
                viewModel.eventFlow.collect { eventDeferred.complete(it) }
            }
            shadowOf(Looper.getMainLooper()).idle()

            viewModel.deleteMeeting()
            withTimeout(5_000) {
                while (!eventDeferred.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            val event = eventDeferred.await()
            collector.cancel()

            assertNull(dao.getMeetingByIdDirect(idA))
            assertNotNull(dao.getMeetingByIdDirect(idB))
            assertEquals(DetailsUiEvent.MeetingDeleted, event)

            assertEquals(
                WorkInfo.State.CANCELLED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(idA, AiProcessingWorker.TASK_TRANSCRIBE))
                    .get().single().state
            )
            assertEquals(
                WorkInfo.State.CANCELLED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(idA, AiProcessingWorker.TASK_PROTOCOLIZE))
                    .get().single().state
            )
            assertEquals(
                WorkInfo.State.ENQUEUED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(idB, AiProcessingWorker.TASK_TRANSCRIBE))
                    .get().single().state
            )
            assertEquals(
                WorkInfo.State.ENQUEUED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(idB, AiProcessingWorker.TASK_PROTOCOLIZE))
                    .get().single().state
            )
        } finally {
            fileA.delete()
            fileB.delete()
        }
    }

    @Test
    fun failedAudioDeleteKeepsMeetingAndExistingAiWork() = runBlocking {
        val dao = database.meetingDao()
        val fileA = File.createTempFile("del-fail-", ".m4a", app.filesDir).apply { writeText("audioA") }
        try {
            app.meetingRepository = MeetingRepository(
                context = app,
                meetingDao = dao,
                settingsRepository = app.settingsRepository,
                deleteAudioFile = { false }
            )
            val id = dao.insertMeeting(
                MeetingEntity(
                    title = "Protected meeting",
                    startTime = 1L,
                    endTime = 2L,
                    audioFilePath = fileA.absolutePath,
                    transcript = "Transcript"
                )
            )
            AiProcessingWorker.enqueue(app, id, AiProcessingWorker.TASK_TRANSCRIBE, 0L, 0L).result.get()

            val viewModel = MeetingDetailsViewModel(app, id).also { viewModelStore.put("fail", it) }
            val eventDeferred = CompletableDeferred<DetailsUiEvent>()
            val collector = launch(Dispatchers.Main.immediate) {
                viewModel.eventFlow.collect { eventDeferred.complete(it) }
            }
            shadowOf(Looper.getMainLooper()).idle()

            viewModel.deleteMeeting()
            withTimeout(5_000) {
                while (!eventDeferred.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            val event = eventDeferred.await()
            collector.cancel()

            assertNotNull(dao.getMeetingByIdDirect(id))
            assertEquals(
                WorkInfo.State.ENQUEUED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(id, AiProcessingWorker.TASK_TRANSCRIBE))
                    .get().single().state
            )
            assertEquals(DetailsUiEvent.ShowToast::class, event::class)
        } finally {
            fileA.delete()
        }
    }

    @Test
    fun deleteMeetingCancelsAiWorkWhenViewModelClearedAfterCommit() = runBlocking {
        val realDao = database.meetingDao()
        val commitCompleted = CompletableDeferred<Unit>()
        val resumeAfterClear = CompletableDeferred<Unit>()
        val pausingDao = object : MeetingDao by realDao {
            override suspend fun deleteMeeting(id: Long) {
                realDao.deleteMeeting(id)
                commitCompleted.complete(Unit)
                resumeAfterClear.await()
            }
        }
        val fileA = File.createTempFile("del-clear-a-", ".m4a", app.filesDir).apply { writeText("audioA") }
        val fileB = File.createTempFile("del-clear-b-", ".m4a", app.filesDir).apply { writeText("audioB") }
        try {
            app.meetingRepository = MeetingRepository(
                context = app,
                meetingDao = pausingDao,
                settingsRepository = app.settingsRepository,
                deleteAudioFile = File::delete
            )
            val idA = realDao.insertMeeting(
                MeetingEntity(
                    title = "Meeting A",
                    startTime = 1L,
                    endTime = 2L,
                    audioFilePath = fileA.absolutePath,
                    transcript = "Transcript A"
                )
            )
            val idB = realDao.insertMeeting(
                MeetingEntity(
                    title = "Meeting B",
                    startTime = 3L,
                    endTime = 4L,
                    audioFilePath = fileB.absolutePath,
                    transcript = "Transcript B"
                )
            )

            AiProcessingWorker.enqueue(app, idA, AiProcessingWorker.TASK_TRANSCRIBE, 0L, 0L).result.get()
            AiProcessingWorker.enqueue(app, idA, AiProcessingWorker.TASK_PROTOCOLIZE, 0L, 0L).result.get()
            AiProcessingWorker.enqueue(app, idB, AiProcessingWorker.TASK_TRANSCRIBE, 0L, 0L).result.get()
            AiProcessingWorker.enqueue(app, idB, AiProcessingWorker.TASK_PROTOCOLIZE, 0L, 0L).result.get()

            val viewModel = MeetingDetailsViewModel(app, idA).also { viewModelStore.put("clear-a", it) }
            shadowOf(Looper.getMainLooper()).idle()

            viewModel.deleteMeeting()
            withTimeout(5_000) {
                while (!commitCompleted.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }

            // Simulate leaving the details screen after the DB row deletion commits
            // but before the ViewModel coroutine resumes.
            viewModelStore.clear()
            shadowOf(Looper.getMainLooper()).idle()
            resumeAfterClear.complete(Unit)

            withTimeout(5_000) {
                while (
                    workManager.getWorkInfosByTag(AiProcessingWorker.workTag(idA, AiProcessingWorker.TASK_TRANSCRIBE))
                        .get().single().state != WorkInfo.State.CANCELLED ||
                    workManager.getWorkInfosByTag(AiProcessingWorker.workTag(idA, AiProcessingWorker.TASK_PROTOCOLIZE))
                        .get().single().state != WorkInfo.State.CANCELLED
                ) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }

            assertFalse(fileA.exists())
            assertNull(realDao.getMeetingByIdDirect(idA))
            assertNotNull(realDao.getMeetingByIdDirect(idB))
            assertEquals(
                Result.success(AiGenerationOutcome.Discarded),
                app.meetingRepository.transcribeMeeting(idA, 0L, 0L)
            )
            assertEquals(
                Result.success(AiGenerationOutcome.Discarded),
                app.meetingRepository.protocolizeMeeting(idA, 0L, 0L)
            )
            assertNull(realDao.getMeetingByIdDirect(idA))
            assertEquals(
                WorkInfo.State.ENQUEUED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(idB, AiProcessingWorker.TASK_TRANSCRIBE))
                    .get().single().state
            )
            assertEquals(
                WorkInfo.State.ENQUEUED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(idB, AiProcessingWorker.TASK_PROTOCOLIZE))
                    .get().single().state
            )
        } finally {
            resumeAfterClear.complete(Unit)
            fileA.delete()
            fileB.delete()
        }
    }

    @Test
    fun deleteTranscriptAndProtocolCancelWorkWhenViewModelClearedAfterCommit() = runBlocking {
        val realDao = database.meetingDao()
        val transcriptCommitCompleted = CompletableDeferred<Unit>()
        val transcriptResume = CompletableDeferred<Unit>()
        val protocolCommitCompleted = CompletableDeferred<Unit>()
        val protocolResume = CompletableDeferred<Unit>()
        val pausingDao = object : MeetingDao by realDao {
            override suspend fun deleteTranscript(id: Long): ArtifactDeleteResult? {
                val result = realDao.deleteTranscript(id)
                transcriptCommitCompleted.complete(Unit)
                transcriptResume.await()
                return result
            }

            override suspend fun deleteProtocol(id: Long): ArtifactDeleteResult? {
                val result = realDao.deleteProtocol(id)
                protocolCommitCompleted.complete(Unit)
                protocolResume.await()
                return result
            }
        }
        val fileA = File.createTempFile("del-tp-", ".m4a", app.filesDir).apply { writeText("audio") }
        try {
            app.meetingRepository = MeetingRepository(
                context = app,
                meetingDao = pausingDao,
                settingsRepository = app.settingsRepository,
                deleteAudioFile = File::delete
            )
            val id = realDao.insertMeeting(
                MeetingEntity(
                    title = "Meeting TP",
                    startTime = 1L,
                    endTime = 2L,
                    audioFilePath = fileA.absolutePath,
                    transcript = "Transcript",
                    protocol = "Protocol"
                )
            )
            AiProcessingWorker.enqueue(app, id, AiProcessingWorker.TASK_TRANSCRIBE, 0L, 0L).result.get()
            AiProcessingWorker.enqueue(app, id, AiProcessingWorker.TASK_PROTOCOLIZE, 0L, 0L).result.get()

            val vm1 = MeetingDetailsViewModel(app, id).also { viewModelStore.put("tp-1", it) }
            shadowOf(Looper.getMainLooper()).idle()
            vm1.deleteTranscript()
            withTimeout(5_000) {
                while (!transcriptCommitCompleted.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            viewModelStore.clear()
            shadowOf(Looper.getMainLooper()).idle()
            transcriptResume.complete(Unit)

            withTimeout(5_000) {
                while (
                    workManager.getWorkInfosByTag(AiProcessingWorker.workTag(id, AiProcessingWorker.TASK_TRANSCRIBE))
                        .get().single().state != WorkInfo.State.CANCELLED
                ) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }

            val vm2 = MeetingDetailsViewModel(app, id).also { viewModelStore.put("tp-2", it) }
            shadowOf(Looper.getMainLooper()).idle()
            vm2.deleteProtocol()
            withTimeout(5_000) {
                while (!protocolCommitCompleted.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            viewModelStore.clear()
            shadowOf(Looper.getMainLooper()).idle()
            protocolResume.complete(Unit)

            withTimeout(5_000) {
                while (
                    workManager.getWorkInfosByTag(AiProcessingWorker.workTag(id, AiProcessingWorker.TASK_PROTOCOLIZE))
                        .get().single().state != WorkInfo.State.CANCELLED
                ) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
        } finally {
            transcriptResume.complete(Unit)
            protocolResume.complete(Unit)
            fileA.delete()
        }
    }

    @Test
    fun deleteRecordingCancelsOnlyTranscriptionWhenTranscriptExistsAndKeepsMeeting() = runBlocking {
        val dao = database.meetingDao()
        val fileA = File.createTempFile("del-rec-keep-", ".m4a", app.filesDir).apply { writeText("audioA") }
        try {
            app.meetingRepository = MeetingRepository(
                context = app,
                meetingDao = dao,
                settingsRepository = app.settingsRepository,
                deleteAudioFile = File::delete
            )
            val id = dao.insertMeeting(
                MeetingEntity(
                    title = "Meeting with transcript",
                    startTime = 1L,
                    endTime = 2L,
                    audioFilePath = fileA.absolutePath,
                    transcript = "Saved transcript",
                    isDamaged = true
                )
            )
            AiProcessingWorker.enqueue(app, id, AiProcessingWorker.TASK_TRANSCRIBE, 0L, 0L).result.get()
            AiProcessingWorker.enqueue(app, id, AiProcessingWorker.TASK_PROTOCOLIZE, 0L, 0L).result.get()

            val viewModel = MeetingDetailsViewModel(app, id).also { viewModelStore.put("rec-keep", it) }
            val eventDeferred = CompletableDeferred<DetailsUiEvent>()
            val collector = launch(Dispatchers.Main.immediate) {
                viewModel.eventFlow.collect { eventDeferred.complete(it) }
            }
            shadowOf(Looper.getMainLooper()).idle()

            viewModel.deleteRecording()
            withTimeout(5_000) {
                while (!eventDeferred.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            val event = eventDeferred.await()
            collector.cancel()

            assertFalse(fileA.exists())
            val updated = dao.getMeetingByIdDirect(id)!!
            assertNull(updated.audioFilePath)
            assertFalse(updated.isDamaged)
            assertEquals("Saved transcript", updated.transcript)
            assertFalse(viewModel.pendingDeleteExit.value)
            assertEquals(DetailsUiEvent.ShowToast::class, event::class)
            assertEquals(
                WorkInfo.State.CANCELLED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(id, AiProcessingWorker.TASK_TRANSCRIBE))
                    .get().single().state
            )
            assertEquals(
                WorkInfo.State.ENQUEUED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(id, AiProcessingWorker.TASK_PROTOCOLIZE))
                    .get().single().state
            )
        } finally {
            fileA.delete()
        }
    }

    @Test
    fun deleteRecordingRemovesMeetingAndTriggersExitWhenNoTranscriptOrProtocolExists() = runBlocking {
        val dao = database.meetingDao()
        val fileA = File.createTempFile("del-rec-last-", ".m4a", app.filesDir).apply { writeText("audioA") }
        try {
            app.meetingRepository = MeetingRepository(
                context = app,
                meetingDao = dao,
                settingsRepository = app.settingsRepository,
                deleteAudioFile = File::delete
            )
            val id = dao.insertMeeting(
                MeetingEntity(
                    title = "Recording only",
                    startTime = 1L,
                    endTime = 2L,
                    audioFilePath = fileA.absolutePath,
                    transcript = null,
                    protocol = null
                )
            )
            AiProcessingWorker.enqueue(app, id, AiProcessingWorker.TASK_TRANSCRIBE, 0L, 0L).result.get()
            AiProcessingWorker.enqueue(app, id, AiProcessingWorker.TASK_PROTOCOLIZE, 0L, 0L).result.get()

            val viewModel = MeetingDetailsViewModel(app, id).also { viewModelStore.put("rec-last", it) }
            val eventDeferred = CompletableDeferred<DetailsUiEvent>()
            val collector = launch(Dispatchers.Main.immediate) {
                viewModel.eventFlow.collect { eventDeferred.complete(it) }
            }
            shadowOf(Looper.getMainLooper()).idle()

            viewModel.deleteRecording()
            withTimeout(5_000) {
                while (!eventDeferred.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            val event = eventDeferred.await()
            collector.cancel()

            assertFalse(fileA.exists())
            assertNull(dao.getMeetingByIdDirect(id))
            assertEquals(DetailsUiEvent.MeetingDeleted, event)
            assertEquals(true, viewModel.pendingDeleteExit.value)
            assertEquals(
                WorkInfo.State.CANCELLED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(id, AiProcessingWorker.TASK_TRANSCRIBE))
                    .get().single().state
            )
            assertEquals(
                WorkInfo.State.CANCELLED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(id, AiProcessingWorker.TASK_PROTOCOLIZE))
                    .get().single().state
            )
        } finally {
            fileA.delete()
        }
    }

    @Test
    fun deleteLastRemainingTranscriptAndProtocolTriggerPendingDeleteExit() = runBlocking {
        val dao = database.meetingDao()
        app.meetingRepository = MeetingRepository(
            context = app,
            meetingDao = dao,
            settingsRepository = app.settingsRepository,
            deleteAudioFile = File::delete
        )

        val transcriptOnlyId = dao.insertMeeting(
            MeetingEntity(
                title = "Transcript only",
                startTime = 1L,
                endTime = 2L,
                audioFilePath = null,
                transcript = "Only transcript",
                protocol = null
            )
        )
        AiProcessingWorker.enqueue(app, transcriptOnlyId, AiProcessingWorker.TASK_PROTOCOLIZE, 0L, 0L).result.get()
        val vmTranscript = MeetingDetailsViewModel(app, transcriptOnlyId).also { viewModelStore.put("last-t", it) }
        val eventT = CompletableDeferred<DetailsUiEvent>()
        val collectorT = launch(Dispatchers.Main.immediate) {
            vmTranscript.eventFlow.collect { eventT.complete(it) }
        }
        shadowOf(Looper.getMainLooper()).idle()
        vmTranscript.deleteTranscript()
        withTimeout(5_000) {
            while (!eventT.isCompleted) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        collectorT.cancel()
        assertNull(dao.getMeetingByIdDirect(transcriptOnlyId))
        assertEquals(DetailsUiEvent.MeetingDeleted, eventT.await())
        assertEquals(true, vmTranscript.pendingDeleteExit.value)
        assertEquals(
            WorkInfo.State.CANCELLED,
            workManager.getWorkInfosByTag(AiProcessingWorker.workTag(transcriptOnlyId, AiProcessingWorker.TASK_PROTOCOLIZE))
                .get().single().state
        )

        val protocolOnlyId = dao.insertMeeting(
            MeetingEntity(
                title = "Protocol only",
                startTime = 3L,
                endTime = 4L,
                audioFilePath = null,
                transcript = null,
                protocol = "Only protocol"
            )
        )
        val vmProtocol = MeetingDetailsViewModel(app, protocolOnlyId).also { viewModelStore.put("last-p", it) }
        val eventP = CompletableDeferred<DetailsUiEvent>()
        val collectorP = launch(Dispatchers.Main.immediate) {
            vmProtocol.eventFlow.collect { eventP.complete(it) }
        }
        shadowOf(Looper.getMainLooper()).idle()
        vmProtocol.deleteProtocol()
        withTimeout(5_000) {
            while (!eventP.isCompleted) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        collectorP.cancel()
        assertNull(dao.getMeetingByIdDirect(protocolOnlyId))
        assertEquals(DetailsUiEvent.MeetingDeleted, eventP.await())
        assertEquals(true, vmProtocol.pendingDeleteExit.value)
    }

    @Test
    fun failedRecordingDeleteKeepsMeetingAndExistingAiWork() = runBlocking {
        val dao = database.meetingDao()
        val fileA = File.createTempFile("del-rec-fail-", ".m4a", app.filesDir).apply { writeText("audioA") }
        try {
            app.meetingRepository = MeetingRepository(
                context = app,
                meetingDao = dao,
                settingsRepository = app.settingsRepository,
                deleteAudioFile = { false }
            )
            val id = dao.insertMeeting(
                MeetingEntity(
                    title = "Protected audio",
                    startTime = 1L,
                    endTime = 2L,
                    audioFilePath = fileA.absolutePath,
                    transcript = "Transcript"
                )
            )
            AiProcessingWorker.enqueue(app, id, AiProcessingWorker.TASK_TRANSCRIBE, 0L, 0L).result.get()

            val viewModel = MeetingDetailsViewModel(app, id).also { viewModelStore.put("rec-fail", it) }
            val eventDeferred = CompletableDeferred<DetailsUiEvent>()
            val collector = launch(Dispatchers.Main.immediate) {
                viewModel.eventFlow.collect { eventDeferred.complete(it) }
            }
            shadowOf(Looper.getMainLooper()).idle()

            viewModel.deleteRecording()
            withTimeout(5_000) {
                while (!eventDeferred.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            val event = eventDeferred.await()
            collector.cancel()

            assertEquals(fileA.absolutePath, dao.getMeetingByIdDirect(id)?.audioFilePath)
            assertFalse(viewModel.pendingDeleteExit.value)
            assertEquals(DetailsUiEvent.ShowToast::class, event::class)
            assertEquals(
                WorkInfo.State.ENQUEUED,
                workManager.getWorkInfosByTag(AiProcessingWorker.workTag(id, AiProcessingWorker.TASK_TRANSCRIBE))
                    .get().single().state
            )
        } finally {
            fileA.delete()
        }
    }

    @Test
    fun concurrentDeleteMeetingDuringDeleteRecordingIsIgnored() = runBlocking {
        val realDao = database.meetingDao()
        val recordingDeleteStarted = CompletableDeferred<Unit>()
        val resumeRecordingDelete = CompletableDeferred<Unit>()
        val deleteMeetingCalls = AtomicInteger(0)
        val pausingDao = object : MeetingDao by realDao {
            override suspend fun deleteRecording(id: Long): ArtifactDeleteResult? {
                recordingDeleteStarted.complete(Unit)
                resumeRecordingDelete.await()
                return realDao.deleteRecording(id)
            }

            override suspend fun deleteMeeting(id: Long) {
                deleteMeetingCalls.incrementAndGet()
                realDao.deleteMeeting(id)
            }
        }
        val fileA = File.createTempFile("del-race-rec-", ".m4a", app.filesDir).apply { writeText("audioA") }
        try {
            app.meetingRepository = MeetingRepository(
                context = app,
                meetingDao = pausingDao,
                settingsRepository = app.settingsRepository,
                deleteAudioFile = File::delete
            )
            val id = realDao.insertMeeting(
                MeetingEntity(
                    title = "Concurrent delete meeting",
                    startTime = 1L,
                    endTime = 2L,
                    audioFilePath = fileA.absolutePath,
                    transcript = "Saved transcript"
                )
            )
            val viewModel = MeetingDetailsViewModel(app, id).also { viewModelStore.put("race-rec", it) }
            val events = mutableListOf<DetailsUiEvent>()
            val collector = launch(Dispatchers.Main.immediate) {
                viewModel.eventFlow.collect { events += it }
            }
            shadowOf(Looper.getMainLooper()).idle()

            viewModel.deleteRecording()
            withTimeout(5_000) {
                while (!recordingDeleteStarted.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }

            // While deleteRecording is in flight, a concurrent deleteMeeting must be ignored.
            viewModel.deleteMeeting()
            shadowOf(Looper.getMainLooper()).idle()
            resumeRecordingDelete.complete(Unit)

            withTimeout(5_000) {
                while (events.isEmpty()) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            delay(50)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, deleteMeetingCalls.get())
            assertEquals(
                listOf(DetailsUiEvent.ShowToast(app.getString(R.string.msg_recording_deleted))),
                events
            )
            assertFalse(viewModel.pendingDeleteExit.value)
            val kept = realDao.getMeetingByIdDirect(id)
            assertNotNull(kept)
            assertNull(kept!!.audioFilePath)
            assertEquals("Saved transcript", kept.transcript)

            // Once deleteRecording finishes without removing the meeting, deleteMeeting works again.
            viewModel.deleteMeeting()
            withTimeout(5_000) {
                while (events.size < 2) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            collector.cancel()

            assertEquals(1, deleteMeetingCalls.get())
            assertEquals(DetailsUiEvent.MeetingDeleted, events.last())
            assertEquals(true, viewModel.pendingDeleteExit.value)
            assertNull(realDao.getMeetingByIdDirect(id))
        } finally {
            resumeRecordingDelete.complete(Unit)
            fileA.delete()
        }
    }

    @Test
    fun duplicateDeleteTranscriptOnLastItemDoesNotEmitSpuriousToast() = runBlocking {
        val realDao = database.meetingDao()
        val transcriptDeleteStarted = CompletableDeferred<Unit>()
        val resumeTranscriptDelete = CompletableDeferred<Unit>()
        val missingDeleteCompleted = CompletableDeferred<Unit>()
        val deleteTranscriptCalls = AtomicInteger(0)
        val pausingDao = object : MeetingDao by realDao {
            override suspend fun deleteTranscript(id: Long): ArtifactDeleteResult? {
                val callNumber = deleteTranscriptCalls.incrementAndGet()
                if (callNumber == 1) {
                    transcriptDeleteStarted.complete(Unit)
                    resumeTranscriptDelete.await()
                }
                return realDao.deleteTranscript(id).also { result ->
                    if (result == null) {
                        missingDeleteCompleted.complete(Unit)
                    }
                }
            }
        }
        try {
            app.meetingRepository = MeetingRepository(
                context = app,
                meetingDao = pausingDao,
                settingsRepository = app.settingsRepository,
                deleteAudioFile = File::delete
            )
            val id = realDao.insertMeeting(
                MeetingEntity(
                    title = "Last transcript meeting",
                    startTime = 1L,
                    endTime = 2L,
                    audioFilePath = null,
                    transcript = "Only transcript",
                    protocol = null
                )
            )
            val viewModel = MeetingDetailsViewModel(app, id).also { viewModelStore.put("dup-t", it) }
            val events = mutableListOf<DetailsUiEvent>()
            val collector = launch(Dispatchers.Main.immediate) {
                viewModel.eventFlow.collect { events += it }
            }
            shadowOf(Looper.getMainLooper()).idle()

            viewModel.deleteTranscript()
            withTimeout(5_000) {
                while (!transcriptDeleteStarted.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }

            // Duplicate tap while the first deletion is in flight.
            viewModel.deleteTranscript()
            shadowOf(Looper.getMainLooper()).idle()
            resumeTranscriptDelete.complete(Unit)

            withTimeout(5_000) {
                while (events.isEmpty()) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }

            // Another tap after meeting removal must also stay a no-op.
            viewModel.deleteTranscript()
            delay(50)
            shadowOf(Looper.getMainLooper()).idle()
            collector.cancel()

            assertEquals(1, deleteTranscriptCalls.get())
            assertEquals(listOf(DetailsUiEvent.MeetingDeleted), events)
            assertEquals(true, viewModel.pendingDeleteExit.value)
            assertNull(realDao.getMeetingByIdDirect(id))

            // If the row was already removed externally, deleteTranscript returning null emits no toast.
            val missingId = realDao.insertMeeting(
                MeetingEntity(
                    title = "Already gone",
                    startTime = 3L,
                    endTime = 4L,
                    audioFilePath = null,
                    transcript = "Only transcript",
                    protocol = null
                )
            )
            realDao.deleteMeeting(missingId)
            val missingVm = MeetingDetailsViewModel(app, missingId).also { viewModelStore.put("missing-t", it) }
            val missingEvents = mutableListOf<DetailsUiEvent>()
            val missingCollector = launch(Dispatchers.Main.immediate) {
                missingVm.eventFlow.collect { missingEvents += it }
            }
            shadowOf(Looper.getMainLooper()).idle()

            missingVm.deleteTranscript()
            withTimeout(5_000) {
                while (!missingDeleteCompleted.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            delay(50)
            shadowOf(Looper.getMainLooper()).idle()
            missingCollector.cancel()

            assertEquals(emptyList<DetailsUiEvent>(), missingEvents)
            assertFalse(missingVm.pendingDeleteExit.value)
        } finally {
            resumeTranscriptDelete.complete(Unit)
        }
    }
}
