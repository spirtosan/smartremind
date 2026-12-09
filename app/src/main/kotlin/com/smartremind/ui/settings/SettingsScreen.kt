package com.smartremind.ui.settings

import android.Manifest
import android.app.AlarmManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.smartremind.R
import com.smartremind.data.repo.AiProvider
import com.smartremind.data.repo.AssistantLanguage
import com.smartremind.data.repo.AppLanguage
import com.smartremind.engine.TaskType
import com.smartremind.system.BackupManager
import com.smartremind.ui.common.AppTimePickerDialog
import com.smartremind.ui.common.HelpDotWithDialog
import com.smartremind.ui.common.ReminderOffsetEditor
import com.smartremind.ui.common.currentLocale
import com.smartremind.ui.common.formatLocalTime
import com.smartremind.ui.common.formatSnoozeDuration
import com.smartremind.ui.common.labelRes
import com.smartremind.ui.theme.ThemeModeRow
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val pendingImport by viewModel.pendingImport.collectAsState()
    val feedback by viewModel.feedback.collectAsState()
    val tags by viewModel.tags.collectAsState()
    val locale = currentLocale()
    val context = LocalContext.current
    val statuses = rememberPermissionStatuses()
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var editingTime by remember { mutableStateOf<TimeField?>(null) }
    var snoozeInput by remember { mutableStateOf("") }
    var defaultSnoozeInput by remember { mutableStateOf("") }
    var showTagManagement by remember { mutableStateOf(false) }
    var apiKeyVisible by rememberSaveable { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // D-32 first-enable flow: set right before launching the picker from the toggle, consumed
    // (and always cleared) when the picker result comes back — the "Backup folder" row launches
    // the same picker without ever setting this, so picking a folder there never touches the toggle.
    var enableAutoBackupAfterFolderPick by rememberSaveable { mutableStateOf(false) }

    val folderPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val enableAfterPick = enableAutoBackupAfterFolderPick
        enableAutoBackupAfterFolderPick = false
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            viewModel.onFolderPicked(uri.toString(), enableAfterPick)
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) viewModel.exportTo(uri.toString())
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.beginImportFrom(uri.toString())
    }

    LaunchedEffect(feedback) {
        val message = feedback?.let { settingsFeedbackMessage(context, it) } ?: return@LaunchedEffect
        coroutineScope.launch { snackbarHostState.showSnackbar(message) }
        viewModel.consumeFeedback()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) { data -> Snackbar(snackbarData = data) } },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.nav_back))
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            SettingsSectionTitle(R.string.settings_section_language)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppLanguage.entries.forEach { language ->
                    FilterChip(
                        selected = state.language == language,
                        onClick = { viewModel.setLanguage(language) },
                        // M6 part 1.5: each language names itself (hardcoded endonym), only the
                        // system-default option is localized.
                        label = { Text(language.endonym ?: stringResource(R.string.lang_system)) }
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            SettingsSectionTitle(R.string.settings_section_theme)
            ThemeModeRow()

            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            SettingsSectionTitle(R.string.settings_section_ai)
            Text(
                stringResource(R.string.settings_ai_provider),
                style = MaterialTheme.typography.bodyMedium
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp)
            ) {
                FilterChip(
                    selected = state.aiProvider == AiProvider.GEMINI,
                    onClick = { viewModel.setAiProvider(AiProvider.GEMINI) },
                    label = { Text(stringResource(R.string.settings_ai_provider_gemini)) }
                )
                FilterChip(
                    selected = state.aiProvider == AiProvider.DEEPSEEK,
                    onClick = { viewModel.setAiProvider(AiProvider.DEEPSEEK) },
                    label = { Text(stringResource(R.string.settings_ai_provider_deepseek)) }
                )
            }
            Text(
                stringResource(R.string.settings_ai_reply_language),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp)
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp)
            ) {
                AssistantLanguage.entries.forEach { language ->
                    FilterChip(
                        selected = state.assistantLanguage == language,
                        onClick = { viewModel.setAssistantLanguage(language) },
                        label = { Text(language.endonym ?: stringResource(R.string.settings_ai_reply_language_auto)) }
                    )
                }
            }
            Text(
                stringResource(R.string.settings_ai_reply_language_help),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)
            )
            // Only the active provider's key is shown/edited; the other is kept in settings untouched.
            val usingDeepSeek = state.aiProvider == AiProvider.DEEPSEEK
            OutlinedTextField(
                value = if (usingDeepSeek) state.deepSeekApiKey else state.geminiApiKey,
                onValueChange = { if (usingDeepSeek) viewModel.setDeepSeekApiKey(it) else viewModel.setGeminiApiKey(it) },
                label = {
                    Text(
                        stringResource(
                            if (usingDeepSeek) R.string.settings_ai_key_label_deepseek
                            else R.string.settings_ai_key_label
                        )
                    )
                },
                singleLine = true,
                visualTransformation = if (apiKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    TextButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                        Text(stringResource(if (apiKeyVisible) R.string.settings_ai_key_hide else R.string.settings_ai_key_show))
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
            )
            Text(
                stringResource(
                    if (usingDeepSeek) R.string.settings_ai_key_help_deepseek
                    else R.string.settings_ai_key_help
                ),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp)
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            SettingsSectionTitle(R.string.settings_section_quiet_hours, helpRes = R.string.help_settings_quiet_hours)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { editingTime = TimeField.QUIET_START }) {
                    Text(stringResource(R.string.settings_quiet_hours_start_value, formatLocalTime(state.quietHoursStart, locale)))
                }
                TextButton(onClick = { editingTime = TimeField.QUIET_END }) {
                    Text(stringResource(R.string.settings_quiet_hours_end_value, formatLocalTime(state.quietHoursEnd, locale)))
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            SettingsSectionTitle(R.string.settings_section_defaults)
            TextButton(onClick = { editingTime = TimeField.DEFAULT_ALL_DAY }) {
                Text(stringResource(R.string.settings_default_all_day_time_value, formatLocalTime(state.defaultAllDayTime, locale)))
            }
            OutlinedTextField(
                value = state.currency,
                onValueChange = viewModel::setCurrency,
                label = { Text(stringResource(R.string.settings_currency)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            SettingsSectionTitle(R.string.settings_section_snooze, helpRes = R.string.help_settings_snooze)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.snoozePresetsMinutes.forEach { minutes ->
                    InputChip(
                        selected = false,
                        onClick = {
                            viewModel.setSnoozePresetsMinutes(state.snoozePresetsMinutes - minutes)
                        },
                        label = { Text(formatSnoozeDuration(context, minutes)) },
                        trailingIcon = {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.capture_remove_tag), modifier = Modifier.size(16.dp))
                        }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                OutlinedTextField(
                    value = snoozeInput,
                    onValueChange = { snoozeInput = it },
                    placeholder = { Text(stringResource(R.string.settings_add_snooze_preset)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = {
                    val minutes = snoozeInput.toLongOrNull()
                    if (minutes != null && minutes > 0) {
                        viewModel.setSnoozePresetsMinutes((state.snoozePresetsMinutes + minutes).distinct().sorted())
                        snoozeInput = ""
                    }
                }) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.settings_add_snooze_preset))
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            SettingsSectionTitle(R.string.settings_section_reminder_offsets, helpRes = R.string.help_settings_reminder_offsets)
            listOf(TaskType.EVENT, TaskType.ANNIVERSARY, TaskType.DEADLINE).forEach { type ->
                ReminderOffsetsForType(
                    type = type,
                    offsets = state.defaultReminderOffsets[type].orEmpty(),
                    onChange = { viewModel.setDefaultReminderOffsets(type, it) }
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            SettingsSectionTitle(R.string.settings_section_tags)
            TextButton(onClick = { showTagManagement = true }) {
                Text(
                    if (tags.isEmpty()) stringResource(R.string.settings_tags_empty)
                    else pluralStringResource(R.plurals.settings_tags_count, tags.size, tags.size)
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            SettingsSectionTitle(R.string.settings_section_alarms_notifications)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                PermissionRow(
                    titleRes = R.string.settings_notifications_permission,
                    statusRes = if (statuses.notificationsGranted) R.string.settings_notifications_granted else R.string.settings_notifications_not_granted,
                    actionable = !statuses.notificationsGranted,
                    onClick = { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.settings_exact_alarms))
                        HelpDotWithDialog(R.string.help_settings_exact_alarms)
                    }
                    Text(stringResource(R.string.settings_exact_alarms_subtitle), style = MaterialTheme.typography.bodySmall)
                    if (state.exactAlarmsOptIn && !statuses.exactAlarmsGrantedByOs) {
                        Text(
                            stringResource(R.string.settings_exact_alarms_needs_grant),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.clickableOpenExactAlarmSettings(context)
                        )
                    }
                }
                Switch(
                    checked = state.exactAlarmsOptIn,
                    onCheckedChange = { checked ->
                        viewModel.setExactAlarmsOptIn(checked)
                        if (checked && !statuses.exactAlarmsGrantedByOs) {
                            openExactAlarmSettings(context)
                        }
                    }
                )
            }

            PermissionRow(
                titleRes = R.string.settings_battery_optimization,
                statusRes = if (statuses.batteryOptimizationIgnored) R.string.settings_battery_optimization_ignored else R.string.settings_battery_optimization_restricted,
                actionable = !statuses.batteryOptimizationIgnored,
                onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri())
                    )
                }
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                OutlinedTextField(
                    value = defaultSnoozeInput,
                    onValueChange = { defaultSnoozeInput = it },
                    label = { Text(stringResource(R.string.settings_default_snooze_duration)) },
                    placeholder = {
                        Text(stringResource(R.string.settings_default_snooze_duration_value, formatSnoozeDuration(context, state.defaultSnoozeDurationMinutes)))
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = {
                    val minutes = defaultSnoozeInput.toLongOrNull()
                    if (minutes != null && minutes > 0) {
                        viewModel.setDefaultSnoozeDurationMinutes(minutes)
                        defaultSnoozeInput = ""
                    }
                }) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.settings_default_snooze_duration))
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            SettingsSectionTitle(R.string.settings_section_backup)

            val folderDisplayName = state.backupFolderUri?.let { uri ->
                remember(uri) { BackupManager.folderDisplayName(context, uri) }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.settings_auto_backup))
                        HelpDotWithDialog(R.string.help_settings_auto_backup)
                    }
                    Text(stringResource(R.string.settings_auto_backup_subtitle), style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = state.autoBackupEnabled,
                    onCheckedChange = { checked ->
                        if (checked && state.backupFolderUri == null) {
                            enableAutoBackupAfterFolderPick = true
                            folderPickerLauncher.launch(null)
                        } else {
                            viewModel.setAutoBackupEnabled(checked)
                        }
                    }
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        enableAutoBackupAfterFolderPick = false
                        folderPickerLauncher.launch(null)
                    }
                    .padding(vertical = 8.dp)
            ) {
                Text(stringResource(R.string.settings_backup_folder_label))
                Text(
                    text = folderDisplayName?.let { stringResource(R.string.settings_backup_folder_value, it) }
                        ?: stringResource(R.string.settings_backup_folder_not_set),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
            TextButton(onClick = { viewModel.backupNow() }) {
                Text(stringResource(R.string.settings_backup_now))
            }
            TextButton(onClick = { exportLauncher.launch(viewModel.suggestedExportFileName()) }) {
                Text(stringResource(R.string.settings_export_data))
            }
            TextButton(onClick = { importLauncher.launch(arrayOf("application/json")) }) {
                Text(stringResource(R.string.settings_import_data))
            }
        }
    }

    pendingImport?.let { pending ->
        AlertDialog(
            onDismissRequest = viewModel::cancelPendingImport,
            title = { Text(stringResource(R.string.settings_import_confirm_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.settings_import_confirm_message))
                    Text(
                        pluralStringResource(R.plurals.import_count_tasks, pending.counts.tasks, pending.counts.tasks),
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    Text(pluralStringResource(R.plurals.import_count_reminder_rules, pending.counts.reminderRules, pending.counts.reminderRules))
                    Text(pluralStringResource(R.plurals.import_count_tags, pending.counts.tags, pending.counts.tags))
                    Text(pluralStringResource(R.plurals.import_count_completions, pending.counts.completions, pending.counts.completions))
                    Text(pluralStringResource(R.plurals.import_count_meter_readings, pending.counts.meterReadings, pending.counts.meterReadings))
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmImport() }) {
                    Text(stringResource(R.string.settings_import_confirm_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelPendingImport) {
                    Text(stringResource(R.string.settings_import_confirm_cancel))
                }
            }
        )
    }

    editingTime?.let { field ->
        val initial = when (field) {
            TimeField.QUIET_START -> state.quietHoursStart
            TimeField.QUIET_END -> state.quietHoursEnd
            TimeField.DEFAULT_ALL_DAY -> state.defaultAllDayTime
        }
        AppTimePickerDialog(
            initial = initial,
            onDismiss = { editingTime = null },
            onConfirm = { time ->
                when (field) {
                    TimeField.QUIET_START -> viewModel.setQuietHours(time, state.quietHoursEnd)
                    TimeField.QUIET_END -> viewModel.setQuietHours(state.quietHoursStart, time)
                    TimeField.DEFAULT_ALL_DAY -> viewModel.setDefaultAllDayTime(time)
                }
            }
        )
    }

    if (showTagManagement) {
        TagManagementDialog(
            tags = tags,
            onDelete = viewModel::deleteTag,
            onDismiss = { showTagManagement = false }
        )
    }
}

private enum class TimeField { QUIET_START, QUIET_END, DEFAULT_ALL_DAY }

/** M6 part 1.5 (D-41): lists every tag with a per-tag delete action; no rename in v1. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TagManagementDialog(
    tags: List<com.smartremind.data.entity.TagEntity>,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pendingDelete by remember { mutableStateOf<com.smartremind.data.entity.TagEntity?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_section_tags)) },
        text = {
            if (tags.isEmpty()) {
                Text(stringResource(R.string.settings_tags_empty))
            } else {
                Column {
                    tags.forEach { tag ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                        ) {
                            Text("#${tag.name}", modifier = Modifier.weight(1f))
                            IconButton(onClick = { pendingDelete = tag }) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.settings_tags_delete_tag))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.settings_tags_close))
            }
        }
    )

    pendingDelete?.let { tag ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.settings_tags_delete_confirm_title, tag.name)) },
            text = { Text(stringResource(R.string.settings_tags_delete_confirm_message)) },
            confirmButton = {
                TextButton(onClick = { onDelete(tag.id); pendingDelete = null }) {
                    Text(stringResource(R.string.detail_delete_confirm_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.detail_delete_confirm_cancel))
                }
            }
        )
    }
}

@Composable
private fun SettingsSectionTitle(res: Int, helpRes: Int? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
        Text(text = stringResource(res), style = MaterialTheme.typography.titleMedium)
        helpRes?.let { HelpDotWithDialog(it) }
    }
}

/** M5: maps a one-shot [SettingsFeedback] event to its localized snackbar message. */
private fun settingsFeedbackMessage(context: android.content.Context, feedback: SettingsFeedback): String = when (feedback) {
    SettingsFeedback.BackupNowSuccess -> context.getString(R.string.settings_backup_now_success)
    SettingsFeedback.BackupNowFailure -> context.getString(R.string.settings_backup_now_failure)
    SettingsFeedback.BackupNoFolder -> context.getString(R.string.settings_backup_no_folder)
    SettingsFeedback.ExportSuccess -> context.getString(R.string.settings_export_success)
    SettingsFeedback.ExportFailure -> context.getString(R.string.settings_export_failure)
    is SettingsFeedback.ImportParseFailed -> when (feedback.error) {
        is ImportParseError.Malformed -> context.getString(R.string.settings_import_error_malformed)
        is ImportParseError.UnsupportedSchemaVersion -> context.getString(R.string.settings_import_error_unsupported_schema)
    }
    SettingsFeedback.ImportSafetyExportFailed -> context.getString(R.string.settings_import_error_safety_export_failed)
    SettingsFeedback.ImportSuccess -> context.getString(R.string.settings_import_success)
    SettingsFeedback.ImportFailure -> context.getString(R.string.settings_import_failure)
}

/** Status row for an OS-level permission/exemption: name, current status, tap-to-fix when not granted. */
@Composable
private fun PermissionRow(titleRes: Int, statusRes: Int, actionable: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .let { if (actionable) it.clickableRow(onClick) else it }
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(titleRes))
            Text(
                stringResource(statusRes),
                style = MaterialTheme.typography.bodySmall,
                color = if (actionable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun Modifier.clickableRow(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)

private fun Modifier.clickableOpenExactAlarmSettings(context: android.content.Context): Modifier =
    this.clickable(onClick = { openExactAlarmSettings(context) })

private fun openExactAlarmSettings(context: android.content.Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri())
        )
    }
}

private data class PermissionStatuses(
    val notificationsGranted: Boolean,
    val exactAlarmsGrantedByOs: Boolean,
    val batteryOptimizationIgnored: Boolean
)

private fun computePermissionStatuses(context: android.content.Context): PermissionStatuses {
    val notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val alarmManager = ContextCompat.getSystemService(context, AlarmManager::class.java)
    val exactAlarmsGrantedByOs = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager?.canScheduleExactAlarms() == true
    val powerManager = ContextCompat.getSystemService(context, PowerManager::class.java)
    val batteryOptimizationIgnored = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
    return PermissionStatuses(notificationsGranted, exactAlarmsGrantedByOs, batteryOptimizationIgnored)
}

/** Re-checks OS permission/exemption status whenever the host activity resumes (e.g. back from system Settings). */
@Composable
private fun rememberPermissionStatuses(): PermissionStatuses {
    val context = LocalContext.current
    var statuses by remember { mutableStateOf(computePermissionStatuses(context)) }
    DisposableEffect(context) {
        val activity = context as? ComponentActivity
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) statuses = computePermissionStatuses(context)
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }
    return statuses
}

@Composable
private fun ReminderOffsetsForType(
    type: TaskType,
    offsets: List<String>,
    onChange: (List<String>) -> Unit
) {
    Column(modifier = Modifier.padding(bottom = 12.dp)) {
        Text(stringResource(type.labelRes()), style = MaterialTheme.typography.bodyLarge)
        ReminderOffsetEditor(
            offsets = offsets,
            onAdd = { iso -> onChange((offsets + iso).distinct()) },
            onRemove = { iso -> onChange(offsets - iso) },
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}
