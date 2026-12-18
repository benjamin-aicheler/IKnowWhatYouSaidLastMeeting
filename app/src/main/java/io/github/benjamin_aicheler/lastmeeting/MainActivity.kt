// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.benjamin_aicheler.lastmeeting.ui.about.LicensesScreen
import io.github.benjamin_aicheler.lastmeeting.ui.details.MeetingDetailsScreen
import io.github.benjamin_aicheler.lastmeeting.ui.details.MeetingDetailsViewModel
import io.github.benjamin_aicheler.lastmeeting.ui.main.MainScreen
import io.github.benjamin_aicheler.lastmeeting.ui.main.MainViewModel
import io.github.benjamin_aicheler.lastmeeting.ui.settings.SettingsScreen
import io.github.benjamin_aicheler.lastmeeting.ui.settings.SettingsViewModel
import io.github.benjamin_aicheler.lastmeeting.ui.theme.LastMeetingTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            LastMeetingTheme {
                LastMeetingNavApp()
            }
        }
    }
}

class MeetingDetailsViewModelFactory(
    private val application: Application,
    private val meetingId: Long
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return MeetingDetailsViewModel(application, meetingId) as T
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
        return MeetingDetailsViewModel(application, meetingId, extras.createSavedStateHandle()) as T
    }
}

@Composable
fun LastMeetingNavApp() {
    val navController = rememberNavController()
    val context = LocalContext.current
    val app = context.applicationContext as Application

    NavHost(
        navController = navController,
        startDestination = "main"
    ) {
        composable("main") { backStackEntry ->
            val viewModel: MainViewModel = viewModel()
            MainScreen(
                viewModel = viewModel,
                onNavigateToDetails = { id ->
                    navController.navigateFromIfCurrentAndResumed(backStackEntry, "details/$id")
                },
                onNavigateToSettings = {
                    navController.navigateFromIfCurrentAndResumed(backStackEntry, "settings")
                }
            )
        }

        composable(
            route = "details/{meetingId}",
            arguments = listOf(navArgument("meetingId") { type = NavType.LongType })
        ) { backStackEntry ->
            val meetingId = backStackEntry.arguments?.getLong("meetingId") ?: 0L
            val viewModel: MeetingDetailsViewModel = viewModel(
                factory = MeetingDetailsViewModelFactory(app, meetingId)
            )

            MeetingDetailsScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.navigateUpFromEntry(backStackEntry) }
            )
        }

        composable("settings") { backStackEntry ->
            val viewModel: SettingsViewModel = viewModel()
            SettingsScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.navigateUpFromEntry(backStackEntry) },
                onNavigateToLicenses = {
                    navController.navigateFromIfCurrentAndResumed(backStackEntry, "licenses")
                }
            )
        }

        composable("licenses") { backStackEntry ->
            LicensesScreen(
                onNavigateBack = { navController.navigateUpFromEntry(backStackEntry) }
            )
        }
    }
}

internal fun NavHostController.navigateFromIfCurrentAndResumed(
    sourceEntry: NavBackStackEntry,
    route: String
): Boolean {
    if (currentBackStackEntry?.id != sourceEntry.id) return false
    if (!sourceEntry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
    navigate(route) {
        launchSingleTop = true
    }
    return true
}

internal fun NavHostController.navigateUpFromEntry(
    sourceEntry: NavBackStackEntry
): Boolean {
    if (currentBackStackEntry?.id != sourceEntry.id) return false
    if (!sourceEntry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
    if (previousBackStackEntry == null) return false
    return navigateUp()
}
