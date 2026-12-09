package com.smartremind.di

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.smartremind.ui.detail.TaskDetailViewModel
import com.smartremind.ui.main.MainViewModel
import com.smartremind.ui.meter.MeterReadingsViewModel
import com.smartremind.ui.review.WeeklyReviewViewModel
import com.smartremind.ui.assistant.AssistantViewModel
import com.smartremind.ui.completed.CompletedViewModel
import com.smartremind.ui.lists.ListDetailViewModel
import com.smartremind.ui.lists.ListsViewModel
import com.smartremind.ui.settings.SettingsViewModel

/** Injects repositories only — no ViewModel may reference a DAO or the database directly (CLAUDE.md). */
class ViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {

    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return when (modelClass) {
            MainViewModel::class.java -> MainViewModel(
                taskRepository = container.taskRepository,
                completionRepository = container.completionRepository,
                tagRepository = container.tagRepository,
                reminderRuleRepository = container.reminderRuleRepository,
                settingsRepository = container.settingsRepository,
                meterRepository = container.meterRepository,
                checklistRepository = container.checklistRepository
            ) as T

            TaskDetailViewModel::class.java -> TaskDetailViewModel(
                taskRepository = container.taskRepository,
                tagRepository = container.tagRepository,
                reminderRuleRepository = container.reminderRuleRepository,
                completionRepository = container.completionRepository,
                settingsRepository = container.settingsRepository,
                windowConversionRepository = container.windowConversionRepository,
                checklistRepository = container.checklistRepository
            ) as T

            SettingsViewModel::class.java -> SettingsViewModel(
                settingsRepository = container.settingsRepository,
                languageRepository = container.languageRepository,
                backupSettingsRepository = container.backupSettingsRepository,
                backupFileWriter = container.backupFileWriter,
                backupRepository = container.backupRepository,
                importRepository = container.importRepository,
                tagRepository = container.tagRepository,
                appVersion = com.smartremind.BuildConfig.VERSION_NAME
            ) as T

            MeterReadingsViewModel::class.java -> MeterReadingsViewModel(
                meterRepository = container.meterRepository,
                meterSeedRepository = container.meterSeedRepository,
                taskRepository = container.taskRepository,
                settingsRepository = container.settingsRepository
            ) as T

            WeeklyReviewViewModel::class.java -> WeeklyReviewViewModel(
                taskRepository = container.taskRepository,
                completionRepository = container.completionRepository,
                settingsRepository = container.settingsRepository
            ) as T

            AssistantViewModel::class.java -> AssistantViewModel(
                agentEngine = container.agentEngine,
                taskRepository = container.taskRepository,
                canRingExactAlarms = { container.canRingExactAlarms() }
            ) as T

            CompletedViewModel::class.java -> CompletedViewModel(
                taskRepository = container.taskRepository,
                tagRepository = container.tagRepository
            ) as T

            ListsViewModel::class.java -> ListsViewModel(
                checklistRepository = container.checklistRepository,
                taskRepository = container.taskRepository,
                agentEngine = container.agentEngine
            ) as T

            ListDetailViewModel::class.java -> ListDetailViewModel(
                checklistRepository = container.checklistRepository,
                taskRepository = container.taskRepository,
                agentEngine = container.agentEngine
            ) as T

            else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
