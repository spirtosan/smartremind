package com.smartremind.data.repo

import com.smartremind.data.dao.ChecklistDao
import com.smartremind.data.entity.ChecklistEntity
import com.smartremind.data.entity.ChecklistItemEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.util.UUID

internal class RoomChecklistRepository(
    private val dao: ChecklistDao,
    private val idProvider: () -> String = { UUID.randomUUID().toString() }
) : ChecklistRepository {

    override fun observeSummaries(): Flow<List<ChecklistSummary>> =
        combine(dao.observeLiveLists(), dao.observeLiveItems()) { lists, items -> summarize(lists, items) }

    override fun observeList(listId: String): Flow<ChecklistWithItems?> =
        combine(dao.observeLiveLists(), dao.observeLiveItems()) { lists, items ->
            val list = lists.firstOrNull { it.id == listId } ?: return@combine null
            ChecklistWithItems(list, ChecklistOrder.display(items.filter { it.listId == listId }))
        }

    override fun observeProgressByTask(): Flow<Map<String, ListProgress>> =
        observeSummaries().map { summaries ->
            summaries.filter { it.list.taskId != null }
                .sortedByDescending { it.list.updatedAt }
                .distinctBy { it.list.taskId }
                .associate { it.list.taskId!! to ListProgress(it.list.id, it.done, it.total) }
        }

    override suspend fun getList(listId: String): ChecklistEntity? = dao.getList(listId)

    override suspend fun getWithItems(listId: String): ChecklistWithItems? {
        val list = dao.getList(listId)?.takeIf { it.deletedAt == null } ?: return null
        return ChecklistWithItems(list, ChecklistOrder.display(liveItems(listId)))
    }

    override suspend fun getSummaries(): List<ChecklistSummary> {
        val lists = dao.getLiveLists()
        val items = lists.flatMap { liveItems(it.id) }
        return summarize(lists, items)
    }

    override suspend fun getListForTask(taskId: String): ChecklistEntity? =
        dao.getLiveLists().filter { it.taskId == taskId }.maxByOrNull { it.updatedAt }

    override suspend fun createList(title: String, taskId: String?, itemTexts: List<String>, now: Long): ChecklistEntity {
        val list = ChecklistEntity(
            id = idProvider(),
            title = title.trim(),
            taskId = null,
            createdAt = now,
            updatedAt = now,
            deletedAt = null
        )
        dao.upsertList(list)
        if (taskId != null) linkTask(list.id, taskId, now)
        addItems(list.id, itemTexts, now)
        return dao.getList(list.id) ?: list
    }

    override suspend fun addItems(listId: String, texts: List<String>, now: Long): List<ChecklistItemEntity> {
        val clean = texts.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return emptyList()
        var next = (dao.getItems(listId).maxOfOrNull { it.sortOrder } ?: -1) + 1
        val rows = clean.map { text ->
            ChecklistItemEntity(
                id = idProvider(),
                listId = listId,
                text = text,
                done = false,
                doneAt = null,
                sortOrder = next++,
                createdAt = now,
                updatedAt = now,
                deletedAt = null
            )
        }
        dao.upsertItems(rows)
        touch(listId, now)
        return rows
    }

    override suspend fun setItemsDone(itemIds: Collection<String>, done: Boolean, now: Long): List<ChecklistItemEntity> =
        changeItems(itemIds, now) { if (it.done == done) it else it.copy(done = done, doneAt = if (done) now else null) }

    override suspend fun editItemText(itemId: String, text: String, now: Long): List<ChecklistItemEntity> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        return changeItems(listOf(itemId), now) { it.copy(text = clean) }
    }

    override suspend fun deleteItems(itemIds: Collection<String>, now: Long): List<ChecklistItemEntity> =
        changeItems(itemIds, now) { it.copy(deletedAt = now) }

    override suspend fun renameList(listId: String, title: String, now: Long): ChecklistEntity? {
        val before = dao.getList(listId) ?: return null
        val clean = title.trim()
        if (clean.isEmpty() || clean == before.title) return null
        dao.upsertList(before.copy(title = clean, updatedAt = now))
        return before
    }

    override suspend fun linkTask(listId: String, taskId: String?, now: Long): List<ChecklistEntity> {
        val target = dao.getList(listId) ?: return emptyList()
        val before = mutableListOf<ChecklistEntity>()
        if (taskId != null) {
            // One task carries at most one list: unlink any other live list pointing at it.
            dao.getLiveLists().filter { it.taskId == taskId && it.id != listId }.forEach { other ->
                before += other
                dao.upsertList(other.copy(taskId = null, updatedAt = now))
            }
        }
        if (target.taskId != taskId) {
            before += target
            dao.upsertList(target.copy(taskId = taskId, updatedAt = now))
        }
        return before
    }

    override suspend fun deleteList(listId: String, now: Long): ChecklistEntity? {
        val before = dao.getList(listId)?.takeIf { it.deletedAt == null } ?: return null
        dao.upsertList(before.copy(deletedAt = now, updatedAt = now))
        return before
    }

    override suspend fun restore(lists: List<ChecklistEntity>, items: List<ChecklistItemEntity>) {
        lists.forEach { dao.upsertList(it) }
        if (items.isNotEmpty()) dao.upsertItems(items)
    }

    // --- helpers ---

    private suspend fun liveItems(listId: String): List<ChecklistItemEntity> =
        dao.getItems(listId).filter { it.deletedAt == null }

    /** Applies [change] to the live items among [itemIds]; returns their BEFORE rows. */
    private suspend fun changeItems(
        itemIds: Collection<String>,
        now: Long,
        change: (ChecklistItemEntity) -> ChecklistItemEntity
    ): List<ChecklistItemEntity> {
        val ids = itemIds.toSet()
        if (ids.isEmpty()) return emptyList()
        val before = dao.getLiveLists().flatMap { liveItems(it.id) }.filter { it.id in ids }
        if (before.isEmpty()) return emptyList()
        val after = before.map { change(it).copy(updatedAt = now) }
        val changed = before.filterIndexed { i, b -> b.copy(updatedAt = now) != after[i] }
        if (changed.isEmpty()) return emptyList()
        dao.upsertItems(after.filter { a -> changed.any { it.id == a.id } })
        changed.map { it.listId }.distinct().forEach { touch(it, now) }
        return changed
    }

    private suspend fun touch(listId: String, now: Long) {
        dao.getList(listId)?.let { dao.upsertList(it.copy(updatedAt = now)) }
    }

    private fun summarize(lists: List<ChecklistEntity>, items: List<ChecklistItemEntity>): List<ChecklistSummary> {
        val byList = items.groupBy { it.listId }
        return lists.sortedByDescending { it.updatedAt }.map { list ->
            val own = byList[list.id].orEmpty()
            ChecklistSummary(
                list = list,
                done = own.count { it.done },
                total = own.size,
                preview = ChecklistOrder.display(own).filter { !it.done }.take(4).map { it.text }
            )
        }
    }
}

/** Pure display/format helpers for lists (unit-tested). */
object ChecklistOrder {
    /** Open items first in the order they were added, then checked items in the order they were added. */
    fun display(items: List<ChecklistItemEntity>): List<ChecklistItemEntity> =
        items.sortedWith(compareBy<ChecklistItemEntity>({ it.done }, { it.sortOrder }, { it.createdAt }))

    /** Plain text for Share: title, then "○ item" / "✓ item" lines (same marks as 4shu). */
    fun shareText(title: String, items: List<ChecklistItemEntity>): String = buildString {
        append(title)
        display(items).forEach { append('\n').append(if (it.done) "✓ " else "○ ").append(it.text) }
    }

    /** What a notification shows for a task's list: the first [max] open items, and how many more. */
    data class Preview(val lines: List<String>, val more: Int)

    fun preview(items: List<ChecklistItemEntity>, max: Int = 6): Preview {
        val open = display(items).filter { !it.done }
        return Preview(open.take(max).map { "○ " + it.text }, (open.size - max).coerceAtLeast(0))
    }

    /** Manual entry: one item per line, so a pasted multi-line list becomes several items. */
    fun splitInput(raw: String): List<String> = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
}
