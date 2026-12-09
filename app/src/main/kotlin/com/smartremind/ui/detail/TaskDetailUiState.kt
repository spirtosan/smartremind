package com.smartremind.ui.detail

import com.smartremind.engine.RecurrenceAnchor
import com.smartremind.engine.RecurrenceFrequency
import com.smartremind.engine.TaskStatus
import com.smartremind.engine.TaskType
import java.time.DayOfWeek

/**
 * Editable form mirroring every nullable Task column (DATA_MODEL.md single-table design).
 * The edit screen shows/hides sections by [type]; switching type never clears other fields
 * (per task 6: "type is mutable ... keeps id/tags/log").
 */
data class TaskDetailUiState(
    val taskId: String = "",
    val isLoaded: Boolean = false,
    val title: String = "",
    val notes: String = "",
    val type: TaskType = TaskType.EVENT,
    val status: TaskStatus = TaskStatus.ACTIVE,
    val impact: Int = 1,
    val urgency: Int = 1,
    val estimatedCost: String = "",
    /** D-42: opt-in per-task alarm mode; toggle hidden for SOMEDAY (never schedules anything). */
    val alarmMode: Boolean = false,
    val dueLocalDate: String? = null,
    val dueLocalTime: String? = null,
    val notBefore: String? = null,
    val recFreq: RecurrenceFrequency = RecurrenceFrequency.DAILY,
    val recInterval: String = "1",
    val recAnchor: RecurrenceAnchor = RecurrenceAnchor.CALENDAR,
    val recDaysOfWeek: Set<DayOfWeek> = emptySet(),
    val recDayOfMonth: String = "",
    val recTimesOfDay: List<String> = emptyList(),
    val recEndDate: String? = null,
    /** Cancelled days / single times (tasks.skip_dates CSV, see engine SkipSet); edited as a whole. */
    val skipDates: String? = null,
    val nagIntervalHours: String = "",
    val stockQty: String = "",
    val dosePerIntake: String = "",
    val restockLeadDays: String = "",
    val stockRecordedAt: String? = null,
    /** D-26: computed at read time, shown alongside the editable stock fields — never edited directly. */
    val remainingStock: Double? = null,
    val runOutDate: String? = null,
    val boughtQuantity: String = "",
    val showRestockDialog: Boolean = false,
    val meterName: String = "",
    val meterInterval: String = "",
    val lastDoneMeter: String = "",
    val windowHint: String = "",
    /** D-25: pending "date learned" input for WINDOW -> DEADLINE conversion; unrelated to dueLocalDate/Time. */
    val dateLearnedDate: String? = null,
    val dateLearnedTime: String? = null,
    val reminderOffsets: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    /** D-39 tag picker: every existing tag name in the system, shown as toggle chips so the user never retypes one. */
    val allTags: List<String> = emptyList(),
    val tagInput: String = "",
    val justSaved: Boolean = false,
    val justDeleted: Boolean = false,
    /** Lists feature (doc 03): the task's attached list, if any, and its progress. */
    val linkedListId: String? = null,
    val linkedListDone: Int = 0,
    val linkedListTotal: Int = 0,
    /** The "List" switch (default off; on when a list is attached). Applied on Save. */
    val withList: Boolean = false,
    /** Save created a new list → open it instead of just going back. */
    val openListAfterSave: String? = null
) {
    val canSave: Boolean get() = title.isNotBlank()
}
