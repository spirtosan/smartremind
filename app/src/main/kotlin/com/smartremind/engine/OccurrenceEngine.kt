package com.smartremind.engine

import java.time.ZoneId
import java.time.ZonedDateTime

/** Top-level dispatcher: computes the next fire instant for a task, routed by behavior type. */
object OccurrenceEngine {

    /**
     * @param createdAt used as the CALENDAR-grid anchor fallback (when no due date is set), the
     *   COMPLETION-anchor fallback when the task has never been done, and the CONSUMABLE
     *   stock-recorded-at fallback when the task predates D-19 and has none set.
     * @param lastDoneAt last DONE completion instant, for COMPLETION-anchor recurrence.
     * Returns null for SOMEDAY (never fires) or when required type-specific fields are missing.
     */
    fun nextOccurrence(
        schedule: TaskSchedule,
        zone: ZoneId,
        now: ZonedDateTime,
        createdAt: ZonedDateTime,
        lastDoneAt: ZonedDateTime? = null
    ): ZonedDateTime? {
        val skips = schedule.skips
        if (skips.isEmpty()) return rawNext(schedule, zone, now, createdAt, lastDoneAt)
        // Step over cancelled occurrences (SkipSet). Every source engine is cursor-based (returns the
        // next instant at/after its `now`), so probing just past a cancelled one finds the one after.
        var probe = now
        var previous: ZonedDateTime? = null
        repeat(MAX_SKIP_HOPS) {
            val occ = rawNext(schedule, zone, probe, createdAt, lastDoneAt) ?: return null
            if (!skips.covers(occ)) return occ
            if (occ == previous) {
                // Not cursor-based: COMPLETION-anchor recurrence (fixed by the last DONE) moves to the
                // next uncancelled day at the same time; a one-shot date simply has no later instant.
                return if (schedule.type == TaskType.RECURRING && schedule.recAnchor == RecurrenceAnchor.COMPLETION) {
                    generateSequence(occ.plusDays(1)) { it.plusDays(1) }.take(MAX_SKIP_HOPS).firstOrNull { !skips.covers(it) }
                } else {
                    null
                }
            }
            previous = occ
            probe = occ.plusSeconds(1)
        }
        return null
    }

    /**
     * The next [limit] occurrences at/after [now] with cancelled ones removed — what the app and the
     * assistant show as "next fires" so nobody has to guess the schedule (the 2026-10-07 skip bug).
     */
    fun upcoming(
        schedule: TaskSchedule,
        zone: ZoneId,
        now: ZonedDateTime,
        createdAt: ZonedDateTime,
        lastDoneAt: ZonedDateTime? = null,
        limit: Int = 5
    ): List<ZonedDateTime> {
        val out = mutableListOf<ZonedDateTime>()
        var probe = now
        while (out.size < limit) {
            val occ = nextOccurrence(schedule, zone, probe, createdAt, lastDoneAt) ?: break
            if (out.isNotEmpty() && occ == out.last()) break // fixed one-shot / COMPLETION: no further instants
            out += occ
            probe = occ.plusSeconds(1)
        }
        return out
    }

    /**
     * The raw schedule's occurrences (skips IGNORED) that fall on [date], at/after [now] — lets the
     * skip tool tell "cancelled" apart from "there was nothing scheduled that day anyway".
     */
    fun occurrencesOn(
        date: java.time.LocalDate,
        schedule: TaskSchedule,
        zone: ZoneId,
        now: ZonedDateTime,
        createdAt: ZonedDateTime,
        lastDoneAt: ZonedDateTime? = null
    ): List<ZonedDateTime> {
        val raw = schedule.copy(skips = SkipSet())
        val dayStart = date.atStartOfDay(zone)
        var probe = if (dayStart.isAfter(now)) dayStart else now
        val out = mutableListOf<ZonedDateTime>()
        repeat(MAX_DAY_SCAN) {
            val occ = nextOccurrence(raw, zone, probe, createdAt, lastDoneAt) ?: return out
            if (occ.toLocalDate() != date) return out
            if (out.isNotEmpty() && occ == out.last()) return out
            out += occ
            probe = occ.plusSeconds(1)
        }
        return out
    }

    private const val MAX_SKIP_HOPS = 2000
    private const val MAX_DAY_SCAN = 500

    private fun rawNext(
        schedule: TaskSchedule,
        zone: ZoneId,
        now: ZonedDateTime,
        createdAt: ZonedDateTime,
        lastDoneAt: ZonedDateTime?
    ): ZonedDateTime? = when (schedule.type) {
        TaskType.EVENT, TaskType.DEADLINE ->
            FixedDateEngine.fixedOccurrence(schedule.dueLocalDate, schedule.dueLocalTime, zone)

        TaskType.ANNIVERSARY ->
            schedule.dueLocalDate?.let {
                FixedDateEngine.anniversaryOccurrence(it, schedule.dueLocalTime, zone, now)
            }

        TaskType.WINDOW ->
            schedule.recFreq?.let { freq ->
                CalendarRecurrenceEngine.nextOccurrence(
                    freq = freq,
                    interval = schedule.recInterval,
                    daysOfWeek = schedule.recDaysOfWeek,
                    dayOfMonth = schedule.recDayOfMonth,
                    timesOfDay = schedule.recTimesOfDay,
                    endDate = schedule.recEndDate,
                    anchorDate = schedule.dueLocalDate ?: createdAt.toLocalDate(),
                    zone = zone,
                    now = now,
                    notBefore = schedule.notBefore
                )
            }

        TaskType.NAG ->
            schedule.nagIntervalHours?.let { hours ->
                NagEngine.nextOccurrence(hours, createdAt, schedule.notBefore, zone, now)
            }

        TaskType.RECURRING -> when (schedule.recAnchor) {
            RecurrenceAnchor.CALENDAR -> schedule.recFreq?.let { freq ->
                CalendarRecurrenceEngine.nextOccurrence(
                    freq = freq,
                    interval = schedule.recInterval,
                    daysOfWeek = schedule.recDaysOfWeek,
                    dayOfMonth = schedule.recDayOfMonth,
                    timesOfDay = schedule.recTimesOfDay,
                    endDate = schedule.recEndDate,
                    anchorDate = schedule.dueLocalDate ?: createdAt.toLocalDate(),
                    zone = zone,
                    now = now,
                    notBefore = schedule.notBefore
                )
            }
            RecurrenceAnchor.COMPLETION -> schedule.recFreq?.let { freq ->
                CompletionRecurrenceEngine.nextOccurrence(
                    freq = freq,
                    interval = schedule.recInterval,
                    timesOfDay = schedule.recTimesOfDay,
                    lastAnchor = lastDoneAt ?: createdAt,
                    zone = zone
                )
            }
            null -> null
        }

        TaskType.CONSUMABLE -> {
            val stockQty = schedule.stockQty
            val dosePerIntake = schedule.dosePerIntake
            val restockLeadDays = schedule.restockLeadDays
            if (stockQty != null && dosePerIntake != null && restockLeadDays != null) {
                ConsumableEngine.nextOccurrence(
                    stockRecordedAt = schedule.stockRecordedAt ?: createdAt.toLocalDate(),
                    stockQty = stockQty,
                    dosePerIntake = dosePerIntake,
                    intakesPerDay = schedule.recTimesOfDay.size.coerceAtLeast(1),
                    restockLeadDays = restockLeadDays,
                    zone = zone,
                    now = now
                )
            } else {
                null
            }
        }

        TaskType.SOMEDAY -> null
    }

    /**
     * Meter-based maintenance (acceptance test #3, car oil): due when EITHER the time-based
     * occurrence has arrived OR the meter threshold has been crossed — never meter-only, since a
     * task with meter fields set can still have an earlier time-based due date (e.g. the 12-month
     * service interval firing before 10,000 km is reached).
     *
     * [latestMeterValue] is the most recent MeterReading for this task's meter (queried by the
     * caller; engine has no DB access). Null (no reading yet) means the meter leg is never due.
     */
    fun isDue(
        schedule: TaskSchedule,
        zone: ZoneId,
        now: ZonedDateTime,
        createdAt: ZonedDateTime,
        lastDoneAt: ZonedDateTime? = null,
        latestMeterValue: Double? = null
    ): Boolean {
        val timeOccurrence = nextOccurrence(schedule, zone, now, createdAt, lastDoneAt)
        val lastDoneMeter = schedule.lastDoneMeter
        val meterInterval = schedule.meterInterval
        val meterDue = latestMeterValue != null && lastDoneMeter != null && meterInterval != null &&
            MeterEngine.isMeterDue(latestMeterValue, lastDoneMeter, meterInterval)
        return MeterEngine.isDue(timeOccurrence, now, meterDue)
    }
}
