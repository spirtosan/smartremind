package com.smartremind.agent.tools

import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.toSchedule
import com.smartremind.engine.EngineTuning
import com.smartremind.engine.OccurrenceEngine
import com.smartremind.engine.TaskType
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Pure (Android- and org.json-free, so unit-tested) time helpers for the reminder tools:
 *
 *  - [fromNow] / [shift]: the arithmetic the model must NOT do itself ("in 60 minutes", "30 minutes
 *    later"). Done here, deterministically, across midnight and DST.
 *  - [check]: before a reminder is saved, ask the real engine when it would fire. A timed reminder
 *    with no fire time, or one already in the past, is rejected — so the model can never report
 *    "done" for something that will never ring (the 2026-09-26 celery bug).
 *  - [describe]: the human fire time echoed back to the model ("Sat 26 Sep 2026 19:14").
 */
object FireCheck {

    sealed interface Result {
        /** Will fire at [at]. */
        data class Fires(val at: ZonedDateTime) : Result

        /** Legitimately has no clock fire (SOMEDAY, or a meter-only maintenance task). */
        data class NoClockFire(val note: String) : Result

        /** Must not be saved as is: [message] tells the model what to fix. */
        data class Problem(val message: String) : Result
    }

    /** [sentAt] + [minutes], rounded UP to the whole minute (a reminder stores HH:MM). */
    fun fromNow(sentAt: ZonedDateTime, minutes: Long): LocalDateTime {
        val t = sentAt.plusMinutes(minutes)
        val whole = t.truncatedTo(ChronoUnit.MINUTES)
        return (if (whole.isBefore(t)) whole.plusMinutes(1) else whole).toLocalDateTime()
    }

    /** Move an existing due date/time by [minutes] (negative = earlier). All-day uses the default time. */
    fun shift(date: LocalDate, time: LocalTime?, minutes: Long): LocalDateTime =
        LocalDateTime.of(date, time ?: EngineTuning.DEFAULT_ALL_DAY_TIME).plusMinutes(minutes)

    /**
     * When would [t] fire, as the engine will compute it? [rejectPast] is true for a create or an
     * edit that changed the date/time: a one-shot EVENT/DEADLINE whose moment has already passed is
     * then a [Result.Problem] (the model must ask or pick a future time), not a silent miss.
     */
    fun check(t: TaskEntity, zone: ZoneId, now: ZonedDateTime, rejectPast: Boolean = true): Result {
        if (t.type == TaskType.SOMEDAY) return Result.NoClockFire("Someday items never ring; they surface in the weekly review.")
        val createdAt = Instant.ofEpochMilli(t.createdAt).atZone(zone)
        val next = runCatching { OccurrenceEngine.nextOccurrence(t.toSchedule(), zone, now, createdAt, null) }.getOrNull()
        if (next == null) {
            if (t.meterInterval != null) return Result.NoClockFire("Fires when the meter reading crosses the threshold.")
            return Result.Problem(missingFieldsMessage(t.type))
        }
        if (rejectPast && (t.type == TaskType.EVENT || t.type == TaskType.DEADLINE) && next.isBefore(now)) {
            return Result.Problem(
                "That moment (${describe(next)}) is already in the past — it is now ${describe(now)}. " +
                    "Nothing was saved. Ask the user, or use a future date/time (for 'in N minutes' use in_minutes).",
            )
        }
        return Result.Fires(next)
    }

    /** Whole minutes from [now] until [at] (never negative). */
    fun minutesUntil(at: ZonedDateTime, now: ZonedDateTime): Long =
        Duration.between(now, at).toMinutes().coerceAtLeast(0)

    /** "Sat 26 Sep 2026 19:14" — English on purpose: it's for the model, which translates for the user. */
    fun describe(at: ZonedDateTime): String = at.format(HUMAN)

    private val HUMAN: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM yyyy HH:mm", Locale.ENGLISH)

    private fun missingFieldsMessage(type: TaskType): String = "Nothing was saved: this reminder would never ring. " + when (type) {
        TaskType.EVENT, TaskType.DEADLINE ->
            "It needs a due_date (YYYY-MM-DD) plus due_time, or in_minutes for a relative time like 'in 1 hour'."
        TaskType.ANNIVERSARY -> "It needs a due_date (YYYY-MM-DD)."
        TaskType.NAG -> "It needs nag_interval_hours."
        TaskType.RECURRING -> "It needs rec_freq and rec_anchor (plus rec_times_of_day for clock times)."
        TaskType.WINDOW -> "It needs rec_freq for how often to check."
        TaskType.CONSUMABLE -> "It needs stock_qty, dose_per_intake and restock_lead_days."
        TaskType.SOMEDAY -> ""
    }
}
