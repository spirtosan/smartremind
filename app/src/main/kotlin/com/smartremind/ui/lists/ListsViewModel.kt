package com.smartremind.ui.lists

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smartremind.agent.AgentEngine
import com.smartremind.data.repo.ChecklistRepository
import com.smartremind.data.repo.ChecklistSummary
import com.smartremind.data.repo.TaskRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ListRow(val summary: ChecklistSummary, val taskTitle: String?)

data class ListsUiState(val rows: List<ListRow> = emptyList(), val loaded: Boolean = false)

/** The Lists screen: every live list with its progress + linked reminder, plus the assistant bar. */
class ListsViewModel(
    private val checklistRepository: ChecklistRepository,
    taskRepository: TaskRepository,
    agentEngine: AgentEngine,
) : ViewModel() {

    val uiState: StateFlow<ListsUiState> = combine(
        checklistRepository.observeSummaries(),
        taskRepository.observeActive(),
    ) { summaries, tasks ->
        val titles = tasks.filter { it.deletedAt == null }.associate { it.id to it.title }
        ListsUiState(summaries.map { ListRow(it, it.list.taskId?.let(titles::get)) }, loaded = true)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ListsUiState())

    val chat = ListChatController(
        scope = viewModelScope,
        engine = agentEngine,
        context = { ListContext.forListsScreen(checklistRepository.getSummaries()) },
    )

    /** Manual "New list": creates it and hands back its id so the screen can open it. */
    fun createList(title: String, onCreated: (String) -> Unit) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val list = checklistRepository.createList(clean, taskId = null, itemTexts = emptyList())
            onCreated(list.id)
        }
    }
}
