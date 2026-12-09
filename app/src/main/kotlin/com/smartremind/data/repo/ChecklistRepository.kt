package com.smartremind.data.repo

import com.smartremind.data.entity.ChecklistEntity
import com.smartremind.data.entity.ChecklistItemEntity
import kotlinx.coroutines.flow.Flow

/** A live list with its progress, for the Lists screen / the assistant's overview. */
data class ChecklistSummary(
    val list: ChecklistEntity,
    val done: Int,
    val total: Int,
    /** First few open items, for a one-line preview. */
    val preview: List<String> = emptyList()
)

/** A live list with its live items, in display order (open first, then checked). */
data class ChecklistWithItems(
    val list: ChecklistEntity,
    val items: List<ChecklistItemEntity>
) {
    val done: Int get() = items.count { it.done }
    val total: Int get() = items.size
}

/** A task's linked list, as a progress chip ("3/12"). */
data class ListProgress(val listId: String, val done: Int, val total: Int)

/**
 * Lists feature (doc 03). UI/ViewModels and the assistant's tools talk only to this repo. Everything
 * is soft-delete; every call that changes rows returns (or can be undone with) the exact rows, so both
 * the UI's Undo snackbars and the assistant's `undo` just write the old rows back via [restore].
 */
interface ChecklistRepository {

    fun observeSummaries(): Flow<List<ChecklistSummary>>

    /** Emits null when the list is missing or deleted. */
    fun observeList(listId: String): Flow<ChecklistWithItems?>

    /** taskId -> its linked live list's progress. */
    fun observeProgressByTask(): Flow<Map<String, ListProgress>>

    /** Any state, deleted included (null only when the id is unknown). */
    suspend fun getList(listId: String): ChecklistEntity?

    /** Live list + live items, or null. */
    suspend fun getWithItems(listId: String): ChecklistWithItems?

    suspend fun getSummaries(): List<ChecklistSummary>

    /** The live list linked to [taskId], if any. */
    suspend fun getListForTask(taskId: String): ChecklistEntity?

    suspend fun createList(title: String, taskId: String?, itemTexts: List<String>, now: Long = System.currentTimeMillis()): ChecklistEntity

    /** Appends items (blank texts ignored). Returns the new rows. */
    suspend fun addItems(listId: String, texts: List<String>, now: Long = System.currentTimeMillis()): List<ChecklistItemEntity>

    /** Returns the rows as they were BEFORE the change (for undo). */
    suspend fun setItemsDone(itemIds: Collection<String>, done: Boolean, now: Long = System.currentTimeMillis()): List<ChecklistItemEntity>

    suspend fun editItemText(itemId: String, text: String, now: Long = System.currentTimeMillis()): List<ChecklistItemEntity>

    suspend fun deleteItems(itemIds: Collection<String>, now: Long = System.currentTimeMillis()): List<ChecklistItemEntity>

    /** Returns the list row as it was BEFORE the change. */
    suspend fun renameList(listId: String, title: String, now: Long = System.currentTimeMillis()): ChecklistEntity?

    /** Links the list to [taskId] (null = unlink). Any other live list linked to that task is unlinked. */
    suspend fun linkTask(listId: String, taskId: String?, now: Long = System.currentTimeMillis()): List<ChecklistEntity>

    suspend fun deleteList(listId: String, now: Long = System.currentTimeMillis()): ChecklistEntity?

    /** Undo: write these exact rows back (list rows and/or item rows). */
    suspend fun restore(lists: List<ChecklistEntity> = emptyList(), items: List<ChecklistItemEntity> = emptyList())
}
