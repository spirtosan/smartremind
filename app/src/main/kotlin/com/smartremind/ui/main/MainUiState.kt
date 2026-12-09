package com.smartremind.ui.main

import com.smartremind.data.entity.TagEntity
import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.ListProgress
import com.smartremind.engine.TaskType

/** One row in the main list, pre-joined with its tags and read-time priority score. */
data class TaskListItem(
    val task: TaskEntity,
    val tags: List<TagEntity>,
    val score: Int?,
    val isSnoozedActive: Boolean,
    /** Lists feature (doc 03): the task's attached list, shown as a "3/12" chip that opens it. */
    val listProgress: ListProgress? = null
)

data class MainUiState(
    val overdue: List<TaskListItem> = emptyList(),
    val today: List<TaskListItem> = emptyList(),
    val upcoming: List<TaskListItem> = emptyList(),
    val someday: List<TaskListItem> = emptyList(),
    val allTags: List<TagEntity> = emptyList(),
    val selectedTagId: String? = null,
    val snoozePresetsMinutes: List<Long> = emptyList()
)

/** Quick-capture bar state (task 3, M2): plain capture is title + Save, everything else optional. */
data class QuickCaptureState(
    val title: String = "",
    val notes: String = "",
    val expanded: Boolean = false,
    val type: TaskType = TaskType.EVENT,
    val impact: Int = 1,
    val urgency: Int = 1,
    val tags: List<String> = emptyList(),
    val tagInput: String = "",
    val dueLocalDate: String? = null,
    val dueLocalTime: String? = null,
    val estimatedCost: String = "",
    /** D-42: opt-in per-task alarm mode; toggle hidden for SOMEDAY (never schedules anything). */
    val alarmMode: Boolean = false,
    /** Lists feature: also create an (empty) list attached to this task and open it. Default off. */
    val withList: Boolean = false
) {
    val canSave: Boolean get() = title.isNotBlank()
}

/** Attaches each task's list progress (if it has a list) to its row. */
fun MainUiState.withListProgress(progress: Map<String, ListProgress>): MainUiState {
    if (progress.isEmpty()) return this
    fun List<TaskListItem>.attach() = map { it.copy(listProgress = progress[it.task.id]) }
    return copy(overdue = overdue.attach(), today = today.attach(), upcoming = upcoming.attach(), someday = someday.attach())
}
