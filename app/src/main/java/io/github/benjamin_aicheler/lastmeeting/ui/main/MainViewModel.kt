// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.ui.main

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.benjamin_aicheler.lastmeeting.LastMeetingApp
import io.github.benjamin_aicheler.lastmeeting.R
import io.github.benjamin_aicheler.lastmeeting.data.db.MeetingEntity
import io.github.benjamin_aicheler.lastmeeting.repository.PendingMeetingFinalization
import io.github.benjamin_aicheler.lastmeeting.service.RecordingService
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class MainViewMode {
    LIST,
    CALENDAR
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as LastMeetingApp
    private val repository = app.meetingRepository

    val meetings: StateFlow<List<MeetingEntity>> = repository.allMeetings
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val pendingFinalizations: StateFlow<List<PendingMeetingFinalization>> =
        repository.pendingFinalizations

    private val _isRetryingPendingFinalizations = MutableStateFlow(false)
    val isRetryingPendingFinalizations: StateFlow<Boolean> = _isRetryingPendingFinalizations.asStateFlow()

    fun retryPendingFinalizations() {
        if (_isRetryingPendingFinalizations.value) return
        _isRetryingPendingFinalizations.value = true
        viewModelScope.launch {
            try {
                val allSucceeded = repository.retryPendingFinalizations()
                if (allSucceeded) {
                    app.getSystemService(NotificationManager::class.java)
                        ?.cancel(RecordingService.PENDING_FINALIZATION_NOTIFICATION_ID)
                    _recordingError.value = R.string.msg_recording_save_retry_success
                } else {
                    _recordingError.value = R.string.msg_recording_save_retry_failed
                }
            } finally {
                _isRetryingPendingFinalizations.value = false
            }
        }
    }

    val showConsentNotice: StateFlow<Boolean> = app.settingsRepository.consentNoticeAcknowledgedFlow
        .map { acknowledged -> !acknowledged }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = false
        )

    fun acknowledgeConsentNotice() {
        viewModelScope.launch {
            app.settingsRepository.acknowledgeConsentNotice()
        }
    }

    private val _viewMode = MutableStateFlow(MainViewMode.LIST)
    val viewMode: StateFlow<MainViewMode> = _viewMode.asStateFlow()

    private var recordingService: RecordingService? = null

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _isStopping = MutableStateFlow(false)
    val isStopping: StateFlow<Boolean> = _isStopping.asStateFlow()

    private val _elapsedSeconds = MutableStateFlow(0L)
    val elapsedSeconds: StateFlow<Long> = _elapsedSeconds.asStateFlow()

    private var isRecordingCollectorJob: Job? = null
    private var isStoppingCollectorJob: Job? = null
    private var elapsedCollectorJob: Job? = null
    private var errorCollectorJob: Job? = null
    private var runtimeErrorCollectorJob: Job? = null
    private var bindingRequested = false

    private val _recordingError = MutableStateFlow<Int?>(null)
    val recordingError: StateFlow<Int?> = _recordingError.asStateFlow()

    fun clearRecordingError() {
        _recordingError.value = null
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as RecordingService.LocalBinder
            val srv = binder.getService()
            recordingService = srv

            isRecordingCollectorJob?.cancel()
            isRecordingCollectorJob = viewModelScope.launch {
                srv.isRecording.collect { rec ->
                    _isRecording.value = rec
                }
            }

            isStoppingCollectorJob?.cancel()
            isStoppingCollectorJob = viewModelScope.launch {
                srv.isStopping.collect { stopping ->
                    _isStopping.value = stopping
                }
            }

            elapsedCollectorJob?.cancel()
            elapsedCollectorJob = viewModelScope.launch {
                srv.elapsedTimeSeconds.collect { elapsed ->
                    _elapsedSeconds.value = elapsed
                }
            }

            errorCollectorJob?.cancel()
            errorCollectorJob = viewModelScope.launch {
                val error = srv.startupError.filterNotNull().first()
                // Consume at the source: the service outlives this binding, and a later
                // observer must not receive a failure it already reported.
                srv.clearStartupError()
                _recordingError.value = error
                // stopSelf cannot destroy a service held by BIND_AUTO_CREATE.
                // Release the binding even when foreground promotion itself failed.
                unbindRecordingService()
            }

            runtimeErrorCollectorJob?.cancel()
            runtimeErrorCollectorJob = viewModelScope.launch {
                srv.runtimeError.filterNotNull().collect { error ->
                    srv.clearRuntimeError()
                    _recordingError.value = error
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isRecordingCollectorJob?.cancel()
            isStoppingCollectorJob?.cancel()
            elapsedCollectorJob?.cancel()
            errorCollectorJob?.cancel()
            runtimeErrorCollectorJob?.cancel()
            recordingService = null
            _isRecording.value = false
            _isStopping.value = false
        }
    }

    init {
        bindRecordingService()
    }

    fun setViewMode(mode: MainViewMode) {
        _viewMode.value = mode
    }

    private fun bindRecordingService() {
        if (bindingRequested) return
        val intent = Intent(getApplication(), RecordingService::class.java)
        bindingRequested = getApplication<Application>().bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun unbindRecordingService() {
        if (bindingRequested) {
            getApplication<Application>().unbindService(serviceConnection)
            bindingRequested = false
        }
        isRecordingCollectorJob?.cancel()
        isStoppingCollectorJob?.cancel()
        elapsedCollectorJob?.cancel()
        errorCollectorJob?.cancel()
        runtimeErrorCollectorJob?.cancel()
        recordingService = null
        _isRecording.value = false
        _isStopping.value = false
        _elapsedSeconds.value = 0L
    }

    fun toggleRecording() {
        if (_isStopping.value || recordingService?.isStopping?.value == true) {
            return
        }
        if (_isRecording.value) {
            stopRecording()
        } else {
            startRecording()
        }
    }

    private fun startRecording() {
        val context = getApplication<Application>()
        _recordingError.value = null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _recordingError.value = R.string.msg_recording_permission_required
            return
        }
        val intent = Intent(context, RecordingService::class.java).apply {
            action = RecordingService.ACTION_START_RECORDING
        }
        try {
            bindRecordingService()
            ContextCompat.startForegroundService(context, intent)
        } catch (e: Exception) {
            Log.e("MainViewModel", "Failed to start recording service", e)
            _recordingError.value = if (e is SecurityException) {
                R.string.msg_recording_permission_required
            } else {
                R.string.msg_recording_start_failed
            }
            unbindRecordingService()
        }
    }

    private fun stopRecording() {
        val service = recordingService
        if (service != null) {
            // Finalization runs in the service scope; MediaRecorder.stop() must not block the
            // click handler.
            service.requestStop()
        } else {
            val context = getApplication<Application>()
            val intent = Intent(context, RecordingService::class.java).apply {
                action = RecordingService.ACTION_STOP_RECORDING
            }
            context.startService(intent)
        }
    }

    override fun onCleared() {
        unbindRecordingService()
        super.onCleared()
    }
}
