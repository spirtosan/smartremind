package com.smartremind.data.backup

import com.smartremind.data.backup.dto.ExportSettingsDto
import com.smartremind.data.entity.ChecklistEntity
import com.smartremind.data.entity.ChecklistItemEntity
import com.smartremind.data.entity.CompletionLogEntity
import com.smartremind.data.entity.MeterReadingEntity
import com.smartremind.data.entity.ReminderRuleEntity
import com.smartremind.data.entity.TagEntity
import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.entity.TaskTagEntity

/** Everything [ExportEngine] needs to build an [com.smartremind.data.backup.dto.ExportFile], already read from storage. */
data class BackupSnapshot(
    val tasks: List<TaskEntity>,
    val reminderRules: List<ReminderRuleEntity>,
    val tags: List<TagEntity>,
    val taskTags: List<TaskTagEntity>,
    val completions: List<CompletionLogEntity>,
    val meterReadings: List<MeterReadingEntity>,
    val settings: ExportSettingsDto,
    val checklists: List<ChecklistEntity> = emptyList(),
    val checklistItems: List<ChecklistItemEntity> = emptyList()
)
