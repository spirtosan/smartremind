package com.smartremind.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imeNestedScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.Alignment
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.smartremind.R
import com.smartremind.ui.common.HelpDotWithDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onOpenSettings: () -> Unit,
    onOpenTask: (String) -> Unit,
    onOpenMeterReadings: () -> Unit,
    onOpenWeeklyReview: () -> Unit,
    onOpenAssistant: () -> Unit,
    onOpenCompleted: () -> Unit,
    onOpenLists: () -> Unit,
    onOpenList: (String) -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val openListRequest by viewModel.openListRequest.collectAsState()

    // Capture bar saved a task with "With list" ON → open its new list so the user can fill it.
    LaunchedEffect(openListRequest) {
        val listId = openListRequest ?: return@LaunchedEffect
        viewModel.consumeOpenListRequest()
        onOpenList(listId)
    }
    val capture by viewModel.capture.collectAsState()
    val pendingUndo by viewModel.pendingUndo.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    // 5-second UNDO after Done/Skip (2026-09-26). A new Done/Skip replaces the previous bar.
    LaunchedEffect(pendingUndo) {
        val undo = pendingUndo ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val timeout = launch {
            delay(UNDO_WINDOW_MILLIS)
            snackbarHostState.currentSnackbarData?.dismiss()
        }
        val message = context.getString(
            if (undo.skipped) R.string.undo_skipped_message else R.string.undo_done_message,
            undo.title,
        )
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = context.getString(R.string.undo_action),
            duration = SnackbarDuration.Indefinite,
        )
        timeout.cancel()
        if (result == SnackbarResult.ActionPerformed) viewModel.undo(undo) else viewModel.clearUndo(undo)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    // Lists feature (doc 03): shopping / packing lists.
                    IconButton(onClick = onOpenLists) {
                        Icon(painterResource(R.drawable.ic_checklist), contentDescription = stringResource(R.string.lists_title))
                    }
                    IconButton(onClick = onOpenMeterReadings) {
                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = stringResource(R.string.action_meter_readings))
                    }
                    IconButton(onClick = onOpenWeeklyReview) {
                        Icon(Icons.Filled.DateRange, contentDescription = stringResource(R.string.action_weekly_review))
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.action_settings))
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = onOpenAssistant) {
                Text(stringResource(R.string.assistant_open))
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            // M6 part 1.5: the capture panel, tag filter and legend are items in the same LazyColumn as
            // the task list (rather than siblings above a separate LazyColumn) so the whole screen
            // scrolls as one unit — otherwise the expanded capture panel had no way to scroll into view
            // past the IME, since it lived outside any scrollable container. imePadding() reserves room
            // for the keyboard at the bottom of that shared scroll.
            MainScreenList(
                uiState = uiState,
                capture = capture,
                viewModel = viewModel,
                onOpenTask = onOpenTask,
                onOpenList = onOpenList,
                modifier = Modifier
                    .padding(innerPadding)
                    .imePadding()
            )
            // Bottom-left counterpart to the Assistant FAB (bottom-right): opens the Completed screen.
            ExtendedFloatingActionButton(
                onClick = onOpenCompleted,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(innerPadding)
                    .padding(16.dp)
            ) {
                Text(stringResource(R.string.completed_open))
            }
            // Lists feature: easy thumb reach between Completed and Assistant (the top-bar icon is too far).
            // Round icon button so three bottom buttons fit on narrow phones in BG/RU too.
            FloatingActionButton(
                onClick = onOpenLists,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(innerPadding)
                    .padding(16.dp)
            ) {
                Icon(painterResource(R.drawable.ic_checklist), contentDescription = stringResource(R.string.lists_title))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MainScreenList(
    uiState: MainUiState,
    capture: QuickCaptureState,
    viewModel: MainViewModel,
    onOpenTask: (String) -> Unit,
    onOpenList: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val sections = listOf(
        R.string.section_overdue to uiState.overdue,
        R.string.section_today to uiState.today,
        R.string.section_upcoming to uiState.upcoming,
        R.string.section_someday to uiState.someday
    ).filter { it.second.isNotEmpty() }

    LazyColumn(modifier = modifier.fillMaxSize().imeNestedScroll()) {
        item {
            CaptureBar(
                state = capture,
                allTags = uiState.allTags.map { it.name },
                onTitleChange = viewModel::setCaptureTitle,
                onNotesChange = viewModel::setCaptureNotes,
                onExpandToggle = { viewModel.setCaptureExpanded(!capture.expanded) },
                onTypeChange = viewModel::setCaptureType,
                onImpactChange = viewModel::setCaptureImpact,
                onUrgencyChange = viewModel::setCaptureUrgency,
                onTagInputChange = viewModel::setCaptureTagInput,
                onAddTag = viewModel::addCaptureTag,
                onRemoveTag = viewModel::removeCaptureTag,
                onToggleTag = viewModel::toggleCaptureTag,
                onDueDateChange = viewModel::setCaptureDueDate,
                onDueTimeChange = viewModel::setCaptureDueTime,
                onCostChange = viewModel::setCaptureCost,
                onAlarmModeChange = viewModel::setCaptureAlarmMode,
                onWithListChange = viewModel::setCaptureWithList,
                onSave = viewModel::saveCapture
            )
        }
        item {
            TagFilterRow(
                allTags = uiState.allTags,
                selectedTagId = uiState.selectedTagId,
                onSelectTag = viewModel::selectTag
            )
        }
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp)
            ) {
                Text(stringResource(R.string.list_priority_legend_label), style = MaterialTheme.typography.bodySmall)
                HelpDotWithDialog(R.string.help_priority_chip)
                // What Done / Skip / Snooze do (users weren't sure — 2026-09-26).
                Text(
                    stringResource(R.string.list_actions_legend_label),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 16.dp)
                )
                HelpDotWithDialog(R.string.help_row_actions)
            }
        }
        if (sections.isEmpty()) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(top = 64.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.list_empty))
                }
            }
        } else {
            sections.forEach { (headerRes, items) ->
                item {
                    Text(
                        text = stringResource(headerRes),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
                items(items, key = { it.task.id }) { item ->
                    TaskItemRow(
                        item = item,
                        snoozePresetsMinutes = uiState.snoozePresetsMinutes,
                        onClick = { onOpenTask(item.task.id) },
                        onOpenList = { item.listProgress?.let { onOpenList(it.listId) } },
                        onDone = { viewModel.onDone(item.task) },
                        onSkip = { viewModel.onSkip(item.task) },
                        onSnooze = { minutes -> viewModel.onSnooze(item.task, minutes) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TagFilterRow(
    allTags: List<com.smartremind.data.entity.TagEntity>,
    selectedTagId: String?,
    onSelectTag: (String?) -> Unit
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    ) {
        item {
            FilterChip(
                selected = selectedTagId == null,
                onClick = { onSelectTag(null) },
                label = { Text(stringResource(R.string.tag_filter_all)) }
            )
        }
        items(allTags, key = { it.id }) { tag ->
            FilterChip(
                selected = selectedTagId == tag.id,
                onClick = { onSelectTag(if (selectedTagId == tag.id) null else tag.id) },
                label = { Text("#${tag.name}") }
            )
        }
    }
}

/** How long Done/Skip can be undone from the main list. */
private const val UNDO_WINDOW_MILLIS = 5_000L
