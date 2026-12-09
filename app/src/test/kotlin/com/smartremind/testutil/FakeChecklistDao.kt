package com.smartremind.testutil

import com.smartremind.data.dao.ChecklistDao
import com.smartremind.data.entity.ChecklistEntity
import com.smartremind.data.entity.ChecklistItemEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** In-memory [ChecklistDao] (Lists feature) — REPLACE semantics like Room's @Insert(REPLACE). */
internal class FakeChecklistDao(
    initialLists: List<ChecklistEntity> = emptyList(),
    initialItems: List<ChecklistItemEntity> = emptyList(),
) : ChecklistDao {
    val lists = MutableStateFlow(initialLists)
    val items = MutableStateFlow(initialItems)

    override suspend fun upsertList(list: ChecklistEntity) {
        lists.update { all -> all.filterNot { it.id == list.id } + list }
    }

    override suspend fun upsertItems(items: List<ChecklistItemEntity>) {
        val ids = items.map { it.id }.toSet()
        this.items.update { all -> all.filterNot { it.id in ids } + items }
    }

    override suspend fun getList(id: String): ChecklistEntity? = lists.value.firstOrNull { it.id == id }

    override fun observeLiveLists(): Flow<List<ChecklistEntity>> = lists.map { all -> all.filter { it.deletedAt == null } }

    override suspend fun getLiveLists(): List<ChecklistEntity> = lists.value.filter { it.deletedAt == null }

    override fun observeLiveItems(): Flow<List<ChecklistItemEntity>> = items.map { all -> all.filter { it.deletedAt == null } }

    override suspend fun getItems(listId: String): List<ChecklistItemEntity> = items.value.filter { it.listId == listId }

    override suspend fun getAllListsForExport(): List<ChecklistEntity> = lists.value

    override suspend fun getAllItemsForExport(): List<ChecklistItemEntity> = items.value

    override suspend fun deleteAllItems() {
        items.value = emptyList()
    }

    override suspend fun deleteAllLists() {
        lists.value = emptyList()
    }
}
