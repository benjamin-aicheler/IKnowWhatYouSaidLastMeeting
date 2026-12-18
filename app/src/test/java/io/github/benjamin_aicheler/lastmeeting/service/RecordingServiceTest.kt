// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.service

import android.Manifest
import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.media.MediaRecorder
import android.os.Looper
import io.github.benjamin_aicheler.lastmeeting.R
import io.github.benjamin_aicheler.lastmeeting.repository.PendingMeetingFinalization
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [26, 34])
class RecordingServiceTest {
    private lateinit var controller: ServiceController<RecordingService>
    private lateinit var service: RecordingService
    private lateinit var recorder: FakeRecorder
    private var factoryCalls = 0

    @Before
    fun setUp() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        controller = Robolectric.buildService(RecordingService::class.java).create()
        service = controller.get()
        recorder = FakeRecorder()
        service.recorderFactory = {
            factoryCalls++
            val notification = checkNotNull(shadowOf(service).lastForegroundNotification) {
                "Foreground promotion must precede recorder creation"
            }
            assertEquals(service.getString(R.string.recording_preparing),
                notification.extras.getString(Notification.EXTRA_TITLE))
            recorder
        }
    }

    @After
    fun tearDown() {
        controller.destroy()
    }

    @Test
    fun configurationFailureReleasesRecorderAndDiscardsPartialFile() = assertStartupFailure("configure")

    @Test
    fun prepareFailureReleasesRecorderAndDiscardsPartialFile() = assertStartupFailure("prepare")

    @Test
    fun startFailureReleasesRecorderAndDiscardsPartialFile() = assertStartupFailure("start")

    @Test
    fun releaseFailureDoesNotPreventStartupCleanup() {
        recorder.failRelease = true
        assertStartupFailure("prepare")
    }

    @Test
    fun recorderConstructionFailureStopsForegroundService() {
        service.recorderFactory = { throw IOException("recorder unavailable") }
        startCommand()
        assertFailedStart()
        assertTrue(File(service.filesDir, "recordings").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun directoryCreationFailureStopsForegroundService() {
        File(service.filesDir, "recordings").writeText("not a directory")
        startCommand()
        assertFailedStart()
        assertEquals(0, factoryCalls)
    }

    @Test
    fun missingPermissionStopsServiceWithoutCreatingRecorder() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO)
        startCommand()
        assertFailedStart(R.string.msg_recording_permission_required)
        assertEquals(0, factoryCalls)
    }

    @Test
    fun foregroundPromotionFailureStopsServiceWithoutCreatingRecorder() {
        shadowOf(service).setThrowInStartForeground(SecurityException("permission revoked"))
        startCommand()
        assertFailedStart(R.string.msg_recording_permission_required)
        assertEquals(0, factoryCalls)
    }

    @Test
    @Config(sdk = [34])
    fun backgroundStartRestrictionStopsServiceWithoutCreatingRecorder() {
        shadowOf(service).setThrowInStartForeground(ForegroundServiceStartNotAllowedException("background start"))
        startCommand()
        assertFailedStart()
        assertEquals(0, factoryCalls)
    }

    @Test
    fun failedStartCanBeRetriedOnTheSameBoundService() {
        assertStartupFailure("prepare")
        recorder = FakeRecorder()
        startCommand()
        assertTrue(service.isRecording.value)
        assertNull(service.startupError.value)
        assertTrue(recorder.outputFile!!.exists())
        val notification = service.getSystemService(NotificationManager::class.java)
            .activeNotifications.single().notification
        assertEquals(service.getString(R.string.recording_in_progress),
            notification.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun duplicateStartDoesNotCreateAnotherRecorderOrFile() {
        startCommand()
        val firstFile = recorder.outputFile
        startCommand()
        assertEquals(1, factoryCalls)
        assertEquals(1, recorder.startCalls)
        assertEquals(firstFile, runBlocking { service.stopRecording() })
        assertEquals(1, recorder.releaseCalls)
        assertFalse(service.isRecording.value)
    }

    @Test
    fun releasesTheRecorderWhenStopThrows() = runBlocking {
        val store = FakeMeetingStore()
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        startCommand()
        recorder.failAt = "stop"

        service.stopRecording()

        // A failing stop() must not leave the native recorder and the microphone allocated.
        assertEquals(1, recorder.releaseCalls)
        assertFalse(service.isRecording.value)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(listOf(1L), store.damagedIds)
    }

    @Test
    fun idleStopCommandStopsTheService() {
        startCommand(RecordingService.ACTION_STOP_RECORDING)
        // The stop request runs in the service scope, so the main looper has to drain first.
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(service.isRecording.value)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertNull(shadowOf(service).lastForegroundNotification)
        assertTrue(service.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
    }

    @Test
    fun failedStartupPreservesExistingRecordings() {
        val directory = File(service.filesDir, "recordings").apply { mkdirs() }
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val existing = File(directory, "meeting_$timestamp.m4a").apply { writeText("existing audio") }
        recorder.failAt = "start"
        startCommand()
        assertFailedStart()
        assertEquals("existing audio", existing.readText())
        assertEquals(listOf(existing), directory.listFiles()!!.toList())
    }

    @Test
    fun startDuringStopFinalizationIsRejectedAndNextSessionSucceedsAfterStopCompletes() = runBlocking {
        val store = FakeMeetingStore()
        val persistenceScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = persistenceScope

        val stopEntered = CountDownLatch(1)
        val allowStopFinish = CountDownLatch(1)
        val recorderA = FakeRecorder(
            onStop = {
                stopEntered.countDown()
                check(allowStopFinish.await(5, TimeUnit.SECONDS)) { "Timed out waiting to finish stop" }
            }
        )
        val recorderB = FakeRecorder()
        val recorders = ArrayDeque(listOf(recorderA, recorderB))
        service.recorderFactory = {
            factoryCalls++
            recorders.removeFirst()
        }

        // 1. Start session A
        val fileA = service.startRecording()
        assertNotNull(fileA)
        assertTrue(service.isRecording.value)
        assertFalse(service.isStopping.value)
        assertEquals(listOf(fileA!!.absolutePath), store.startedPaths)

        // 2. Begin stopping session A and hold inside recorderA.stop()
        val stopADeferred = async(Dispatchers.Default) { service.stopRecording() }
        assertTrue(stopEntered.await(5, TimeUnit.SECONDS))

        assertFalse(service.isRecording.value)
        assertTrue(service.isStopping.value)
        assertFalse(shadowOf(service).isForegroundStopped)
        assertFalse(shadowOf(service).isStoppedBySelf)

        // 3. Attempt to start session B while A is still finalizing
        val rejectedStart = service.startRecording()
        assertNull(rejectedStart)
        startCommand(RecordingService.ACTION_START_RECORDING)
        assertEquals(1, factoryCalls)
        assertEquals(listOf(fileA.absolutePath), store.startedPaths)
        assertFalse(shadowOf(service).isForegroundStopped)
        assertTrue(service.isStopping.value)

        // 4. Release session A's stop and verify A's file, row, and foreground teardown
        allowStopFinish.countDown()
        val stoppedFileA = stopADeferred.await()
        assertEquals(fileA, stoppedFileA)
        assertFalse(service.isStopping.value)
        assertEquals(1, recorderA.stopCalls)
        assertEquals(1, recorderA.releaseCalls)
        assertEquals(listOf(1L), store.finishedIds)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)

        // 5. Start session B after A has finalized; verify B gets its own file, row, and foreground state
        val fileB = service.startRecording()
        assertNotNull(fileB)
        assertNotEquals(fileA, fileB)
        assertTrue(service.isRecording.value)
        assertFalse(service.isStopping.value)
        assertEquals(2, factoryCalls)
        assertEquals(listOf(fileA.absolutePath, fileB!!.absolutePath), store.startedPaths)

        val stoppedFileB = service.stopRecording()
        assertEquals(fileB, stoppedFileB)
        assertEquals(listOf(1L, 2L), store.finishedIds)
    }

    @Test
    fun duplicateStopDuringFinalizationAwaitsInFlightStopWithoutTearingDownEarly() = runBlocking {
        val store = FakeMeetingStore()
        val persistenceScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = persistenceScope

        val stopEntered = CountDownLatch(1)
        val allowStopFinish = CountDownLatch(1)
        recorder = FakeRecorder(
            onStop = {
                stopEntered.countDown()
                check(allowStopFinish.await(5, TimeUnit.SECONDS)) { "Timed out waiting to finish stop" }
            }
        )

        val fileA = service.startRecording()
        assertNotNull(fileA)

        val firstStop = async(Dispatchers.Default) { service.stopRecording() }
        assertTrue(stopEntered.await(5, TimeUnit.SECONDS))

        // Issue a second stop while the first is still inside recorder.stop()
        val secondStop = async(Dispatchers.Default) { service.stopRecording() }
        // Give the second stop a moment to reach the in-flight deferred
        Thread.sleep(50)

        assertFalse(shadowOf(service).isForegroundStopped)
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertEquals(1, recorder.stopCalls)

        allowStopFinish.countDown()
        assertEquals(fileA, firstStop.await())
        assertEquals(fileA, secondStop.await())
        assertEquals(1, recorder.stopCalls)
        assertEquals(1, recorder.releaseCalls)
        assertEquals(listOf(1L), store.finishedIds)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun stoppingEmptyRecordingDiscardsMeetingRowAndDeletesEmptyFile() = runBlocking {
        val store = FakeMeetingStore()
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        recorder = FakeRecorder(writeEmptyOutput = true)

        val outputFile = service.startRecording()
        assertNotNull(outputFile)
        assertEquals(0L, outputFile!!.length())

        service.stopRecording()

        assertEquals(listOf(1L), store.discardedIds)
        assertTrue(store.finishedIds.isEmpty())
        assertFalse(outputFile.exists())
    }

    @Test
    fun onDestroyTimeoutStillFinishesOriginalRowAndUnregistersLiveRecording() = runBlocking {
        val insertEntered = CompletableDeferred<Unit>()
        val allowInsert = CompletableDeferred<Unit>()
        val store = FakeMeetingStore(
            onStartMeeting = {
                insertEntered.complete(Unit)
                allowInsert.await()
            }
        )
        val persistenceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = persistenceScope
        service.destroyStopTimeoutMs = 50L

        val outputFile = service.startRecording()
        assertNotNull(outputFile)
        withTimeout(5_000) { insertEntered.await() }

        // Simulate service destruction timing out before the initial DB insert resolves.
        controller.destroy()

        assertEquals(1, recorder.stopCalls)
        assertEquals(1, recorder.releaseCalls)
        assertTrue(store.createdIds.isEmpty())
        assertTrue(store.unregisteredPaths.isEmpty())

        allowInsert.complete(Unit)
        withTimeout(5_000) { store.unregisteredSignal.await() }

        assertEquals(listOf(1L), store.finishedIds)
        assertTrue(store.createdIds.isEmpty())
        assertEquals(listOf(outputFile!!.absolutePath), store.unregisteredPaths)
    }

    @Test
    fun failedStartInsertFallsBackToCreateMeetingOnceAndUnregisters() = runBlocking {
        val store = FakeMeetingStore(failStartMeeting = true)
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())

        val outputFile = service.startRecording()
        assertNotNull(outputFile)

        service.stopRecording()

        assertEquals(listOf(1L), store.createdIds)
        assertEquals(listOf(1L), store.finishedIds)
        assertEquals(listOf(outputFile!!.absolutePath), store.unregisteredPaths)
    }

    @Test
    @Config(sdk = [34])
    fun runtimeRecorderErrorStopsRecordingMarksDamagedAndNotifiesWhenPermitted() = runBlocking {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val store = FakeMeetingStore()
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())

        val outputFile = service.startRecording()
        assertNotNull(outputFile)
        assertTrue(service.isRecording.value)

        recorder.triggerError(MediaRecorder.MEDIA_ERROR_SERVER_DIED, 100)
        withTimeout(5_000) { store.unregisteredSignal.await() }

        assertFalse(service.isRecording.value)
        assertFalse(service.isStopping.value)
        assertEquals(0L, service.elapsedTimeSeconds.value)
        assertEquals(1, recorder.stopCalls)
        assertEquals(1, recorder.releaseCalls)
        assertEquals(1, recorder.clearErrorListenerCalls)
        assertEquals(listOf(1L), store.finishedIds)
        assertEquals(listOf(1L), store.damagedIds)
        assertEquals(R.string.msg_recording_interrupted, service.runtimeError.value)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)

        val notifications = service.getSystemService(NotificationManager::class.java).activeNotifications
        val alertNotification = notifications.single { it.id == RecordingService.ALERT_NOTIFICATION_ID }.notification
        assertEquals(
            service.getString(R.string.notification_recording_interrupted_title),
            alertNotification.extras.getString(Notification.EXTRA_TITLE)
        )
    }

    @Test
    @Config(sdk = [34])
    fun runtimeRecorderErrorWithoutNotificationPermissionStillFinalizesAndSetsRuntimeError() = runBlocking {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val store = FakeMeetingStore()
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())

        service.startRecording()
        recorder.triggerError(MediaRecorder.MEDIA_RECORDER_ERROR_UNKNOWN, 1)
        withTimeout(5_000) { store.unregisteredSignal.await() }

        assertEquals(listOf(1L), store.damagedIds)
        assertEquals(R.string.msg_recording_interrupted, service.runtimeError.value)
        assertTrue(service.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
    }

    @Test
    fun runtimeRecorderErrorWithEmptyOutputDiscardsRowAndDeletesEmptyFile() = runBlocking {
        val store = FakeMeetingStore()
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        recorder = FakeRecorder(writeEmptyOutput = true)

        val outputFile = service.startRecording()
        assertNotNull(outputFile)

        recorder.triggerError(MediaRecorder.MEDIA_ERROR_SERVER_DIED, 0)
        withTimeout(5_000) { store.unregisteredSignal.await() }

        assertEquals(listOf(1L), store.discardedIds)
        assertTrue(store.finishedIds.isEmpty())
        assertFalse(outputFile!!.exists())
        assertEquals(R.string.msg_recording_interrupted, service.runtimeError.value)
    }

    @Test
    fun runtimeErrorRacingManualStopFinalizesAndReleasesOnce() = runBlocking {
        val store = FakeMeetingStore()
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.IO + SupervisorJob())

        val stopEntered = CountDownLatch(1)
        val allowStopFinish = CountDownLatch(1)
        recorder = FakeRecorder(
            onStop = {
                stopEntered.countDown()
                check(allowStopFinish.await(5, TimeUnit.SECONDS))
            }
        )

        val outputFile = service.startRecording()
        assertNotNull(outputFile)

        val manualStop = async(Dispatchers.Default) { service.stopRecording() }
        assertTrue(stopEntered.await(5, TimeUnit.SECONDS))

        // Error arrives while manual stop is already finalizing.
        recorder.triggerError(MediaRecorder.MEDIA_ERROR_SERVER_DIED, 0)
        allowStopFinish.countDown()
        assertEquals(outputFile, manualStop.await())
        withTimeout(5_000) { store.unregisteredSignal.await() }

        assertEquals(1, recorder.stopCalls)
        assertEquals(1, recorder.releaseCalls)
        assertEquals(listOf(1L), store.finishedIds)
        assertTrue(store.damagedIds.isEmpty())
        assertNull(service.runtimeError.value)
    }

    @Test
    fun staleErrorCallbackFromReleasedSessionDoesNotStopNextRecording() = runBlocking {
        val store = FakeMeetingStore()
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())

        val recorderA = FakeRecorder(preserveListenerOnClear = true)
        val recorderB = FakeRecorder()
        val recorders = ArrayDeque(listOf(recorderA, recorderB))
        service.recorderFactory = { recorders.removeFirst() }

        service.startRecording()
        service.stopRecording()
        assertEquals(1, recorderA.clearErrorListenerCalls)

        val fileB = service.startRecording()
        assertNotNull(fileB)
        assertTrue(service.isRecording.value)

        // Simulate a late native callback from recorderA arriving during session B.
        recorderA.triggerError(MediaRecorder.MEDIA_ERROR_SERVER_DIED, 99)
        delay(50)

        assertTrue(service.isRecording.value)
        assertEquals(0, recorderB.stopCalls)
        assertNull(service.runtimeError.value)

        assertEquals(fileB, service.stopRecording())
        assertEquals(listOf(1L, 2L), store.finishedIds)
    }

    @Test
    fun blockedFinishMeetingReleasesForegroundAndAcceptsNextRecordingWithoutInterference() = runBlocking {
        val finishAEntered = CompletableDeferred<Unit>()
        val allowFinishA = CompletableDeferred<Unit>()
        val unregisteredA = CompletableDeferred<Unit>()
        val unregisteredB = CompletableDeferred<Unit>()
        var fileA: File? = null
        var fileB: File? = null

        val store = FakeMeetingStore(
            onFinishMeeting = { id ->
                if (id == 1L) {
                    finishAEntered.complete(Unit)
                    allowFinishA.await()
                }
            },
            onUnregisterLiveRecording = { file ->
                when (file.absolutePath) {
                    fileA?.absolutePath -> unregisteredA.complete(Unit)
                    fileB?.absolutePath -> unregisteredB.complete(Unit)
                }
            }
        )
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.IO + SupervisorJob())

        val recorderA = FakeRecorder()
        val recorderB = FakeRecorder()
        val recorders = ArrayDeque(listOf(recorderA, recorderB))
        service.recorderFactory = {
            factoryCalls++
            recorders.removeFirst()
        }

        val notificationManager = service.getSystemService(NotificationManager::class.java)

        // 1. Start session A and confirm its chronometer notification is active.
        fileA = service.startRecording()
        assertNotNull(fileA)
        val notificationA = notificationManager.activeNotifications
            .single { it.id == RecordingService.NOTIFICATION_ID }.notification
        assertTrue(notificationA.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))

        // 2. Stop session A while finishMeeting(1L) blocks; stopRecording() returns once recorder A is released.
        val stoppedFileA = withTimeout(5_000) { service.stopRecording() }
        assertEquals(fileA, stoppedFileA)
        withTimeout(5_000) { finishAEntered.await() }

        assertEquals(1, recorderA.stopCalls)
        assertEquals(1, recorderA.releaseCalls)
        assertFalse(service.isRecording.value)
        assertFalse(service.isStopping.value)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(notificationManager.activeNotifications.none { it.id == RecordingService.NOTIFICATION_ID })
        assertTrue(store.finishedIds.isEmpty())
        assertTrue(store.unregisteredPaths.isEmpty())

        // 3. Start session B while session A's persistence is still blocked.
        fileB = service.startRecording()
        assertNotNull(fileB)
        assertNotEquals(fileA, fileB)
        assertTrue(service.isRecording.value)
        assertFalse(service.isStopping.value)
        assertFalse(shadowOf(service).isForegroundStopped)
        val notificationB = notificationManager.activeNotifications
            .single { it.id == RecordingService.NOTIFICATION_ID }.notification
        assertTrue(notificationB.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))

        // 4. Unblock session A's persistence; late completion must leave session B and its notification untouched.
        allowFinishA.complete(Unit)
        withTimeout(5_000) { unregisteredA.await() }

        assertEquals(listOf(1L), store.finishedIds)
        assertEquals(listOf(fileA!!.absolutePath), store.unregisteredPaths)
        assertTrue(service.isRecording.value)
        assertFalse(service.isStopping.value)
        assertEquals(0, recorderB.stopCalls)
        assertEquals(0, recorderB.releaseCalls)
        assertFalse(shadowOf(service).isForegroundStopped)
        val notificationBAfterA = notificationManager.activeNotifications
            .single { it.id == RecordingService.NOTIFICATION_ID }.notification
        assertTrue(notificationBAfterA.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))

        // 5. Stop session B and verify it completes cleanly.
        val stoppedFileB = withTimeout(5_000) { service.stopRecording() }
        assertEquals(fileB, stoppedFileB)
        withTimeout(5_000) { unregisteredB.await() }

        assertEquals(listOf(1L, 2L), store.finishedIds)
        assertEquals(listOf(fileA.absolutePath, fileB!!.absolutePath), store.unregisteredPaths)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(notificationManager.activeNotifications.none { it.id == RecordingService.NOTIFICATION_ID })
    }

    @Test
    @Config(sdk = [34])
    fun runtimeRecorderErrorReportsPromptlyWhileFinishMeetingIsBlockedAndAllowsNextRecording() = runBlocking {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val finishAEntered = CompletableDeferred<Unit>()
        val allowFinishA = CompletableDeferred<Unit>()
        val unregisteredA = CompletableDeferred<Unit>()
        val unregisteredB = CompletableDeferred<Unit>()
        var fileA: File? = null
        var fileB: File? = null

        val store = FakeMeetingStore(
            onFinishMeeting = { id ->
                if (id == 1L) {
                    finishAEntered.complete(Unit)
                    allowFinishA.await()
                }
            },
            onUnregisterLiveRecording = { file ->
                when (file.absolutePath) {
                    fileA?.absolutePath -> unregisteredA.complete(Unit)
                    fileB?.absolutePath -> unregisteredB.complete(Unit)
                }
            }
        )
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.IO + SupervisorJob())

        val recorderA = FakeRecorder()
        val recorderB = FakeRecorder()
        val recorders = ArrayDeque(listOf(recorderA, recorderB))
        service.recorderFactory = { recorders.removeFirst() }

        fileA = service.startRecording()
        assertNotNull(fileA)

        recorderA.triggerError(MediaRecorder.MEDIA_ERROR_SERVER_DIED, 100)
        withTimeout(5_000) { finishAEntered.await() }

        // While finishMeeting(1L) is still blocked, the recorder is released, the chronometer
        // notification is gone, and the interruption warning is already reported.
        assertEquals(1, recorderA.stopCalls)
        assertEquals(1, recorderA.releaseCalls)
        assertFalse(service.isRecording.value)
        assertFalse(service.isStopping.value)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertEquals(R.string.msg_recording_interrupted, service.runtimeError.value)
        assertTrue(store.finishedIds.isEmpty())
        assertTrue(store.unregisteredPaths.isEmpty())

        val notificationManager = service.getSystemService(NotificationManager::class.java)
        val notificationsWhileBlocked = notificationManager.activeNotifications
        assertTrue(notificationsWhileBlocked.none { it.id == RecordingService.NOTIFICATION_ID })
        val alertNotification = notificationsWhileBlocked
            .single { it.id == RecordingService.ALERT_NOTIFICATION_ID }.notification
        assertEquals(
            service.getString(R.string.notification_recording_interrupted_title),
            alertNotification.extras.getString(Notification.EXTRA_TITLE)
        )

        // Starting session B works immediately while session A's persistence is blocked.
        fileB = service.startRecording()
        assertNotNull(fileB)
        assertNotEquals(fileA, fileB)
        assertTrue(service.isRecording.value)
        assertNull(service.runtimeError.value)

        // Unblocking session A marks row 1 damaged without disrupting session B.
        allowFinishA.complete(Unit)
        withTimeout(5_000) { unregisteredA.await() }

        assertEquals(listOf(1L), store.finishedIds)
        assertEquals(listOf(1L), store.damagedIds)
        assertTrue(service.isRecording.value)
        assertNull(service.runtimeError.value)
        assertFalse(shadowOf(service).isForegroundStopped)
        assertEquals(1, notificationManager.activeNotifications.count { it.id == RecordingService.NOTIFICATION_ID })

        assertEquals(fileB, withTimeout(5_000) { service.stopRecording() })
        withTimeout(5_000) { unregisteredB.await() }
        assertEquals(listOf(1L, 2L), store.finishedIds)
        assertEquals(listOf(1L), store.damagedIds)
    }

    @Test
    fun emptyRecordingUnregistersLiveFileBeforeDeletingIt() = runBlocking {
        var fileExistedDuringUnregister = false
        val store = FakeMeetingStore(
            onUnregisterLiveRecording = { file ->
                fileExistedDuringUnregister = file.exists()
            }
        )
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        recorder = FakeRecorder(writeEmptyOutput = true)

        val outputFile = service.startRecording()
        assertNotNull(outputFile)

        service.stopRecording()

        assertTrue(fileExistedDuringUnregister)
        assertFalse(outputFile!!.exists())
        assertEquals(listOf(1L), store.discardedIds)
        assertEquals(listOf(outputFile.absolutePath), store.unregisteredPaths)
    }

    @Test
    fun transientFinishMeetingFailureRetriesAndPreservesIdEndTimeAndDamageState() = runBlocking {
        var finishAttempts = 0
        val recordedCalls = Collections.synchronizedList(mutableListOf<Triple<Long, Long, Boolean>>())
        val store = FakeMeetingStore(
            onFinishMeetingDetailed = { id, endTime, isDamaged ->
                finishAttempts++
                recordedCalls.add(Triple(id, endTime, isDamaged))
                if (finishAttempts == 1) {
                    throw IOException("transient SQLite busy error")
                }
            }
        )
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.IO + SupervisorJob())
        service.finalizationRetryDelaysMs = listOf(10L, 10L)

        val outputFile = service.startRecording()
        assertNotNull(outputFile)

        withTimeout(5_000) { service.stopRecording() }
        withTimeout(5_000) { store.unregisteredSignal.await() }

        assertEquals(2, finishAttempts)
        assertEquals(listOf(1L), store.finishedIds)
        assertTrue(store.damagedIds.isEmpty())
        assertTrue(store.pendingFinalizations.isEmpty())
        assertTrue(outputFile!!.exists())
        // Both attempts targeted the same row id, exact original endTime, and undamaged state.
        assertEquals(recordedCalls[0], recordedCalls[1])
    }

    @Test
    @Config(sdk = [34])
    fun exhaustedFinalizationRetriesKeepAudioRecordPendingAndNotifyUser() = runBlocking {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        var finishAttempts = 0
        val store = FakeMeetingStore(
            onFinishMeetingDetailed = { _, _, _ ->
                finishAttempts++
                throw IOException("persistent SQLite error")
            }
        )
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.IO + SupervisorJob())
        service.finalizationRetryDelaysMs = listOf(5L, 5L)

        val outputFile = service.startRecording()
        assertNotNull(outputFile)

        withTimeout(5_000) { service.stopRecording() }
        withTimeout(5_000) { store.unregisteredSignal.await() }

        assertEquals(3, finishAttempts)
        assertTrue(store.finishedIds.isEmpty())
        assertTrue(outputFile!!.exists())
        val pending = store.pendingFinalizations.single()
        assertEquals(1L, pending.rowId)
        assertEquals(outputFile.absolutePath, pending.audioFilePath)
        assertFalse(pending.isDamaged)

        val notifications = service.getSystemService(NotificationManager::class.java).activeNotifications
        val pendingNotification = notifications
            .single { it.id == RecordingService.PENDING_FINALIZATION_NOTIFICATION_ID }.notification
        assertEquals(
            service.getString(R.string.notification_recording_save_pending_title),
            pendingNotification.extras.getString(Notification.EXTRA_TITLE)
        )
    }

    @Test
    fun recordingControlsRemainUnblockedWhileWaitingForFinalizationRetry() = runBlocking {
        val firstAttemptFailed = CompletableDeferred<Unit>()
        val allowSecondAttempt = CompletableDeferred<Unit>()
        val unregisteredA = CompletableDeferred<Unit>()
        val unregisteredB = CompletableDeferred<Unit>()
        var attemptsForId1 = 0
        var fileA: File? = null
        var fileB: File? = null

        val store = FakeMeetingStore(
            onFinishMeetingDetailed = { id, _, _ ->
                if (id == 1L) {
                    attemptsForId1++
                    if (attemptsForId1 == 1) {
                        firstAttemptFailed.complete(Unit)
                        throw IOException("transient DB lock")
                    } else {
                        allowSecondAttempt.await()
                    }
                }
            },
            onUnregisterLiveRecording = { file ->
                when (file.absolutePath) {
                    fileA?.absolutePath -> unregisteredA.complete(Unit)
                    fileB?.absolutePath -> unregisteredB.complete(Unit)
                }
            }
        )
        service.meetingStoreOverride = store
        service.persistenceScopeOverride = CoroutineScope(Dispatchers.IO + SupervisorJob())
        service.finalizationRetryDelaysMs = listOf(10L, 10L)

        val recorderA = FakeRecorder()
        val recorderB = FakeRecorder()
        val recorders = ArrayDeque(listOf(recorderA, recorderB))
        service.recorderFactory = { recorders.removeFirst() }

        fileA = service.startRecording()
        assertNotNull(fileA)
        withTimeout(5_000) { service.stopRecording() }
        withTimeout(5_000) { firstAttemptFailed.await() }

        // Recorder A is released and controls are unblocked while session A retries persistence.
        assertFalse(service.isRecording.value)
        assertFalse(service.isStopping.value)
        assertTrue(store.finishedIds.isEmpty())

        fileB = service.startRecording()
        assertNotNull(fileB)
        assertTrue(service.isRecording.value)
        withTimeout(5_000) { service.stopRecording() }
        withTimeout(5_000) { unregisteredB.await() }
        assertEquals(listOf(2L), store.finishedIds)

        // Unblock session A's retry and confirm it completes cleanly as well.
        allowSecondAttempt.complete(Unit)
        withTimeout(5_000) { unregisteredA.await() }
        assertEquals(listOf(2L, 1L), store.finishedIds)
        assertTrue(store.pendingFinalizations.isEmpty())
    }

    private fun assertStartupFailure(stage: String) {
        recorder.failAt = stage
        startCommand()
        assertFailedStart()
        assertEquals(1, recorder.releaseCalls)
        assertNotNull(recorder.outputFile)
        assertFalse(recorder.outputFile!!.exists())
        // Idle stop/onDestroy must not expose or save the discarded partial recording.
        assertNull(runBlocking { service.stopRecording() })
    }

    private fun assertFailedStart(error: Int = R.string.msg_recording_start_failed) {
        assertFalse(service.isRecording.value)
        assertEquals(0L, service.elapsedTimeSeconds.value)
        assertEquals(error, service.startupError.value)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertNull(shadowOf(service).lastForegroundNotification)
        assertTrue(service.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
    }

    private fun startCommand(action: String = RecordingService.ACTION_START_RECORDING) {
        val intent = Intent(service, RecordingService::class.java)
            .setAction(action)
        service.onStartCommand(intent, 0, 1)
    }

    private class FakeRecorder(
        private val onStop: (() -> Unit)? = null,
        private val writeEmptyOutput: Boolean = false,
        private val preserveListenerOnClear: Boolean = false
    ) : AudioRecorder {
        var failAt: String? = null
        var failRelease = false
        var outputFile: File? = null
        var releaseCalls = 0
        var startCalls = 0
        var stopCalls = 0
        var clearErrorListenerCalls = 0
        private var errorListener: ((Int, Int) -> Unit)? = null

        override fun setOnErrorListener(listener: ((what: Int, extra: Int) -> Unit)?) {
            if (listener == null) {
                clearErrorListenerCalls++
                if (!preserveListenerOnClear) {
                    errorListener = null
                }
            } else {
                errorListener = listener
            }
        }

        fun triggerError(what: Int, extra: Int) {
            errorListener?.invoke(what, extra)
        }

        override fun configure(outputFile: File) {
            this.outputFile = outputFile
            if (writeEmptyOutput) {
                outputFile.writeBytes(byteArrayOf())
            } else {
                outputFile.writeText("partial audio")
            }
            failIfRequested("configure")
        }

        override fun prepare() = failIfRequested("prepare")
        override fun start() {
            startCalls++
            failIfRequested("start")
        }
        override fun stop() {
            stopCalls++
            onStop?.invoke()
            failIfRequested("stop")
        }
        override fun release() {
            releaseCalls++
            if (failRelease) throw IllegalStateException("release failed")
        }

        private fun failIfRequested(stage: String) {
            if (failAt == stage) throw IOException("$stage failed")
        }
    }

    private class FakeMeetingStore(
        private val onStartMeeting: (suspend () -> Unit)? = null,
        private val onFinishMeeting: (suspend (Long) -> Unit)? = null,
        private val onFinishMeetingDetailed: (suspend (Long, Long, Boolean) -> Unit)? = null,
        private val onUnregisterLiveRecording: ((File) -> Unit)? = null,
        private val failStartMeeting: Boolean = false
    ) : MeetingSessionStore {
        private var nextId = 1L
        val startedPaths: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val createdIds: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        val finishedIds: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        val damagedIds: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        val discardedIds: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        val unregisteredPaths: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val pendingFinalizations: MutableList<PendingMeetingFinalization> = Collections.synchronizedList(mutableListOf())
        val unregisteredSignal = CompletableDeferred<Unit>()

        override fun recordPendingFinalization(pending: PendingMeetingFinalization) {
            pendingFinalizations.add(pending)
        }

        override fun unregisterLiveRecording(audioFile: File) {
            onUnregisterLiveRecording?.invoke(audioFile)
            unregisteredPaths.add(audioFile.absolutePath)
            unregisteredSignal.complete(Unit)
        }

        override suspend fun startMeeting(audioFile: File, startTime: Long): Long {
            onStartMeeting?.invoke()
            if (failStartMeeting) throw IOException("DB insert failed")
            startedPaths.add(audioFile.absolutePath)
            return nextId++
        }

        override suspend fun finishMeeting(id: Long, endTime: Long, isDamaged: Boolean) {
            onFinishMeeting?.invoke(id)
            onFinishMeetingDetailed?.invoke(id, endTime, isDamaged)
            finishedIds.add(id)
            if (isDamaged) {
                damagedIds.add(id)
            }
        }

        override suspend fun createMeeting(audioFile: File, startTime: Long, endTime: Long, isDamaged: Boolean): Long {
            startedPaths.add(audioFile.absolutePath)
            val id = nextId++
            createdIds.add(id)
            finishedIds.add(id)
            if (isDamaged) {
                damagedIds.add(id)
            }
            return id
        }

        override suspend fun discardMeeting(id: Long) {
            discardedIds.add(id)
        }
    }
}
