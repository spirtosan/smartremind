package com.smartremind.data.repo

import com.smartremind.agent.tools.ReminderFactory
import com.smartremind.engine.CompletionAction
import com.smartremind.engine.RecurrenceAnchor
import com.smartremind.engine.RecurrenceFrequency
import com.smartremind.engine.TaskType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Skip/Done on an occurrence that is still ahead must really move past it — before the fix the next
 * recompute (from "now") brought tomorrow's lesson straight back.
 */
class SkipOnCompleteTest {

    private val zone: ZoneId = ZoneId.of("Europe/Sofia")
    private val now = ZonedDateTime.of(2026, 10, 7, 18, 11, 0, 0, zone)
    private val tomorrow = ZonedDateTime.of(2026, 10, 8, 10, 50, 0, 0, zone)

    private val task = ReminderFactory.build(
        ReminderFactory.NewReminder(
            type = TaskType.RECURRING, title = "Italian", recFreq = RecurrenceFrequency.DAILY,
            recAnchor = RecurrenceAnchor.CALENDAR, recTimesOfDay = listOf(LocalTime.of(10, 50)),
        ),
        "t", ZonedDateTime.of(2026, 10, 1, 9, 0, 0, 0, zone).toInstant().toEpochMilli(), LocalDate.of(2026, 10, 1),
    )

    @Test
    fun `skipping tomorrow's occurrence records it and the recompute lands on the day after`() {
        val acted = task.withOccurrenceCancelledIfAhead(tomorrow, now, CompletionAction.SKIPPED)
        assertEquals("2026-10-08T10:50", acted.skipDates)
        val next = NextFireAtCalculator.compute(acted, zone, now, null)!!
        assertEquals(ZonedDateTime.of(2026, 10, 9, 10, 50, 0, 0, zone), Instant.ofEpochMilli(next).atZone(zone))
    }

    @Test
    fun `an overdue (past) occurrence needs no record`() {
        val past = ZonedDateTime.of(2026, 10, 7, 10, 50, 0, 0, zone)
        assertNull(task.withOccurrenceCancelledIfAhead(past, now, CompletionAction.SKIPPED).skipDates)
    }

    @Test
    fun `done on a completion-anchored task re-anchors by itself`() {
        val c = task.copy(recAnchor = RecurrenceAnchor.COMPLETION)
        assertNull(c.withOccurrenceCancelledIfAhead(tomorrow, now, CompletionAction.DONE).skipDates)
    }
}
