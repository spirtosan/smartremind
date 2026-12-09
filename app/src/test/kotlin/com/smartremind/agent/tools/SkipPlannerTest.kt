package com.smartremind.agent.tools

import com.smartremind.agent.tools.SkipPlanner.Status
import com.smartremind.engine.RecurrenceAnchor
import com.smartremind.engine.RecurrenceFrequency
import com.smartremind.engine.TaskType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** The skip_dates tool's logic: one honest outcome per requested date + the real next fires. */
class SkipPlannerTest {

    private val zone: ZoneId = ZoneId.of("Europe/Sofia")
    private val now = ZonedDateTime.of(2026, 10, 7, 18, 11, 0, 0, zone) // Wed
    private val created = ZonedDateTime.of(2026, 10, 5, 12, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun lessons(end: LocalDate? = null, skips: String? = null) = ReminderFactory.build(
        ReminderFactory.NewReminder(
            type = TaskType.RECURRING,
            title = "Italian",
            recFreq = RecurrenceFrequency.WEEKLY,
            recAnchor = RecurrenceAnchor.CALENDAR,
            recDaysOfWeek = setOf(DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
            recTimesOfDay = listOf(LocalTime.of(10, 50)),
            recEndDate = end,
        ),
        "t1", created, LocalDate.of(2026, 10, 5),
    ).copy(skipDates = skips)

    private fun plan(task: com.smartremind.data.entity.TaskEntity, add: List<String> = emptyList(), restore: List<String> = emptyList(), all: Boolean = false) =
        SkipPlanner.plan(task, add, restore, all, zone, now, null)

    @Test
    fun `tomorrow only - the real Italian case`() {
        val p = plan(lessons(end = LocalDate.of(2026, 10, 9)), add = listOf("2026-10-08"))
        assertEquals(Status.SKIPPED, p.outcomes.single().status)
        assertEquals("2026-10-08", p.updated!!.skipDates)
        // The series ends Friday, so Friday is the ONLY fire left — and the result says so.
        assertEquals(listOf("Fri 9 Oct 2026 10:50"), p.nextFires)
        assertEquals(listOf("Thu 8 Oct 2026 (whole day)"), p.skippedAhead)
    }

    @Test
    fun `several days next week and next month in one call, with honest per-date outcomes`() {
        val p = plan(
            lessons(),
            add = listOf("2026-10-13", "2026-10-14", "2026-10-16", "2026-11-10", "2026-11-11", "2026-11-13", "2026-10-17", "2026-10-01"),
        )
        val byInput = p.outcomes.associate { it.input to it.status }
        listOf("2026-10-13", "2026-10-14", "2026-10-16", "2026-11-10", "2026-11-11", "2026-11-13").forEach {
            assertEquals(it, Status.SKIPPED, byInput[it])
        }
        assertEquals(Status.NOT_SCHEDULED, byInput["2026-10-17"]) // a Saturday: nothing to skip
        assertEquals(Status.PAST, byInput["2026-10-01"])
        assertEquals("2026-10-13,2026-10-14,2026-10-16,2026-11-10,2026-11-11,2026-11-13", p.updated!!.skipDates)
    }

    @Test
    fun `a range skips only the scheduled days in it`() {
        val p = plan(lessons(), add = listOf("2026-11-09..2026-11-15"))
        assertEquals(listOf("Tue 10 Nov 2026", "Wed 11 Nov 2026", "Thu 12 Nov 2026", "Fri 13 Nov 2026"), p.outcomes.map { it.label })
        assertTrue(p.outcomes.all { it.status == Status.SKIPPED })
    }

    @Test
    fun `a date after the end date is reported, not silently accepted`() {
        val p = plan(lessons(end = LocalDate.of(2026, 10, 9)), add = listOf("2026-10-13"))
        val o = p.outcomes.single()
        assertEquals(Status.NOT_SCHEDULED, o.status)
        assertTrue(o.note!!, o.note!!.contains("ends on Fri 9 Oct 2026"))
        assertNull(p.updated) // nothing changed -> nothing to save
    }

    @Test
    fun `a wrong time on a scheduled day says what is scheduled instead`() {
        val o = plan(lessons(), add = listOf("2026-10-08 09:00")).outcomes.single()
        assertEquals(Status.NOT_SCHEDULED, o.status)
        assertEquals(listOf("Thu 8 Oct 2026 10:50"), o.occurrences)
    }

    @Test
    fun `already skipped and restore`() {
        val t = lessons(skips = "2026-10-08")
        assertEquals(Status.ALREADY_SKIPPED, plan(t, add = listOf("2026-10-08")).outcomes.single().status)
        val r = plan(t, restore = listOf("2026-10-08"))
        assertEquals(Status.RESTORED, r.outcomes.single().status)
        assertNull(r.updated!!.skipDates)
        assertEquals("Thu 8 Oct 2026 10:50", r.nextFires.first())
        assertEquals(Status.WAS_NOT_SKIPPED, plan(t, restore = listOf("2026-10-09")).outcomes.single().status)
    }

    @Test
    fun `restore_all brings back every day ahead`() {
        val r = plan(lessons(skips = "2026-10-08,2026-10-13"), all = true)
        assertEquals(2, r.outcomes.count { it.status == Status.RESTORED })
        assertNull(r.updated!!.skipDates)
    }

    @Test
    fun `invalid text and one-time reminders are refused`() {
        assertEquals(Status.INVALID, plan(lessons(), add = listOf("tomorrow")).outcomes.single().status)
        val event = ReminderFactory.build(
            ReminderFactory.NewReminder(type = TaskType.EVENT, title = "Dentist", dueLocalDate = LocalDate.of(2026, 10, 20), dueLocalTime = LocalTime.of(15, 0)),
            "e1", created, LocalDate.of(2026, 10, 5),
        )
        assertNotNull(plan(event, add = listOf("2026-10-20")).error)
    }
}
