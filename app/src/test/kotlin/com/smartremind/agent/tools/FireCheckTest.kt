package com.smartremind.agent.tools

import com.smartremind.engine.TaskType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The 2026-09-26 celery/stove bug: "remind me in an hour" was saved as an EVENT with no time, the
 * tool said ok, the assistant said "done", and nothing would ever ring. FireCheck is the code-side
 * guarantee against that: relative-time arithmetic in code, and no save without a real fire time.
 */
class FireCheckTest {

    private val zone: ZoneId = ZoneId.of("Europe/Sofia")
    private val now: ZonedDateTime = ZonedDateTime.of(2026, 9, 26, 18, 14, 30, 0, zone)

    private fun task(r: ReminderFactory.NewReminder) =
        ReminderFactory.build(r, "t", now.toInstant().toEpochMilli(), now.toLocalDate())

    @Test
    fun `in_minutes adds to the send time and rounds up to the whole minute`() {
        assertEquals(LocalDateTime.of(2026, 9, 26, 19, 15), FireCheck.fromNow(now, 60))
        val exact = ZonedDateTime.of(2026, 9, 26, 18, 14, 0, 0, zone)
        assertEquals(LocalDateTime.of(2026, 9, 26, 19, 14), FireCheck.fromNow(exact, 60))
    }

    @Test
    fun `in_minutes crosses midnight into the next day`() {
        val late = ZonedDateTime.of(2026, 9, 26, 23, 40, 0, 0, zone)
        assertEquals(LocalDateTime.of(2026, 9, 27, 1, 10), FireCheck.fromNow(late, 90))
    }

    @Test
    fun `shift moves a due time, all-day uses the default time`() {
        assertEquals(LocalDateTime.of(2026, 9, 26, 19, 44), FireCheck.shift(LocalDate.of(2026, 9, 26), LocalTime.of(19, 14), 30))
        assertEquals(LocalDateTime.of(2026, 9, 26, 8, 30), FireCheck.shift(LocalDate.of(2026, 9, 26), null, -30))
    }

    @Test
    fun `an EVENT with no date is rejected - it would never ring`() {
        val t = task(ReminderFactory.NewReminder(type = TaskType.EVENT, title = "Celery", alarmMode = true))
        val r = FireCheck.check(t, zone, now)
        assertTrue(r is FireCheck.Result.Problem)
        assertTrue((r as FireCheck.Result.Problem).message.contains("in_minutes"))
    }

    @Test
    fun `an EVENT in the past is rejected on create, allowed when the time was not changed`() {
        val t = task(
            ReminderFactory.NewReminder(
                type = TaskType.EVENT, title = "Oven",
                dueLocalDate = LocalDate.of(2026, 9, 26), dueLocalTime = LocalTime.of(9, 0),
            ),
        )
        assertTrue(FireCheck.check(t, zone, now) is FireCheck.Result.Problem)
        assertTrue(FireCheck.check(t, zone, now, rejectPast = false) is FireCheck.Result.Fires)
    }

    @Test
    fun `a future EVENT reports its real fire time`() {
        val at = FireCheck.fromNow(now, 60)
        val t = task(
            ReminderFactory.NewReminder(
                type = TaskType.EVENT, title = "Stove",
                dueLocalDate = at.toLocalDate(), dueLocalTime = at.toLocalTime(), alarmMode = true,
            ),
        )
        val r = FireCheck.check(t, zone, now) as FireCheck.Result.Fires
        assertEquals(ZonedDateTime.of(2026, 9, 26, 19, 15, 0, 0, zone), r.at)
        assertEquals("Sat 26 Sep 2026 19:15", FireCheck.describe(r.at))
        assertEquals(60L, FireCheck.minutesUntil(r.at, now))
    }

    @Test
    fun `SOMEDAY and meter-only tasks have no clock fire but are fine`() {
        val someday = task(ReminderFactory.NewReminder(type = TaskType.SOMEDAY, title = "Shower tray"))
        assertTrue(FireCheck.check(someday, zone, now) is FireCheck.Result.NoClockFire)
        val meter = task(ReminderFactory.NewReminder(type = TaskType.RECURRING, title = "Oil", meterName = "car", meterInterval = 10000.0))
        assertTrue(FireCheck.check(meter, zone, now) is FireCheck.Result.NoClockFire)
    }

    @Test
    fun `NAG without an interval is rejected`() {
        val nag = task(ReminderFactory.NewReminder(type = TaskType.NAG, title = "Call dentist"))
        assertTrue(FireCheck.check(nag, zone, now) is FireCheck.Result.Problem)
    }
}
