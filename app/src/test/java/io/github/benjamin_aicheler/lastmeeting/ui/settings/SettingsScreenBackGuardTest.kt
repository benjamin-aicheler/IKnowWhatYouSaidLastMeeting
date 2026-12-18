// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.ui.settings

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.MaterialTheme
import io.github.benjamin_aicheler.lastmeeting.data.api.OpenAiApiClient
import io.github.benjamin_aicheler.lastmeeting.data.preferences.ApiSettings
import io.github.benjamin_aicheler.lastmeeting.data.preferences.SettingsStore
import io.github.benjamin_aicheler.lastmeeting.data.preferences.TranscriptionMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SettingsScreenBackGuardTest {

    @Test
    fun systemBackInSameUiTurnAfterKeyOnlyEditBlocksNavigationAndShowsDiscardDialog() {
        val settingsFlow = MutableSharedFlow<ApiSettings>(replay = 1)
        var saveCount = 0
        val store = object : SettingsStore {
            override val settingsFlow: Flow<ApiSettings> = settingsFlow
            override suspend fun saveSettings(
                baseUrl: String,
                apiKey: String,
                transcriptionMode: TranscriptionMode,
                transcriptionModel: String,
                protocolModel: String,
                transcriptionPrompt: String,
                protocolPrompt: String
            ) {
                saveCount++
            }
        }

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        var fallbackBackCount = 0
        // Mimic a parent NavHost back handler registered before SettingsScreen composes.
        activity.onBackPressedDispatcher.addCallback(
            activity,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    fallbackBackCount++
                }
            }
        )
        val viewModel = SettingsViewModel(
            app = activity.application,
            repository = store,
            apiClient = OpenAiApiClient()
        )
        var navigatedBackCount = 0

        activity.setContent {
            MaterialTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    onNavigateBack = { navigatedBackCount++ },
                    onNavigateToLicenses = {}
                )
            }
        }

        settingsFlow.tryEmit(baselineSettings())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(viewModel.uiState.value.isLoaded)
        assertFalse(viewModel.hasUnsavedChanges())
        assertFalse(viewModel.uiState.value.showDiscardDialog)

        // Mutate apiKeyState and dispatch system Back in the same UI-thread turn before
        // recomposition or snapshotFlow can update BackHandler.
        viewModel.apiKeyState.setTextAndPlaceCursorAtEnd("sk-same-turn-synthetic")
        activity.onBackPressedDispatcher.onBackPressed()

        assertEquals(0, fallbackBackCount)
        assertEquals(0, navigatedBackCount)
        assertTrue(viewModel.uiState.value.showDiscardDialog)
        assertEquals(0, saveCount)

        // Let Compose render the discard AlertDialog, then verify the open dialog handles Back first.
        shadowOf(Looper.getMainLooper()).idle()
        val discardDialog = checkNotNull(ShadowDialog.getLatestDialog() as? ComponentDialog) {
            "Expected discard confirmation ComponentDialog to be shown"
        }
        assertTrue(discardDialog.isShowing)
        discardDialog.onBackPressedDispatcher.onBackPressed()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(viewModel.uiState.value.showDiscardDialog)
        assertEquals(0, fallbackBackCount)
        assertEquals(0, navigatedBackCount)
        assertEquals("sk-same-turn-synthetic", viewModel.apiKeyState.text.toString())

        // Reverting to the saved baseline in the same UI turn restores clean system Back navigation.
        viewModel.apiKeyState.setTextAndPlaceCursorAtEnd("sk-saved-baseline")
        activity.onBackPressedDispatcher.onBackPressed()

        assertEquals(0, fallbackBackCount)
        assertEquals(1, navigatedBackCount)
        assertFalse(viewModel.uiState.value.showDiscardDialog)
        assertEquals(0, saveCount)

        controller.pause().stop().destroy()
    }

    @Test
    fun cleanSystemBackNavigatesImmediatelyWithoutDiscardDialog() {
        val settingsFlow = MutableSharedFlow<ApiSettings>(replay = 1)
        val store = object : SettingsStore {
            override val settingsFlow: Flow<ApiSettings> = settingsFlow
            override suspend fun saveSettings(
                baseUrl: String,
                apiKey: String,
                transcriptionMode: TranscriptionMode,
                transcriptionModel: String,
                protocolModel: String,
                transcriptionPrompt: String,
                protocolPrompt: String
            ) = Unit
        }

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val viewModel = SettingsViewModel(
            app = activity.application,
            repository = store,
            apiClient = OpenAiApiClient()
        )
        var navigatedBackCount = 0

        activity.setContent {
            MaterialTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    onNavigateBack = { navigatedBackCount++ },
                    onNavigateToLicenses = {}
                )
            }
        }

        settingsFlow.tryEmit(baselineSettings())
        shadowOf(Looper.getMainLooper()).idle()

        activity.onBackPressedDispatcher.onBackPressed()

        assertEquals(1, navigatedBackCount)
        assertFalse(viewModel.uiState.value.showDiscardDialog)

        controller.pause().stop().destroy()
    }

    private fun baselineSettings() = ApiSettings(
        baseUrl = "https://api.example.com/v1/",
        apiKey = "sk-saved-baseline",
        transcriptionMode = TranscriptionMode.AUTO,
        transcriptionModel = "gpt-4o-mini-transcribe",
        protocolModel = "gpt-4o-mini",
        transcriptionPrompt = "Transcribe",
        protocolPrompt = "Summarize"
    )
}
