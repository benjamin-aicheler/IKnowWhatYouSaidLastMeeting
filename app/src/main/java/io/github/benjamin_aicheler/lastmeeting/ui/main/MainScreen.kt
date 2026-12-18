// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.ui.main

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.benjamin_aicheler.lastmeeting.R
import io.github.benjamin_aicheler.lastmeeting.data.db.MeetingEntity
import io.github.benjamin_aicheler.lastmeeting.ui.theme.AppIcons
import io.github.benjamin_aicheler.lastmeeting.util.DateTimeFormatters
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle

// Clear the default 56.dp FloatingActionButton height plus Scaffold margin without duplicating nav insets.
internal val FabListBottomPadding = 88.dp
private val CalendarDayMinTouchTarget = 48.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onNavigateToDetails: (Long) -> Unit,
    onNavigateToSettings: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val meetings by viewModel.meetings.collectAsState()
    val showConsentNotice by viewModel.showConsentNotice.collectAsState()
    val viewMode by viewModel.viewMode.collectAsState()
    val isRecording by viewModel.isRecording.collectAsState()
    val isStopping by viewModel.isStopping.collectAsState()
    val elapsedSeconds by viewModel.elapsedSeconds.collectAsState()
    val recordingError by viewModel.recordingError.collectAsState()
    val pendingFinalizations by viewModel.pendingFinalizations.collectAsState()
    val isRetryingPendingFinalizations by viewModel.isRetryingPendingFinalizations.collectAsState()

    LaunchedEffect(recordingError, resources) {
        recordingError?.let { message ->
            Toast.makeText(context, resources.getString(message), Toast.LENGTH_LONG).show()
            viewModel.clearRecordingError()
        }
    }

    var selectedCalendarDate by rememberSaveable { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        // The result map only holds the permissions that were requested, so RECORD_AUDIO is
        // missing whenever it was already granted and only POST_NOTIFICATIONS was asked for.
        // The view model checks the actual permission state and reports a denial.
        viewModel.toggleRecording()
    }

    fun handleRecordClick() {
        val permissionsToRequest = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionsToRequest.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (permissionsToRequest.isNotEmpty()) {
            permissionLauncher.launch(permissionsToRequest.toTypedArray())
        } else {
            viewModel.toggleRecording()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.title_meetings)) },
                actions = {
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(
                            imageVector = AppIcons.Settings,
                            contentDescription = stringResource(R.string.title_settings)
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { if (!isStopping) handleRecordClick() },
                containerColor = when {
                    isStopping -> MaterialTheme.colorScheme.surfaceVariant
                    isRecording -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.primary
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (isRecording || isStopping) AppIcons.Stop else AppIcons.Mic,
                        contentDescription = when {
                            isStopping -> stringResource(R.string.recording_stopping)
                            isRecording -> stringResource(R.string.action_stop_recording)
                            else -> stringResource(R.string.action_record)
                        }
                    )
                    if (isStopping) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.recording_stopping),
                            style = MaterialTheme.typography.labelLarge
                        )
                    } else if (isRecording) {
                        Spacer(modifier = Modifier.width(8.dp))
                        val locale = LocalLocale.current.platformLocale
                        val mins = elapsedSeconds / 60
                        val secs = elapsedSeconds % 60
                        Text(
                            text = String.format(locale, "%02d:%02d", mins, secs),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            ViewModeSegmentedBar(
                viewMode = viewMode,
                onViewModeSelected = viewModel::setViewMode
            )

            if (pendingFinalizations.isNotEmpty()) {
                PendingFinalizationBanner(
                    isRetrying = isRetryingPendingFinalizations,
                    onRetryClick = viewModel::retryPendingFinalizations
                )
            }

            if (viewMode == MainViewMode.LIST) {
                MeetingListView(
                    meetings = meetings,
                    onMeetingClick = onNavigateToDetails
                )
            } else {
                CalendarViewComponent(
                    meetings = meetings,
                    selectedDate = selectedCalendarDate,
                    onDateSelected = { selectedCalendarDate = it },
                    onMeetingClick = onNavigateToDetails
                )
            }
        }
    }

    if (showConsentNotice) {
        AlertDialog(
            onDismissRequest = { viewModel.acknowledgeConsentNotice() },
            title = { Text(text = stringResource(R.string.consent_notice_title)) },
            text = { Text(text = stringResource(R.string.consent_notice_message)) },
            confirmButton = {
                TextButton(onClick = { viewModel.acknowledgeConsentNotice() }) {
                    Text(text = stringResource(R.string.consent_notice_acknowledge))
                }
            }
        )
    }
}

@Composable
internal fun PendingFinalizationBanner(
    isRetrying: Boolean,
    onRetryClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                text = stringResource(R.string.notification_recording_save_pending_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.msg_recording_save_pending),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(modifier = Modifier.height(4.dp))
            TextButton(
                onClick = onRetryClick,
                enabled = !isRetrying,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text(text = stringResource(R.string.action_retry_save))
            }
        }
    }
}

@Composable
internal fun ViewModeSegmentedBar(
    viewMode: MainViewMode,
    onViewModeSelected: (MainViewMode) -> Unit,
    modifier: Modifier = Modifier
) {
    SingleChoiceSegmentedButtonRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        SegmentedButton(
            selected = viewMode == MainViewMode.LIST,
            onClick = { onViewModeSelected(MainViewMode.LIST) },
            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            icon = {
                Icon(
                    imageVector = AppIcons.List,
                    contentDescription = null
                )
            }
        ) {
            Text(text = stringResource(R.string.view_list))
        }
        SegmentedButton(
            selected = viewMode == MainViewMode.CALENDAR,
            onClick = { onViewModeSelected(MainViewMode.CALENDAR) },
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            icon = {
                Icon(
                    imageVector = AppIcons.CalendarMonth,
                    contentDescription = null
                )
            }
        ) {
            Text(text = stringResource(R.string.view_calendar))
        }
    }
}

@Composable
fun MeetingListView(
    meetings: List<MeetingEntity>,
    onMeetingClick: (Long) -> Unit
) {
    if (meetings.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stringResource(R.string.no_meetings),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    } else {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = FabListBottomPadding),
            modifier = Modifier.fillMaxSize()
        ) {
            items(meetings, key = { it.id }) { meeting ->
                MeetingItemCard(
                    meeting = meeting,
                    onClick = { onMeetingClick(meeting.id) }
                )
            }
        }
    }
}

@Composable
fun MeetingItemCard(
    meeting: MeetingEntity,
    onClick: () -> Unit
) {
    val locale = LocalLocale.current.platformLocale
    val formattedDate = remember(meeting.startTime, locale) {
        DateTimeFormatters.formatLocalizedDateTime(meeting.startTime, locale)
    }

    val durationSeconds = ((meeting.endTime - meeting.startTime) / 1000).coerceAtLeast(0L)
    val durationText = String.format(locale, "%02d:%02d", durationSeconds / 60, durationSeconds % 60)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = meeting.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = formattedDate,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = durationText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (meeting.isDamaged) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.warning_recording_damaged),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
fun CalendarViewComponent(
    meetings: List<MeetingEntity>,
    selectedDate: String?,
    onDateSelected: (String?) -> Unit,
    onMeetingClick: (Long) -> Unit
) {
    val locale = LocalLocale.current.platformLocale

    val groupedMeetings = remember(meetings) {
        meetings.groupBy { DateTimeFormatters.toIsoDateKey(it.startTime) }
    }

    var currentMonthIso by rememberSaveable {
        val initialMonth = meetings.firstOrNull()?.let {
            Instant.ofEpochMilli(it.startTime).atZone(ZoneId.systemDefault()).let { zdt ->
                YearMonth.of(zdt.year, zdt.month)
            }
        } ?: YearMonth.now()
        mutableStateOf(initialMonth.toString())
    }
    val currentMonth = remember(currentMonthIso) {
        runCatching { YearMonth.parse(currentMonthIso) }.getOrElse { YearMonth.now() }
    }

    val displayedDates = remember(groupedMeetings, selectedDate) {
        if (selectedDate != null) {
            listOf(selectedDate)
        } else {
            groupedMeetings.keys.sortedDescending()
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = FabListBottomPadding)
    ) {
        item(key = "month_calendar_card") {
            MonthCalendarCard(
                currentMonth = currentMonth,
                onPreviousMonth = { currentMonthIso = currentMonth.minusMonths(1).toString() },
                onNextMonth = { currentMonthIso = currentMonth.plusMonths(1).toString() },
                datesWithMeetings = groupedMeetings.keys,
                selectedDate = selectedDate,
                onDateClick = { clickedDate ->
                    onDateSelected(if (selectedDate == clickedDate) null else clickedDate)
                }
            )
        }

        if (selectedDate != null) {
            item(key = "selected_date_filter_row") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = true,
                        onClick = { onDateSelected(null) },
                        label = { Text("${DateTimeFormatters.formatLocalizedDate(selectedDate, locale)} ✕") }
                    )
                    FilterChip(
                        selected = false,
                        onClick = { onDateSelected(null) },
                        label = { Text(stringResource(R.string.filter_all_dates)) }
                    )
                }
            }
        }

        if (meetings.isEmpty() || (selectedDate != null && groupedMeetings[selectedDate].isNullOrEmpty())) {
            item(key = "calendar_empty_state") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.no_meetings),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(displayedDates, key = { it }) { dateStr ->
                val meetingsForDate = groupedMeetings[dateStr] ?: emptyList()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    Text(
                        text = DateTimeFormatters.formatLocalizedDate(dateStr, locale),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                    meetingsForDate.forEach { meeting ->
                        MeetingItemCard(
                            meeting = meeting,
                            onClick = { onMeetingClick(meeting.id) }
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun MonthCalendarCard(
    currentMonth: YearMonth,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    datesWithMeetings: Set<String>,
    selectedDate: String?,
    onDateClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val locale = LocalLocale.current.platformLocale
    val monthFormatter = remember(locale) { DateTimeFormatter.ofPattern("MMMM yyyy", locale) }
    val isoFormatter = remember { DateTimeFormatter.ISO_LOCAL_DATE }
    val daysOfWeek = remember(locale) { DateTimeFormatters.orderedWeekDays(locale) }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onPreviousMonth) {
                    Icon(
                        imageVector = AppIcons.KeyboardArrowLeft,
                        contentDescription = stringResource(R.string.action_previous_month)
                    )
                }
                Text(
                    text = currentMonth.format(monthFormatter),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = onNextMonth) {
                    Icon(
                        imageVector = AppIcons.KeyboardArrowRight,
                        contentDescription = stringResource(R.string.action_next_month)
                    )
                }
            }

            val leadingEmptyCells = DateTimeFormatters.leadingEmptyCells(currentMonth, locale)
            val daysInMonth = currentMonth.lengthOfMonth()
            val totalCells = ((leadingEmptyCells + daysInMonth + 6) / 7) * 7

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val minGridWidth = CalendarDayMinTouchTarget * 7
                val gridWidth = maxOf(maxWidth, minGridWidth)
                val scrollModifier = if (maxWidth < minGridWidth) {
                    Modifier.horizontalScroll(rememberScrollState())
                } else {
                    Modifier
                }

                Box(modifier = Modifier.fillMaxWidth().then(scrollModifier)) {
                    Column(modifier = Modifier.width(gridWidth)) {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            for (dow in daysOfWeek) {
                                Text(
                                    text = dow.getDisplayName(TextStyle.SHORT, locale),
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.Center,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        for (week in 0 until (totalCells / 7)) {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                for (dayIndex in 0 until 7) {
                                    val cellIndex = week * 7 + dayIndex
                                    val dayNumber = cellIndex - leadingEmptyCells + 1
                                    if (dayNumber in 1..daysInMonth) {
                                        val date: LocalDate = currentMonth.atDay(dayNumber)
                                        val dateStr = date.format(isoFormatter)
                                        val hasMeetings = datesWithMeetings.contains(dateStr)
                                        val isSelected = selectedDate == dateStr
                                        val accessibleDate = remember(date, locale) {
                                            DateTimeFormatters.formatAccessibleDate(date, locale)
                                        }
                                        val dayContentDescription = stringResource(
                                            if (hasMeetings) {
                                                R.string.calendar_day_with_meetings
                                            } else {
                                                R.string.calendar_day_no_meetings
                                            },
                                            accessibleDate
                                        )

                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(
                                                    minWidth = CalendarDayMinTouchTarget,
                                                    minHeight = CalendarDayMinTouchTarget
                                                )
                                                .selectable(
                                                    selected = isSelected,
                                                    role = Role.Button,
                                                    onClick = { onDateClick(dateStr) }
                                                )
                                                .semantics {
                                                    contentDescription = dayContentDescription
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .padding(2.dp)
                                                    .defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        when {
                                                            isSelected -> MaterialTheme.colorScheme.primary
                                                            hasMeetings -> MaterialTheme.colorScheme.primaryContainer
                                                            else -> MaterialTheme.colorScheme.surfaceVariant
                                                        }
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Column(
                                                    modifier = Modifier.clearAndSetSemantics {},
                                                    horizontalAlignment = Alignment.CenterHorizontally
                                                ) {
                                                    Text(
                                                        text = dayNumber.toString(),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        fontWeight = if (hasMeetings || isSelected) {
                                                            FontWeight.Bold
                                                        } else {
                                                            FontWeight.Normal
                                                        },
                                                        color = when {
                                                            isSelected -> MaterialTheme.colorScheme.onPrimary
                                                            hasMeetings -> MaterialTheme.colorScheme.onPrimaryContainer
                                                            else -> MaterialTheme.colorScheme.onSurface
                                                        }
                                                    )
                                                    if (hasMeetings) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(4.dp)
                                                                .clip(CircleShape)
                                                                .background(
                                                                    if (isSelected) MaterialTheme.colorScheme.onPrimary
                                                                    else MaterialTheme.colorScheme.primary
                                                                )
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        Spacer(
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(
                                                    minWidth = CalendarDayMinTouchTarget,
                                                    minHeight = CalendarDayMinTouchTarget
                                                )
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
