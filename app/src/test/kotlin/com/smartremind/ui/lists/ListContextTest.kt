package com.smartremind.ui.lists

import com.smartremind.data.entity.ChecklistEntity
import com.smartremind.data.entity.ChecklistItemEntity
import com.smartremind.data.repo.ChecklistSummary
import com.smartremind.data.repo.ChecklistWithItems
import org.junit.Assert.assertTrue
import org.junit.Test

class ListContextTest {

    private val list = ChecklistEntity("L1", "Rome trip", taskId = "T1", createdAt = 0L, updatedAt = 0L, deletedAt = null)
    private fun item(id: String, text: String, done: Boolean) = ChecklistItemEntity(id, "L1", text, done, null, 0, 0L, 0L, null)

    @Test
    fun `focus note names the list, its reminder and every item with its id and state`() {
        val note = ListContext.forList(
            ChecklistWithItems(list, listOf(item("i1", "Passport", false), item("i2", "Charger", true))),
            taskTitle = "Flight to Rome",
        )
        assertTrue(note.startsWith("LIST FOCUS"))
        assertTrue(note.contains("list_id=L1"))
        assertTrue(note.contains("\"Flight to Rome\" (task_id=T1)"))
        assertTrue(note.contains("1/2 done"))
        assertTrue(note.contains("- i1 | [ ] | Passport"))
        assertTrue(note.contains("- i2 | [x] | Charger"))
        // A reminder asked for in the list chat must carry this list; editing the existing one is offered too.
        assertTrue(note.contains("create_reminder and list_id=L1"))
        assertTrue(note.contains("edit_reminder task_id=T1"))
    }

    @Test
    fun `empty list says so`() {
        assertTrue(ListContext.forList(ChecklistWithItems(list, emptyList()), null).contains("(the list is empty)"))
    }

    @Test
    fun `lists screen note lists every list with its id`() {
        val note = ListContext.forListsScreen(listOf(ChecklistSummary(list, done = 1, total = 3)))
        assertTrue(note.contains("\"Rome trip\" (list_id=L1) 1/3 done"))
        assertTrue(ListContext.forListsScreen(emptyList()).contains("no lists yet"))
    }
}
