package com.smartremind.agent.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure text merges for the flywheel: rules.jsonl upsert/remove and profile.md preferences. */
class MemoryTextTest {

    @Test
    fun `upsert appends a new rule line with id and date`() {
        val out = RulesJsonl.upsert("", "usual-meds", "08:00 and 20:00", "2026-09-17")
        assertTrue(out, out.contains("\"id\":\"usual-meds\""))
        assertTrue(out, out.contains("\"rule\":\"08:00 and 20:00\""))
        assertTrue(out, out.contains("\"added\":\"2026-09-17\""))
        assertTrue(out.endsWith("\n"))
    }

    @Test
    fun `upsert on an existing id replaces that line and keeps the others`() {
        val start = RulesJsonl.upsert("", "usual-meds", "old", "2026-09-01")
        val withOther = RulesJsonl.upsert(start, "flowers", "every 3 days", "2026-09-10")
        val updated = RulesJsonl.upsert(withOther, "usual-meds", "08:00 and 20:00", "2026-09-17")
        val lines = updated.trim().split("\n")
        assertEquals(2, lines.size)
        assertFalse(updated.contains("\"rule\":\"old\""))
        assertTrue(updated.contains("\"rule\":\"08:00 and 20:00\""))
        assertTrue(updated.contains("\"id\":\"flowers\""))
    }

    @Test
    fun `remove drops the matching line only`() {
        val a = RulesJsonl.upsert("", "a", "one", "2026-09-17")
        val ab = RulesJsonl.upsert(a, "b", "two", "2026-09-17")
        val afterRemove = RulesJsonl.remove(ab, "a")
        assertFalse(afterRemove.contains("\"id\":\"a\""))
        assertTrue(afterRemove.contains("\"id\":\"b\""))
    }

    @Test
    fun `quotes and backslashes in a rule are escaped`() {
        val out = RulesJsonl.upsert("", "quote", "say \"hi\" \\ok", "2026-09-17")
        assertTrue(out, out.contains("\\\"hi\\\""))
        assertTrue(out, out.contains("\\\\ok"))
        // The id is still recoverable from the encoded line.
        assertEquals("quote", RulesJsonl.idOf(out.trim()))
    }

    @Test
    fun `addPreference creates the section then appends under it`() {
        val first = ProfileMd.addPreference("# My profile\n\nI am Ivan.\n", "warn a day before birthdays", "2026-09-17")
        assertTrue(first, first.contains(ProfileMd.SECTION))
        assertTrue(first, first.contains("- warn a day before birthdays"))

        val second = ProfileMd.addPreference(first, "use an alarm for morning medicine", "2026-09-17")
        // Same single section, now two bullets.
        assertEquals(1, second.split(ProfileMd.SECTION).size - 1)
        assertTrue(second.contains("- warn a day before birthdays"))
        assertTrue(second.contains("- use an alarm for morning medicine"))
    }

    @Test
    fun `addPreference ignores an exact duplicate`() {
        val first = ProfileMd.addPreference("", "quiet after 22:00", "2026-09-17")
        val again = ProfileMd.addPreference(first, "quiet after 22:00", "2026-09-20")
        assertEquals(first, again)
    }
}
