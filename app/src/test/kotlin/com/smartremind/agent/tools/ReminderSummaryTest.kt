package com.smartremind.agent.tools

import com.smartremind.engine.RecurrenceAnchor
import com.smartremind.engine.RecurrenceFrequency
import com.smartremind.engine.TaskType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/** Plain-language summary + stakes classification (both pure). Entities built via ReminderFactory. */
class ReminderSummaryTest {

    private val today = LocalDate.of(2026, 9, 17)
    private fun build(r: ReminderFactory.NewReminder) = ReminderFactory.build(r, "id", 1_000L, today)

    @Test
    fun `recurring shows cadence and times`() {
        val t = build(
            ReminderFactory.NewReminder(
                type = TaskType.RECURRING,
                title = "Pills",
                recFreq = RecurrenceFrequency.DAILY,
                recAnchor = RecurrenceAnchor.CALENDAR,
                recTimesOfDay = listOf(LocalTime.of(8, 0), LocalTime.of(20, 0)),
            ),
        )
        val s = ReminderSummary.of(t)
        assertTrue(s, s.contains("Recurring"))
        assertTrue(s, s.contains("every day"))
        assertTrue(s, s.contains("08:00"))
        assertTrue(s, s.contains("20:00"))
    }

    @Test
    fun `deadline is high-stakes and reads 'by date'`() {
        val t = build(ReminderFactory.NewReminder(type = TaskType.DEADLINE, title = "Tax", dueLocalDate = LocalDate.of(2026, 10, 31)))
        assertTrue(ReminderSummary.isHighStakes(t))
        assertTrue(ReminderSummary.of(t).contains("by 2026-10-31"))
    }

    @Test
    fun `alarm makes an otherwise routine event high-stakes and is shown`() {
        val t = build(
            ReminderFactory.NewReminder(
                type = TaskType.EVENT,
                title = "Train",
                dueLocalDate = LocalDate.of(2026, 9, 18),
                dueLocalTime = LocalTime.of(7, 30),
                alarmMode = true,
            ),
        )
        assertTrue(ReminderSummary.isHighStakes(t))
        assertTrue(ReminderSummary.of(t).contains("alarm"))
    }

    @Test
    fun `a plain someday is low-stakes`() {
        val t = build(ReminderFactory.NewReminder(type = TaskType.SOMEDAY, title = "Fix shower"))
        assertFalse(ReminderSummary.isHighStakes(t))
        assertTrue(ReminderSummary.of(t).startsWith("Someday"))
    }

    @Test
    fun `consumable summarises stock and is high-stakes`() {
        val t = build(
            ReminderFactory.NewReminder(
                type = TaskType.CONSUMABLE,
                title = "Meds",
                stockQty = 30.0,
                dosePerIntake = 2.0,
                restockLeadDays = 5,
            ),
        )
        assertTrue(ReminderSummary.isHighStakes(t))
        val s = ReminderSummary.of(t)
        assertTrue(s, s.contains("30 in stock"))
        assertTrue(s, s.contains("warn 5d before"))
    }
}
