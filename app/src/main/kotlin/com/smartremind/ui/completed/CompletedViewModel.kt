package com.smartremind.ui.completed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.TagRepository
import com.smartremind.data.repo.TaskRepository
import com.smartremind.engine.TaskStatus
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Backs the Completed screen: the list of one-shot tasks that were marked Done, with per-task
 * delete and a "Clear all". Delete here is the same soft-delete the task detail screen uses, so a
 * cleared task leaves the app entirely (it is not sent back to the main list).
 */
class CompletedViewModel(
    private val taskRepository: TaskRepository,
    private val tagRepository: TagRepository,
    private val nowProvider: () -> Long = System::currentTimeMillis
) : ViewModel() {

    val uiState: StateFlow<CompletedUiState> = combine(
        taskRepository.observeCompleted(),
        tagRepository.observeTaskTagMap()
    ) { tasks, tagMap ->
        CompletedUiState(
            items = tasks.map { task -> CompletedTaskItem(task, tagMap[task.id].orEmpty()) }
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, CompletedUiState())

    fun delete(task: TaskEntity) = viewModelScope.launch {
        taskRepository.softDelete(task.id, nowProvider())
    }

    /**
     * Put a done/skipped one-time task back on the main list (2026-09-26). Status returns to
     * ACTIVE; the engine's re-arm pass (triggered by the write) recomputes its fire time. Its
     * completion history is kept — it really was marked done once. If its time has already
     * passed it appears as overdue.
     */
    fun restore(task: TaskEntity) = viewModelScope.launch {
        taskRepository.update(task.copy(status = TaskStatus.ACTIVE, nextFireAt = null, snoozedUntil = null), nowProvider())
    }

    fun clearAll() = viewModelScope.launch {
        taskRepository.clearCompleted(nowProvider())
    }
}
