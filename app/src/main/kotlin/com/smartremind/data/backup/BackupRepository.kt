package com.smartremind.data.backup

import com.smartremind.data.backup.dto.ExportSettingsDto
import com.smartremind.data.dao.ChecklistDao
import com.smartremind.data.dao.CompletionLogDao
import com.smartremind.data.dao.MeterReadingDao
import com.smartremind.data.dao.ReminderRuleDao
import com.smartremind.data.dao.TagDao
import com.smartremind.data.dao.TaskDao
import com.smartremind.data.dao.TaskTagDao
import com.smartremind.data.repo.LanguageRepository
import com.smartremind.data.repo.MeterSeedRepository
import com.smartremind.data.repo.SettingsRepository
import com.smartremind.data.repo.WeeklyReviewSeedRepository
import kotlinx.coroutines.flow.first

/** UI/ViewModels talk only to this repo, never the DAOs directly (M2/M3 repo pattern). Builds the D-30 export snapshot. */
interface BackupRepository {
    suspend fun buildSnapshot(): BackupSnapshot
}

internal class RoomBackupRepository(
    private val taskDao: TaskDao,
    private val reminderRuleDao: ReminderRuleDao,
    private val tagDao: TagDao,
    private val taskTagDao: TaskTagDao,
    private val completionLogDao: CompletionLogDao,
    private val meterReadingDao: MeterReadingDao,
    private val settingsRepository: SettingsRepository,
    private val languageRepository: LanguageRepository,
    private val meterSeedRepository: MeterSeedRepository,
    private val weeklyReviewSeedRepository: WeeklyReviewSeedRepository,
    private val checklistDao: ChecklistDao
) : BackupRepository {

    override suspend fun buildSnapshot(): BackupSnapshot {
        val settings = settingsRepository.settings.first()
        val settingsDto = ExportSettingsDto(
            quietHoursStart = settings.quietHoursStart.toString(),
            quietHoursEnd = settings.quietHoursEnd.toString(),
            defaultAllDayTime = settings.defaultAllDayTime.toString(),
            currency = settings.currency,
            defaultReminderOffsets = settings.defaultReminderOffsets.entries.associate { (type, offsets) -> type.name to offsets },
            snoozePresetsMinutes = settings.snoozePresets.map { it.toMinutes() },
            defaultSnoozeDurationMinutes = settings.defaultSnoozeDuration.toMinutes(),
            weeklyReviewTaskId = weeklyReviewSeedRepository.seededTaskId(),
            seededMeterNames = meterSeedRepository.getAllSeeded(),
            uiLanguage = languageRepository.get().tag
        )
        return BackupSnapshot(
            tasks = taskDao.getAllForExport(),
            reminderRules = reminderRuleDao.getAllForExport(),
            tags = tagDao.observeAll().first(),
            taskTags = taskTagDao.observeAll().first(),
            completions = completionLogDao.getAllForExport(),
            meterReadings = meterReadingDao.observeAll().first(),
            settings = settingsDto,
            checklists = checklistDao.getAllListsForExport(),
            checklistItems = checklistDao.getAllItemsForExport()
        )
    }
}
