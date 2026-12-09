package com.smartremind.ui.completed

import com.smartremind.data.entity.TagEntity
import com.smartremind.data.entity.TaskEntity

/** One row on the Completed screen: a finished (status DONE) task, pre-joined with its tags. */
data class CompletedTaskItem(
    val task: TaskEntity,
    val tags: List<TagEntity>
)

data class CompletedUiState(
    val items: List<CompletedTaskItem> = emptyList()
)
