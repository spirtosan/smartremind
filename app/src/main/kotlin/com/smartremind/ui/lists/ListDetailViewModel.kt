package com.smartremind.ui.lists

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smartremind.agent.AgentEngine
import com.smartremind.data.entity.ChecklistEntity
import com.smartremind.data.entity.ChecklistItemEntity
import com.smartremind.data.repo.ChecklistOrder
import com.smartremind.data.repo.ChecklistRepository
import com.smartremind.data.repo.TaskRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ListDetailUiState(
    val listId: String? = null,
    val loaded: Boolean = false,
    /** Loaded but missing/deleted — the screen goes back. */
    val gone: Boolean = false,
    val title: String = "",
    val items: List<ChecklistItemEntity> = emptyList(),
    val taskId: String? = null,
    val taskTitle: String? = null,
) {
    val done: Int get() = items.count { it.done }
    val total: Int get() = items.size
}

/** A change the user can take back from the snackbar: the exact rows to write back. */
data class ListUndo(
    val kind: Kind,
    val label: String,
    val lists: List<ChecklistEntity> = emptyList(),
    val items: List<ChecklistItemEntity> = emptyList(),
) {
    enum class Kind { ITEM_DELETED, ALL_UNCHECKED, DONE_CLEARED }
}

/**
 * One list, edited by hand (add / tick / edit / delete / uncheck all / rename / share / delete list)
 * AND by the assistant bar at the bottom, which always knows this list is the one on screen.
 * Activity-scoped (like the other screens): [open] switches lists and starts a fresh chat.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ListDetailViewModel(
    private val checklistRepository: ChecklistRepository,
    private val taskRepository: TaskRepository,
    agentEngine: AgentEngine,
    private val nowProvider: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val listId = MutableStateFlow<String?>(null)

    val uiState: StateFlow<ListDetailUiState> = listId.flatMapLatest { id ->
        if (id == null) {
            flowOf(ListDetailUiState())
        } else {
            combine(checklistRepository.observeList(id), taskRepository.observeActive()) { list, tasks ->
                if (list == null) {
                    ListDetailUiState(listId = id, loaded = true, gone = true)
                } else {
                    val task = list.list.taskId?.let { tid -> tasks.firstOrNull { it.id == tid && it.deletedAt == null } }
                    ListDetailUiState(
                        listId = id,
                        loaded = true,
                        title = list.list.title,
                        items = list.items,
                        taskId = task?.id,
                        taskTitle = task?.title,
                    )
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ListDetailUiState())

    private val _pendingUndo = MutableStateFlow<ListUndo?>(null)
    val pendingUndo: StateFlow<ListUndo?> = _pendingUndo.asStateFlow()

    val chat = ListChatController(
        scope = viewModelScope,
        engine = agentEngine,
        context = ctx@{
            val id = listId.value ?: return@ctx null
            val list = checklistRepository.getWithItems(id) ?: return@ctx null
            val taskTitle = list.list.taskId?.let { taskRepository.getById(it) }?.takeIf { it.deletedAt == null }?.title
            ListContext.forList(list, taskTitle)
        },
        afterAnswer = { actions -> attachNewReminder(actions) },
    )

    /**
     * Safety net: a reminder created from THIS list's chat belongs to this list. If the model made
     * exactly one new reminder and the list isn't attached to a live reminder, attach it here.
     */
    private suspend fun attachNewReminder(actions: List<com.smartremind.agent.AgentAction>): String? {
        val id = listId.value ?: return null
        val created = actions.filter { it.kind == com.smartremind.agent.ActionKind.CREATE && it.taskId != null && !it.undone }
        if (created.size != 1) return null
        val newTaskId = created.single().taskId ?: return null
        val list = checklistRepository.getWithItems(id) ?: return null
        val current = list.list.taskId?.let { taskRepository.getById(it) }?.takeIf { it.deletedAt == null }
        if (current != null) return null // already attached (to this new one, or deliberately to another)
        checklistRepository.linkTask(id, newTaskId, nowProvider())
        return "[app note: the app attached this list to the new reminder \"${created.single().title}\" (task_id=$newTaskId).]"
    }

    fun open(id: String) {
        if (listId.value == id) return
        listId.value = id
        _pendingUndo.value = null
        chat.clear()
    }

    /** Manual add: one item per line (a pasted list becomes several items). */
    fun addItems(raw: String) {
        val id = listId.value ?: return
        val texts = ChecklistOrder.splitInput(raw)
        if (texts.isEmpty()) return
        viewModelScope.launch { checklistRepository.addItems(id, texts, nowProvider()) }
    }

    fun toggle(item: ChecklistItemEntity) {
        viewModelScope.launch { checklistRepository.setItemsDone(listOf(item.id), !item.done, nowProvider()) }
    }

    fun editItem(item: ChecklistItemEntity, text: String) {
        viewModelScope.launch { checklistRepository.editItemText(item.id, text, nowProvider()) }
    }

    fun deleteItem(item: ChecklistItemEntity) {
        viewModelScope.launch {
            val before = checklistRepository.deleteItems(listOf(item.id), nowProvider())
            if (before.isNotEmpty()) _pendingUndo.value = ListUndo(ListUndo.Kind.ITEM_DELETED, item.text, items = before)
        }
    }

    fun uncheckAll() {
        val state = uiState.value
        val ids = state.items.filter { it.done }.map { it.id }
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val before = checklistRepository.setItemsDone(ids, false, nowProvider())
            if (before.isNotEmpty()) _pendingUndo.value = ListUndo(ListUndo.Kind.ALL_UNCHECKED, state.title, items = before)
        }
    }

    /** "Clear checked": removes the ticked items (e.g. what was bought). */
    fun clearDone() {
        val state = uiState.value
        val ids = state.items.filter { it.done }.map { it.id }
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val before = checklistRepository.deleteItems(ids, nowProvider())
            if (before.isNotEmpty()) _pendingUndo.value = ListUndo(ListUndo.Kind.DONE_CLEARED, state.title, items = before)
        }
    }

    fun rename(title: String) {
        val id = listId.value ?: return
        viewModelScope.launch { checklistRepository.renameList(id, title, nowProvider()) }
    }

    /** Soft delete (kept in the database and backups, like a deleted task). The screen then goes back. */
    fun deleteList() {
        val id = listId.value ?: return
        viewModelScope.launch { checklistRepository.deleteList(id, nowProvider()) }
    }

    fun undo(undo: ListUndo) {
        viewModelScope.launch {
            checklistRepository.restore(lists = undo.lists, items = undo.items)
            if (_pendingUndo.value == undo) _pendingUndo.value = null
        }
    }

    fun clearUndo(undo: ListUndo) {
        if (_pendingUndo.value == undo) _pendingUndo.value = null
    }

    fun shareText(): String {
        val s = uiState.value
        return ChecklistOrder.shareText(s.title, s.items)
    }
}
