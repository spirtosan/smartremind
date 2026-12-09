package com.smartremind.data.repo

import com.smartremind.data.entity.ChecklistItemEntity
import com.smartremind.testutil.FakeChecklistDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lists feature (doc 03): the repository logic over a fake DAO — no Room needed. */
class RoomChecklistRepositoryTest {

    private var seq = 0
    private val dao = FakeChecklistDao()
    private val repo = RoomChecklistRepository(dao, idProvider = { "id-${seq++}" })

    @Test
    fun `create with items, blank items ignored, order kept`() = runTest {
        val list = repo.createList("  Shopping ", taskId = null, itemTexts = listOf("Milk", " ", "Bread", "Eggs"), now = 10L)
        val loaded = repo.getWithItems(list.id)!!
        assertEquals("Shopping", loaded.list.title)
        assertEquals(listOf("Milk", "Bread", "Eggs"), loaded.items.map { it.text })
        assertEquals(0, loaded.done)
        assertEquals(3, loaded.total)
    }

    @Test
    fun `ticked items sink to the bottom and untick restores the order`() = runTest {
        val list = repo.createList("L", null, listOf("a", "b", "c"), now = 1L)
        val a = repo.getWithItems(list.id)!!.items.first { it.text == "a" }
        repo.setItemsDone(listOf(a.id), true, now = 2L)
        assertEquals(listOf("b", "c", "a"), repo.getWithItems(list.id)!!.items.map { it.text })
        repo.setItemsDone(listOf(a.id), false, now = 3L)
        assertEquals(listOf("a", "b", "c"), repo.getWithItems(list.id)!!.items.map { it.text })
    }

    @Test
    fun `changes return the before rows, and restore undoes them exactly`() = runTest {
        val list = repo.createList("L", null, listOf("a", "b"), now = 1L)
        val itemsBefore = repo.getWithItems(list.id)!!.items
        val deleted = repo.deleteItems(itemsBefore.map { it.id }, now = 5L)
        assertEquals(itemsBefore.toSet(), deleted.toSet())
        assertEquals(0, repo.getWithItems(list.id)!!.total)

        repo.restore(items = deleted)
        assertEquals(itemsBefore.map { it.text }, repo.getWithItems(list.id)!!.items.map { it.text })
    }

    @Test
    fun `a no-op change returns nothing`() = runTest {
        val list = repo.createList("L", null, listOf("a"), now = 1L)
        val a = repo.getWithItems(list.id)!!.items.single()
        assertTrue(repo.setItemsDone(listOf(a.id), false, now = 2L).isEmpty())
        assertTrue(repo.editItemText(a.id, "a", now = 2L).isEmpty())
        assertTrue(repo.editItemText(a.id, "   ", now = 2L).isEmpty())
    }

    @Test
    fun `delete is soft, hides the list, and keeps it for export`() = runTest {
        val list = repo.createList("Trip", null, listOf("x"), now = 1L)
        val before = repo.deleteList(list.id, now = 9L)
        assertNotNull(before)
        assertNull(repo.getWithItems(list.id))
        assertTrue(repo.getSummaries().isEmpty())
        assertEquals(9L, dao.getAllListsForExport().single().deletedAt)

        repo.restore(lists = listOf(before!!))
        assertNotNull(repo.getWithItems(list.id))
    }

    @Test
    fun `a task carries at most one list`() = runTest {
        val first = repo.createList("A", taskId = "task-1", itemTexts = emptyList(), now = 1L)
        val second = repo.createList("B", taskId = "task-1", itemTexts = emptyList(), now = 2L)
        assertNull(repo.getList(first.id)!!.taskId)
        assertEquals("task-1", repo.getList(second.id)!!.taskId)
        assertEquals(second.id, repo.getListForTask("task-1")!!.id)
    }

    @Test
    fun `progress by task counts live items only`() = runTest {
        val list = repo.createList("Pack", taskId = "t", itemTexts = listOf("a", "b", "c"), now = 1L)
        val items = repo.getWithItems(list.id)!!.items
        repo.setItemsDone(listOf(items[0].id), true, now = 2L)
        repo.deleteItems(listOf(items[2].id), now = 3L)
        val progress = repo.observeProgressByTask().first()["t"]!!
        assertEquals(list.id, progress.listId)
        assertEquals(1, progress.done)
        assertEquals(2, progress.total)
    }

    @Test
    fun `share text lists open items then checked ones`() {
        fun item(text: String, done: Boolean, order: Int) =
            ChecklistItemEntity("i$order", "l", text, done, null, order, 0L, 0L, null)
        val text = ChecklistOrder.shareText("Shopping", listOf(item("Milk", true, 0), item("Bread", false, 1)))
        assertEquals("Shopping\n○ Bread\n✓ Milk", text)
    }

    @Test
    fun `manual input splits lines`() {
        assertEquals(listOf("milk", "bread"), ChecklistOrder.splitInput(" milk \n\n bread "))
    }

    @Test
    fun `notification preview shows open items only, capped, with the rest counted`() {
        fun item(text: String, done: Boolean, order: Int) =
            ChecklistItemEntity("i$order", "l", text, done, null, order, 0L, 0L, null)
        val items = listOf(item("Passport", true, 0)) + (1..8).map { item("Item $it", false, it) }
        val p = ChecklistOrder.preview(items, max = 6)
        assertEquals((1..6).map { "○ Item $it" }, p.lines)
        assertEquals(2, p.more)
        assertTrue(ChecklistOrder.preview(listOf(item("Passport", true, 0))).lines.isEmpty())
    }
}
