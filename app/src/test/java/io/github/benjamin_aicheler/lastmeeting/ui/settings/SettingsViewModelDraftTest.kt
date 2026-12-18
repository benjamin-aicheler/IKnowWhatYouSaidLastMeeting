// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.ui.settings

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.ViewModelStore
import io.github.benjamin_aicheler.lastmeeting.R
import io.github.benjamin_aicheler.lastmeeting.data.api.BaseUrlValidationResult
import io.github.benjamin_aicheler.lastmeeting.data.api.OpenAiApiClient
import io.github.benjamin_aicheler.lastmeeting.data.preferences.ApiSettings
import io.github.benjamin_aicheler.lastmeeting.data.preferences.SettingsRepository
import io.github.benjamin_aicheler.lastmeeting.data.preferences.SettingsStore
import io.github.benjamin_aicheler.lastmeeting.data.preferences.TranscriptionMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SettingsViewModelDraftTest {

    private lateinit var app: Application
    private val viewModelStore = ViewModelStore()

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
    }

    @Test
    fun ignoresEditsSavesAndConnectionTestsBeforeDataStoreEmits() = runBlocking {
        val store = FakeSettingsStore()
        val networkCalls = AtomicInteger()
        val viewModel = SettingsViewModel(
            app = app,
            repository = store,
            apiClient = OpenAiApiClient(
                httpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
                    networkCalls.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"data":[]}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }).build()
            )
        ).also { viewModelStore.put("pre-load", it) }

        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(viewModel.uiState.value.isLoaded)
        assertFalse(viewModel.uiState.value.canSave)
        assertFalse(viewModel.uiState.value.canTestConnection)

        viewModel.onBaseUrlChanged("https://evil.example/v1/")
        viewModel.onApiKeyChanged("sk-premature")
        viewModel.saveSettings()
        viewModel.testConnection()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, store.saveCount)
        assertEquals(0, networkCalls.get())
        assertEquals(SettingsRepository.DEFAULT_BASE_URL, viewModel.uiState.value.draft.baseUrl)
        assertEquals("", viewModel.uiState.value.draft.apiKey)

        store.emit(initialSettings())
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(viewModel.uiState.value.isLoaded)
        assertEquals("https://initial.example/v1/", viewModel.uiState.value.draft.baseUrl)
        assertEquals("sk-initial", viewModel.uiState.value.draft.apiKey)
        assertTrue(viewModel.uiState.value.canSave)
        assertTrue(viewModel.uiState.value.canTestConnection)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
    }

    @Test
    fun rejectsInvalidBaseUrlWithZeroSavesOrNetworkCalls() = runBlocking {
        val store = FakeSettingsStore()
        val networkCalls = AtomicInteger()
        val viewModel = SettingsViewModel(
            app = app,
            repository = store,
            apiClient = OpenAiApiClient(
                httpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
                    networkCalls.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"data":[]}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }).build()
            )
        ).also { viewModelStore.put("invalid-url", it) }

        store.emit(initialSettings())
        shadowOf(Looper.getMainLooper()).idle()

        viewModel.onBaseUrlChanged("ftp://invalid.example/v1")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(BaseUrlValidationResult.InvalidSchemeOrHost, viewModel.uiState.value.urlValidation)
        assertFalse(viewModel.uiState.value.canSave)
        assertFalse(viewModel.uiState.value.canTestConnection)

        viewModel.saveSettings()
        viewModel.testConnection()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, store.saveCount)
        assertEquals(0, networkCalls.get())

        viewModel.onBaseUrlChanged("https://valid.example/v1")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(viewModel.uiState.value.canSave)
        assertTrue(viewModel.uiState.value.canTestConnection)

        val testResult = CompletableDeferred<String>()
        val collector = launch(Dispatchers.Main.immediate) {
            viewModel.messageFlow.collect { testResult.complete(it) }
        }
        viewModel.testConnection()
        withTimeout(5_000) {
            while (!testResult.isCompleted || viewModel.uiState.value.isTestingConnection) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        collector.cancel()
        assertEquals(app.getString(R.string.msg_connection_test_success), testResult.await())
        assertEquals(1, networkCalls.get())
    }

    @Test
    fun delayedSavePreservesConcurrentEditsAndDiscardDialogState() = runBlocking {
        val saveStarted = CompletableDeferred<Unit>()
        val allowSaveFinish = CompletableDeferred<Unit>()
        val store = FakeSettingsStore(
            onSave = {
                saveStarted.complete(Unit)
                allowSaveFinish.await()
            }
        )
        val viewModel = SettingsViewModel(
            app = app,
            repository = store,
            apiClient = OpenAiApiClient()
        ).also { viewModelStore.put("delayed-save", it) }

        store.emit(initialSettings())
        shadowOf(Looper.getMainLooper()).idle()

        viewModel.onApiKeyChanged("sk-updated")
        viewModel.onProtocolModelChanged("gpt-4o")
        assertTrue(viewModel.uiState.value.hasUnsavedChanges)

        // Discard dialog opens only when dirty and can be dismissed.
        viewModel.requestDiscardDialog()
        assertTrue(viewModel.uiState.value.showDiscardDialog)
        viewModel.dismissDiscardDialog()
        assertFalse(viewModel.uiState.value.showDiscardDialog)

        val messages = mutableListOf<String>()
        val collector = launch(Dispatchers.Main.immediate) {
            viewModel.messageFlow.collect { messages += it }
        }

        viewModel.saveSettings()
        shadowOf(Looper.getMainLooper()).idle()
        saveStarted.await()
        assertTrue(viewModel.uiState.value.isSaving)

        // User makes a newer edit while save is in flight.
        viewModel.onProtocolModelChanged("gpt-4.1-mini")
        allowSaveFinish.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        collector.cancel()

        assertEquals(1, store.saveCount)
        assertFalse(viewModel.uiState.value.isSaving)
        assertEquals("gpt-4o", viewModel.uiState.value.baseline?.protocolModel)
        assertEquals("gpt-4.1-mini", viewModel.uiState.value.draft.protocolModel)
        assertTrue(viewModel.uiState.value.hasUnsavedChanges)
        assertEquals(listOf(app.getString(R.string.msg_settings_saved)), messages)

        // Saving again without concurrent edits clears hasUnsavedChanges.
        viewModel.saveSettings()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, store.saveCount)
        assertEquals("gpt-4.1-mini", viewModel.uiState.value.baseline?.protocolModel)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
    }

    @Test
    fun apiKeyStateSyncsOnLoadAndDirectEditsDriveDirtyCheckTestAndSave() = runBlocking {
        val capturedAuthHeader = CompletableDeferred<String?>()
        val store = FakeSettingsStore()
        val viewModel = SettingsViewModel(
            app = app,
            repository = store,
            apiClient = OpenAiApiClient(
                httpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
                    capturedAuthHeader.complete(chain.request().header("Authorization"))
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"data":[{"id":"gpt-4o"}]}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }).build()
            )
        ).also { viewModelStore.put("apikey-state-sync", it) }

        // Before DataStore emits, apiKeyState starts empty.
        assertEquals("", viewModel.apiKeyState.text.toString())

        // Baseline load populates apiKeyState without marking dirty.
        store.emit(initialSettings())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("sk-initial", viewModel.apiKeyState.text.toString())
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)

        // Direct TextFieldState edits mark the draft dirty and flow into testConnection + save.
        viewModel.apiKeyState.setTextAndPlaceCursorAtEnd("sk-typed-secret")
        // Unit tests run without Compose UI's GlobalSnapshotManager frame loop.
        Snapshot.sendApplyNotifications()
        withTimeout(2_000) {
            while (!viewModel.uiState.value.hasUnsavedChanges) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        assertEquals("sk-typed-secret", viewModel.uiState.value.draft.apiKey)

        viewModel.testConnection()
        val authHeader = withTimeout(2_000) {
            while (!capturedAuthHeader.isCompleted || viewModel.uiState.value.isTestingConnection) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
            capturedAuthHeader.await()
        }
        assertEquals("Bearer sk-typed-secret", authHeader)

        viewModel.saveSettings()
        withTimeout(2_000) {
            while (store.saveCount < 1 || viewModel.uiState.value.isSaving) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        assertEquals("sk-typed-secret", viewModel.uiState.value.baseline?.apiKey)
        assertEquals("sk-typed-secret", viewModel.apiKeyState.text.toString())
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
    }

    @Test
    fun directApiKeyEditGuardsDiscardAndSettingsRefreshBeforeSnapshotSync() = runBlocking {
        val store = FakeSettingsStore()
        val viewModel = SettingsViewModel(
            app = app,
            repository = store,
            apiClient = OpenAiApiClient()
        ).also { viewModelStore.put("apikey-before-snapshot", it) }

        store.emit(initialSettings())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("sk-initial", viewModel.apiKeyState.text.toString())

        // Mutate TextFieldState directly without flushing Compose snapshot notifications.
        viewModel.apiKeyState.setTextAndPlaceCursorAtEnd("sk-before-snapshot")

        // Back/discard must observe the unsynced edit immediately.
        assertTrue(viewModel.hasUnsavedChanges())
        viewModel.requestDiscardDialog()
        assertTrue(viewModel.uiState.value.showDiscardDialog)
        viewModel.dismissDiscardDialog()

        // An incoming settings refresh in the same window must not overwrite the unsaved key edit.
        val refreshed = initialSettings().copy(protocolModel = "gpt-4.1")
        store.emit(refreshed)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("sk-before-snapshot", viewModel.apiKeyState.text.toString())
        assertEquals("gpt-4o-mini", viewModel.uiState.value.draft.protocolModel)
        assertEquals("gpt-4.1", viewModel.uiState.value.baseline?.protocolModel)

        // Reverting the field back to the saved key immediately restores clean state even before snapshot sync.
        viewModel.apiKeyState.setTextAndPlaceCursorAtEnd("sk-initial")
        // Re-align baseline protocol model to match draft so only the key could have been dirty.
        store.emit(initialSettings())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(viewModel.hasUnsavedChanges())
        viewModel.requestDiscardDialog()
        assertFalse(viewModel.uiState.value.showDiscardDialog)
        assertEquals("sk-initial", viewModel.apiKeyState.text.toString())
    }

    @Test
    fun reconcilesNormalizedBaseUrlAfterConcurrentModelEditIsReverted() = runBlocking {
        val saveStarted = CompletableDeferred<Unit>()
        val allowSaveFinish = CompletableDeferred<Unit>()
        val store = FakeSettingsStore(
            onSave = {
                saveStarted.complete(Unit)
                allowSaveFinish.await()
            }
        )
        val viewModel = SettingsViewModel(
            app = app,
            repository = store,
            apiClient = OpenAiApiClient()
        ).also { viewModelStore.put("reconcile-url-model", it) }

        store.emit(initialSettings())
        shadowOf(Looper.getMainLooper()).idle()

        // Submit a URL without trailing slash (normalized during Save to include trailing slash).
        viewModel.onBaseUrlChanged("https://custom.example/v1")
        viewModel.saveSettings()
        shadowOf(Looper.getMainLooper()).idle()
        saveStarted.await()
        assertTrue(viewModel.uiState.value.isSaving)

        // Concurrently edit protocolModel while Save is suspended.
        viewModel.onProtocolModelChanged("gpt-4.1")
        allowSaveFinish.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(viewModel.uiState.value.isSaving)
        assertEquals("https://custom.example/v1/", viewModel.uiState.value.baseline?.baseUrl)
        assertEquals("https://custom.example/v1/", viewModel.uiState.value.draft.baseUrl)
        assertEquals("gpt-4.1", viewModel.uiState.value.draft.protocolModel)
        assertTrue(viewModel.uiState.value.hasUnsavedChanges)

        // Reverting the intervening model edit leaves Settings completely clean.
        viewModel.onProtocolModelChanged("gpt-4o-mini")
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
        viewModel.requestDiscardDialog()
        assertFalse(viewModel.uiState.value.showDiscardDialog)
    }

    @Test
    fun preservesConcurrentEditsAcrossAllFieldsWhileReconcilingUnchangedFields() = runBlocking {
        val save1Started = CompletableDeferred<Unit>()
        val allowSave1 = CompletableDeferred<Unit>()
        val save2Started = CompletableDeferred<Unit>()
        val allowSave2 = CompletableDeferred<Unit>()
        var saveCall = 0
        val store = FakeSettingsStore(
            onSave = {
                saveCall++
                if (saveCall == 1) {
                    save1Started.complete(Unit)
                    allowSave1.await()
                } else {
                    save2Started.complete(Unit)
                    allowSave2.await()
                }
            }
        )
        val viewModel = SettingsViewModel(
            app = app,
            repository = store,
            apiClient = OpenAiApiClient()
        ).also { viewModelStore.put("reconcile-all-fields", it) }

        store.emit(initialSettings())
        shadowOf(Looper.getMainLooper()).idle()

        // 1. Submit un-normalized URL and padded API key, then concurrently edit mode, models, and prompts.
        viewModel.onBaseUrlChanged("https://normalized.example/v1")
        viewModel.onApiKeyChanged("  sk-trimmed  ")
        viewModel.saveSettings()
        shadowOf(Looper.getMainLooper()).idle()
        save1Started.await()

        viewModel.onTranscriptionModeChanged(TranscriptionMode.AUDIO_TRANSCRIPTIONS)
        viewModel.onTranscriptionModelChanged("whisper-large-v3")
        viewModel.onProtocolModelChanged("gpt-4.1")
        viewModel.onTranscriptionPromptChanged("Custom transcribe")
        viewModel.onProtocolPromptChanged("Custom protocol")

        allowSave1.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()

        // Unchanged fields adopted persisted/normalized values; newer edits survived.
        assertEquals("https://normalized.example/v1/", viewModel.uiState.value.draft.baseUrl)
        assertEquals("sk-trimmed", viewModel.uiState.value.draft.apiKey)
        assertEquals("sk-trimmed", viewModel.apiKeyState.text.toString())
        assertEquals(TranscriptionMode.AUDIO_TRANSCRIPTIONS, viewModel.uiState.value.draft.transcriptionMode)
        assertEquals("whisper-large-v3", viewModel.uiState.value.draft.transcriptionModel)
        assertEquals("gpt-4.1", viewModel.uiState.value.draft.protocolModel)
        assertEquals("Custom transcribe", viewModel.uiState.value.draft.transcriptionPrompt)
        assertEquals("Custom protocol", viewModel.uiState.value.draft.protocolPrompt)

        // 2. Submit again, then concurrently edit URL and API key directly in TextFieldState.
        viewModel.saveSettings()
        shadowOf(Looper.getMainLooper()).idle()
        save2Started.await()

        viewModel.onBaseUrlChanged("https://newer.example/v2")
        viewModel.apiKeyState.setTextAndPlaceCursorAtEnd("sk-newer-key")
        allowSave2.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("https://newer.example/v2", viewModel.uiState.value.draft.baseUrl)
        assertEquals("sk-newer-key", viewModel.uiState.value.draft.apiKey)
        assertEquals("sk-newer-key", viewModel.apiKeyState.text.toString())
        assertEquals(TranscriptionMode.AUDIO_TRANSCRIPTIONS, viewModel.uiState.value.baseline?.transcriptionMode)
        assertEquals("gpt-4.1", viewModel.uiState.value.baseline?.protocolModel)
        assertTrue(viewModel.uiState.value.hasUnsavedChanges)
    }

    @Test
    fun failedSaveKeepsOriginalDirtyDraftWithoutTreatingItAsPersisted() = runBlocking {
        val store = FakeSettingsStore(
            onSave = { throw IOException("DataStore write failed") }
        )
        val viewModel = SettingsViewModel(
            app = app,
            repository = store,
            apiClient = OpenAiApiClient()
        ).also { viewModelStore.put("failed-save", it) }

        store.emit(initialSettings())
        shadowOf(Looper.getMainLooper()).idle()

        viewModel.onBaseUrlChanged("https://unsaved.example/v1")
        viewModel.onProtocolModelChanged("gpt-4.1")

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        val caught = mutableListOf<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, throwable -> caught += throwable }
        try {
            viewModel.saveSettings()
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }

        assertEquals(0, store.saveCount)
        assertFalse(viewModel.uiState.value.isSaving)
        assertEquals("https://initial.example/v1/", viewModel.uiState.value.baseline?.baseUrl)
        assertEquals("gpt-4o-mini", viewModel.uiState.value.baseline?.protocolModel)
        assertEquals("https://unsaved.example/v1", viewModel.uiState.value.draft.baseUrl)
        assertEquals("gpt-4.1", viewModel.uiState.value.draft.protocolModel)
        assertTrue(viewModel.uiState.value.hasUnsavedChanges)
        assertTrue(caught.any { it is IOException })
    }

    private fun initialSettings() = ApiSettings(
        baseUrl = "https://initial.example/v1/",
        apiKey = "sk-initial",
        transcriptionMode = TranscriptionMode.AUTO,
        transcriptionModel = "gpt-4o-mini-transcribe",
        protocolModel = "gpt-4o-mini",
        transcriptionPrompt = "Default transcribe",
        protocolPrompt = "Default protocol"
    )

    private class FakeSettingsStore(
        private val onSave: (suspend () -> Unit)? = null
    ) : SettingsStore {
        private val flow = MutableSharedFlow<ApiSettings>(replay = 1)
        override val settingsFlow: Flow<ApiSettings> = flow
        var saveCount = 0
            private set

        suspend fun emit(settings: ApiSettings) {
            flow.emit(settings)
        }

        override suspend fun saveSettings(
            baseUrl: String,
            apiKey: String,
            transcriptionMode: TranscriptionMode,
            transcriptionModel: String,
            protocolModel: String,
            transcriptionPrompt: String,
            protocolPrompt: String
        ) {
            onSave?.invoke()
            saveCount++
            flow.emit(
                ApiSettings(
                    baseUrl = baseUrl.trim(),
                    apiKey = apiKey.trim(),
                    transcriptionMode = transcriptionMode,
                    transcriptionModel = transcriptionModel.trim(),
                    protocolModel = protocolModel.trim(),
                    transcriptionPrompt = transcriptionPrompt.trim(),
                    protocolPrompt = protocolPrompt.trim()
                )
            )
        }
    }
}
