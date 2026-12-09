package com.smartremind.agent.tools

import com.smartremind.engine.RecurrenceAnchor
import com.smartremind.engine.RecurrenceFrequency
import com.smartremind.engine.TaskStatus
import com.smartremind.engine.TaskType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

class ReminderFactoryTest {

    private val now = 1_000L
    private val today = LocalDate.of(2026, 9, 17)

    private fun build(r: ReminderFactory.NewReminder) = ReminderFactory.build(r, "test-id", now, today)

    @Test
    fun `recurring calendar with two daily times encodes fields and leaves scheduling to the engine`() {
        val t = build(
            ReminderFactory.NewReminder(
                type = TaskType.RECURRING,
                title = "Pills",
                recFreq = RecurrenceFrequency.DAILY,
                recAnchor = RecurrenceAnchor.CALENDAR,
                recTimesOfDay = listOf(LocalTime.of(8, 0), LocalTime.of(20, 0)),
            ),
        )
        assertEquals(TaskType.RECURRING, t.type)
        assertEquals(TaskStatus.ACTIVE, t.status)
        assertEquals("08:00,20:00", t.recTimesOfDay)
        assertEquals(RecurrenceAnchor.CALENDAR, t.recAnchor)
        assertNull("the model never sets the fire time", t.nextFireAt)
        assertEquals(now, t.createdAt)
    }

    @Test
    fun `consumable anchors stock to today, per D-19`() {
        val t = build(
            ReminderFactory.NewReminder(
                type = TaskType.CONSUMABLE,
                title = "Meds stock",
                stockQty = 30.0,
                dosePerIntake = 2.0,
                restockLeadDays = 5,
            ),
        )
        assertEquals("2026-09-17", t.stockRecordedAt)
        assertEquals(30.0, t.stockQty!!, 0.0001)
    }

    @Test
    fun `non-consumable never gets a stock date`() {
        val t = build(ReminderFactory.NewReminder(type = TaskType.EVENT, title = "x", stockQty = 5.0))
        assertNull(t.stockRecordedAt)
    }

    @Test
    fun `someday can never be an alarm`() {
        val t = build(ReminderFactory.NewReminder(type = TaskType.SOMEDAY, title = "Fix shower tray", alarmMode = true))
        assertFalse(t.alarmMode)
    }

    @Test
    fun `event keeps its date and time and defaults impact urgency to 1`() {
        val t = build(
            ReminderFactory.NewReminder(
                type = TaskType.EVENT,
                title = "Dentist",
                dueLocalDate = LocalDate.of(2026, 9, 24),
                dueLocalTime = LocalTime.of(15, 0),
            ),
        )
        assertEquals("2026-09-24", t.dueLocalDate)
        assertEquals("15:00", t.dueLocalTime)
        assertEquals(1, t.impact)
        assertEquals(1, t.urgency)
    }

    @Test
    fun `out-of-range impact is clamped and interval below one becomes one`() {
        val t = build(ReminderFactory.NewReminder(type = TaskType.EVENT, title = "x", impact = 9, urgency = -2, recInterval = 0))
        assertEquals(3, t.impact)
        assertEquals(0, t.urgency)
        assertEquals(1, t.recInterval)
    }

    @Test
    fun `weekly days encode as ordered csv`() {
        val t = build(
            ReminderFactory.NewReminder(
                type = TaskType.RECURRING,
                title = "Gym",
                recFreq = RecurrenceFrequency.WEEKLY,
                recAnchor = RecurrenceAnchor.CALENDAR,
                recDaysOfWeek = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
            ),
        )
        assertEquals("MO,WE,FR", t.recDaysOfWeek)
        assertTrue(t.recTimesOfDay == null)
    }
}
