package com.smartremind.agent.tools

import com.smartremind.data.entity.ChecklistItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemMatcherTest {

    private fun item(id: String, text: String, done: Boolean = false) =
        ChecklistItemEntity(id, "l", text, done, null, 0, 0L, 0L, null)

    private val items = listOf(
        item("1", "Milk 2L"),
        item("2", "Bread"),
        item("3", "Egg"),
        item("4", "Phone charger"),
        item("5", "Laptop charger"),
    )

    private fun one(ref: String, list: List<ChecklistItemEntity> = items, prefer: (ChecklistItemEntity) -> Boolean = { true }) =
        (ItemMatcher.match(ref, list, prefer) as ItemMatcher.Result.One).item.id

    @Test
    fun `id wins`() = assertEquals("2", one("2"))

    @Test
    fun `exact text ignoring case and spaces`() = assertEquals("2", one("  bread "))

    @Test
    fun `partial words match either way`() {
        assertEquals("1", one("milk"))
        assertEquals("3", one("eggs"))
    }

    @Test
    fun `two different items are ambiguous, never guessed`() {
        val r = ItemMatcher.match("charger", items)
        assertTrue(r is ItemMatcher.Result.Many)
        assertEquals(setOf("4", "5"), (r as ItemMatcher.Result.Many).candidates.map { it.id }.toSet())
    }

    @Test
    fun `preference breaks a tie between open and ticked`() {
        val list = listOf(item("a", "Phone charger", done = true), item("b", "Laptop charger"))
        assertEquals("b", one("charger", list, prefer = { !it.done }))
    }

    @Test
    fun `duplicates of the same text resolve to the preferred one`() {
        val list = listOf(item("a", "Milk", done = true), item("b", "milk"))
        assertEquals("b", one("MILK", list, prefer = { !it.done }))
    }

    @Test
    fun `unknown is None`() {
        assertTrue(ItemMatcher.match("sunscreen", items) is ItemMatcher.Result.None)
        assertTrue(ItemMatcher.match("  ", items) is ItemMatcher.Result.None)
    }

    @Test
    fun `card summary is language neutral`() {
        val list = listOf(item("a", "Milk", done = true), item("b", "Bread"), item("c", "Eggs"), item("d", "Tea"), item("e", "Jam"))
        assertEquals("☑ 1/5 · Bread, Eggs, Tea…", listCardSummary(list))
        assertEquals("☑ 0/0", listCardSummary(emptyList()))
    }
}
