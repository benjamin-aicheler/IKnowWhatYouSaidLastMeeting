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
            override suspend fun deleteTranscript(id: Long): Long? {
                val gen = realDao.deleteTranscript(id)
                transcriptCommitCompleted.complete(Unit)
                transcriptResume.await()
                return gen
            }

            override suspend fun deleteProtocol(id: Long): Long? {
                val gen = realDao.deleteProtocol(id)
                protocolCommitCompleted.complete(Unit)
                protocolResume.await()
                return gen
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
}
