package com.smartremind.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Skip dates (2026-10-07): "no Italian tomorrow" must really drop that occurrence, keep the rest of
 * the schedule, and survive a recompute from "now" (the bug: skip said done, the lesson still rang).
 */
class SkipDatesEngineTest {

    private val zone: ZoneId = ZoneId.of("Europe/Sofia")
    private val createdAt = ZonedDateTime.of(2026, 10, 5, 12, 0, 0, 0, zone)
    private val now = ZonedDateTime.of(2026, 10, 7, 18, 11, 0, 0, zone) // Wed evening

    /** Italian lessons: Tue–Fri 10:50. */
    private fun lessons(skips: String? = null, end: LocalDate? = null) = TaskSchedule(
        type = TaskType.RECURRING,
        recFreq = RecurrenceFrequency.WEEKLY,
        recAnchor = RecurrenceAnchor.CALENDAR,
        recDaysOfWeek = setOf(DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
        recTimesOfDay = listOf(LocalTime.of(10, 50)),
        recEndDate = end,
        skips = SkipSet.parse(skips),
    )

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int) = ZonedDateTime.of(y, m, d, h, min, 0, 0, zone)

    // --- SkipSet ---

    @Test
    fun `parses days and single times, ignores junk, round-trips sorted`() {
        val s = SkipSet.parse("2026-10-20T19:30, 2026-10-08,garbage,2026-13-01,2026-10-20")
        assertEquals(setOf(LocalDate.of(2026, 10, 8), LocalDate.of(2026, 10, 20)), s.days)
        assertEquals(setOf(LocalDateTime.of(2026, 10, 20, 19, 30)), s.times)
        assertEquals("2026-10-08,2026-10-20,2026-10-20T19:30", s.toCsv())
        assertEquals(s, SkipSet.parse(s.toCsv()))
    }

    @Test
    fun `entry accepts a space or T between date and time`() {
        assertEquals(SkipSet.Entry.Time(LocalDateTime.of(2026, 10, 9, 8, 5)), SkipSet.parseEntry("2026-10-09 8:05"))
        assertEquals(SkipSet.Entry.Time(LocalDateTime.of(2026, 10, 9, 20, 0)), SkipSet.parseEntry("2026-10-09T20:00"))
        assertNull(SkipSet.parseEntry("tomorrow"))
        assertNull(SkipSet.parse("").toCsv())
    }

    @Test
    fun `covers a whole day or exactly one time`() {
        val s = SkipSet.parse("2026-10-08,2026-10-09T20:00")
        assertTrue(s.covers(at(2026, 10, 8, 10, 50)))
        assertTrue(s.covers(at(2026, 10, 9, 20, 0)))
        assertFalse(s.covers(at(2026, 10, 9, 8, 0)))
    }

    @Test
    fun `removing a day also removes single times on it, prune drops old entries`() {
        val s = SkipSet.parse("2026-10-08,2026-10-08T10:50,2026-09-01")
        assertEquals("2026-09-01", s.minus(SkipSet.Entry.Day(LocalDate.of(2026, 10, 8))).toCsv())
        assertEquals("2026-10-08,2026-10-08T10:50", s.prunedBefore(LocalDate.of(2026, 10, 1)).toCsv())
    }

    // --- OccurrenceEngine with skips ---

    @Test
    fun `without skips tomorrow's lesson is next`() {
        assertEquals(at(2026, 10, 8, 10, 50), OccurrenceEngine.nextOccurrence(lessons(), zone, now, createdAt))
    }

    @Test
    fun `skipping tomorrow moves the next fire to Friday and stays there on every recompute`() {
        val s = lessons(skips = "2026-10-08")
        assertEquals(at(2026, 10, 9, 10, 50), OccurrenceEngine.nextOccurrence(s, zone, now, createdAt))
        // Recompute later the same night / next morning before the lesson: still Friday.
        assertEquals(at(2026, 10, 9, 10, 50), OccurrenceEngine.nextOccurrence(s, zone, at(2026, 10, 8, 9, 0), createdAt))
    }

    @Test
    fun `scattered days across weeks and months are all skipped, the rest fires`() {
        // 3 days next week + 3 days in the 2nd week of November.
        val s = lessons(skips = "2026-10-13,2026-10-14,2026-10-16,2026-11-10,2026-11-11,2026-11-13")
        val next = OccurrenceEngine.upcoming(s, zone, at(2026, 10, 12, 0, 0), createdAt, limit = 3)
        assertEquals(listOf(at(2026, 10, 15, 10, 50), at(2026, 10, 20, 10, 50), at(2026, 10, 21, 10, 50)), next)
        val nov = OccurrenceEngine.upcoming(s, zone, at(2026, 11, 9, 0, 0), createdAt, limit = 2)
        assertEquals(listOf(at(2026, 11, 12, 10, 50), at(2026, 11, 17, 10, 50)), nov)
    }

    @Test
    fun `end date still ends the series - skipping its last days leaves nothing`() {
        val s = lessons(skips = "2026-10-08,2026-10-09", end = LocalDate.of(2026, 10, 9))
        assertNull(OccurrenceEngine.nextOccurrence(s, zone, now, createdAt))
        assertEquals(emptyList<ZonedDateTime>(), OccurrenceEngine.upcoming(s, zone, now, createdAt))
    }

    @Test
    fun `skipping one dose keeps the other dose that day`() {
        val pills = TaskSchedule(
            type = TaskType.RECURRING, recFreq = RecurrenceFrequency.DAILY, recAnchor = RecurrenceAnchor.CALENDAR,
            recTimesOfDay = listOf(LocalTime.of(8, 0), LocalTime.of(20, 0)), skips = SkipSet.parse("2026-10-08T08:00"),
        )
        val next = OccurrenceEngine.upcoming(pills, zone, now, createdAt, limit = 3)
        assertEquals(listOf(at(2026, 10, 7, 20, 0), at(2026, 10, 8, 20, 0), at(2026, 10, 9, 8, 0)), next)
    }

    @Test
    fun `occurrencesOn ignores skips and reports what the raw schedule has that day`() {
        val s = lessons(skips = "2026-10-08")
        assertEquals(listOf(at(2026, 10, 8, 10, 50)), OccurrenceEngine.occurrencesOn(LocalDate.of(2026, 10, 8), s, zone, now, createdAt))
        assertEquals(emptyList<ZonedDateTime>(), OccurrenceEngine.occurrencesOn(LocalDate.of(2026, 10, 10), s, zone, now, createdAt)) // Saturday
    }

    @Test
    fun `nag skips a whole day`() {
        val nag = TaskSchedule(type = TaskType.NAG, nagIntervalHours = 12.0, skips = SkipSet.parse("2026-10-08"))
        val next = OccurrenceEngine.nextOccurrence(nag, zone, now, createdAt)!!
        assertEquals(LocalDate.of(2026, 10, 9), next.toLocalDate())
    }

    @Test
    fun `completion-anchored repeat moves to the next free day at the same time`() {
        val water = TaskSchedule(
            type = TaskType.RECURRING, recFreq = RecurrenceFrequency.DAILY, recInterval = 3, recAnchor = RecurrenceAnchor.COMPLETION,
            recTimesOfDay = listOf(LocalTime.of(9, 0)), skips = SkipSet.parse("2026-10-08,2026-10-09"),
        )
        val lastDone = ZonedDateTime.of(2026, 10, 5, 9, 0, 0, 0, zone) // due Oct 8
        assertEquals(at(2026, 10, 10, 9, 0), OccurrenceEngine.nextOccurrence(water, zone, now, createdAt, lastDone))
    }

    @Test
    fun `anniversary skipped this year comes back next year`() {
        val bday = TaskSchedule(type = TaskType.ANNIVERSARY, dueLocalDate = LocalDate.of(1960, 10, 20), skips = SkipSet.parse("2026-10-20"))
        assertEquals(2027, OccurrenceEngine.nextOccurrence(bday, zone, now, createdAt)!!.year)
    }

    @Test
    fun `housekeeping does not count a cancelled occurrence as missed`() {
        val missed = CalendarRecurrenceEngine.occurrencesBetween(
            freq = RecurrenceFrequency.DAILY, interval = 1, daysOfWeek = emptySet(), dayOfMonth = null,
            timesOfDay = listOf(LocalTime.of(10, 0)), endDate = null, anchorDate = LocalDate.of(2026, 10, 1), zone = zone,
            since = at(2026, 10, 5, 0, 0), now = at(2026, 10, 8, 0, 0), skips = SkipSet.parse("2026-10-06"),
        )
        assertEquals(listOf(at(2026, 10, 5, 10, 0), at(2026, 10, 7, 10, 0)), missed)
    }
}
