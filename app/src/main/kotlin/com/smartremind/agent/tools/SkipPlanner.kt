package com.smartremind.agent.tools

import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.RECURRING_TYPES
import com.smartremind.data.repo.SKIP_RETENTION_DAYS
import com.smartremind.data.repo.toSchedule
import com.smartremind.engine.OccurrenceEngine
import com.smartremind.engine.SkipSet
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Pure (Android- and org.json-free, unit-tested) planner behind the `skip_dates` tool: cancel or
 * restore any set of specific days / single times of a repeating reminder — "no Italian tomorrow",
 * "skip Tue, Wed and Fri next week", "skip the 9th–13th of November", "only the evening pill on
 * Friday". The schedule itself (days, times, end date) is never touched.
 *
 * Every requested entry gets its own honest [Outcome] — checked against the REAL schedule, so a day
 * that had nothing on it is reported as such instead of "done" — and the plan carries the next
 * fires as the engine will compute them, so the assistant reports facts, not guesses.
 */
object SkipPlanner {

    enum class Status {
        /** Newly cancelled. */
        SKIPPED,
        /** Was already cancelled — nothing changed. */
        ALREADY_SKIPPED,
        /** The schedule has no occurrence there (wrong weekday, after the end date, other time) — nothing changed. */
        NOT_SCHEDULED,
        /** That day/time has already passed — nothing changed. */
        PAST,
        /** Restored (un-cancelled). */
        RESTORED,
        /** Asked to restore something that wasn't cancelled — nothing changed. */
        WAS_NOT_SKIPPED,
        /** Couldn't read it as a date — nothing changed. */
        INVALID,
    }

    data class Outcome(
        val input: String,
        val status: Status,
        /** The day/time this outcome is about, human-readable ("Thu 8 Oct 2026" / "Thu 8 Oct 2026 10:50"). */
        val label: String?,
        /** For SKIPPED / RESTORED: the occurrences affected. For NOT_SCHEDULED on a time: what IS on that day. */
        val occurrences: List<String> = emptyList(),
        val note: String? = null,
    )

    data class Plan(
        /** The task with its new skip set — null when nothing changed (don't save). */
        val updated: TaskEntity?,
        val outcomes: List<Outcome>,
        /** Cancelled days/times still ahead, after this change. */
        val skippedAhead: List<String>,
        /** The next fires after this change, as the engine computes them. */
        val nextFires: List<String>,
        /** Problem with the whole request (wrong type…) — nothing changed. */
        val error: String? = null,
    )

    /** Longest date range ("2026-11-09..2026-11-13") accepted in one entry. */
    const val MAX_RANGE_DAYS = 366L

    fun plan(
        task: TaskEntity,
        add: List<String>,
        restore: List<String>,
        restoreAll: Boolean,
        zone: ZoneId,
        now: ZonedDateTime,
        lastDoneAt: ZonedDateTime?,
    ): Plan {
        if (task.type !in RECURRING_TYPES) {
            return Plan(
                null, emptyList(), emptyList(), emptyList(),
                error = "Nothing was changed: \"${task.title}\" is a one-time ${task.type.name} reminder, not a repeating one. " +
                    "To cancel it use delete_reminder; to move it use edit_reminder.",
            )
        }
        val createdAt = Instant.ofEpochMilli(task.createdAt).atZone(zone)
        val today = now.toLocalDate()
        val schedule = task.toSchedule()
        val original = schedule.skips
        var skips = original
        val outcomes = mutableListOf<Outcome>()

        fun occurrencesOn(date: LocalDate) =
            OccurrenceEngine.occurrencesOn(date, schedule, zone, now, createdAt, lastDoneAt)

        fun endNote(date: LocalDate): String? =
            task.recEndDate?.let(LocalDate::parse)?.takeIf { date.isAfter(it) }?.let { "The repeat ends on ${day(it)}." }

        fun addDay(input: String, date: LocalDate, quietIfEmpty: Boolean) {
            val entry = SkipSet.Entry.Day(date)
            when {
                date.isBefore(today) -> outcomes += Outcome(input, Status.PAST, day(date))
                skips.contains(entry) -> outcomes += Outcome(input, Status.ALREADY_SKIPPED, day(date))
                else -> {
                    val occ = occurrencesOn(date)
                    if (occ.isEmpty()) {
                        if (!quietIfEmpty) {
                            val note = endNote(date) ?: if (date == today) "Nothing more is scheduled today." else "Nothing is scheduled that day."
                            outcomes += Outcome(input, Status.NOT_SCHEDULED, day(date), note = note)
                        }
                    } else {
                        skips = skips.plus(entry)
                        outcomes += Outcome(input, Status.SKIPPED, day(date), occ.map(::time))
                    }
                }
            }
        }

        for (raw in add) {
            val input = raw.trim()
            val range = parseRange(input)
            if (range != null) {
                val (from, to) = range
                val before = outcomes.size
                var d = from
                while (!d.isAfter(to)) {
                    if (!d.isBefore(today)) addDay(input, d, quietIfEmpty = true)
                    d = d.plusDays(1)
                }
                if (outcomes.size == before) {
                    outcomes += Outcome(
                        input, if (to.isBefore(today)) Status.PAST else Status.NOT_SCHEDULED, "${day(from)} – ${day(to)}",
                        note = endNote(from) ?: "Nothing is scheduled in that range.",
                    )
                }
                continue
            }
            when (val entry = SkipSet.parseEntry(input)) {
                null -> outcomes += Outcome(input, Status.INVALID, null, note = "Use 'YYYY-MM-DD', 'YYYY-MM-DD HH:MM' or 'YYYY-MM-DD..YYYY-MM-DD'.")
                is SkipSet.Entry.Day -> addDay(input, entry.date, quietIfEmpty = false)
                is SkipSet.Entry.Time -> {
                    val at = entry.at.atZone(zone)
                    val onDay = occurrencesOn(entry.date)
                    when {
                        at.isBefore(now) -> outcomes += Outcome(input, Status.PAST, time(at))
                        skips.contains(entry) -> outcomes += Outcome(input, Status.ALREADY_SKIPPED, time(at))
                        onDay.none { it.toLocalDateTime().truncatedTo(ChronoUnit.MINUTES) == entry.at } ->
                            outcomes += Outcome(
                                input, Status.NOT_SCHEDULED, time(at), onDay.map(::time),
                                note = endNote(entry.date) ?: if (onDay.isEmpty()) "Nothing is scheduled that day." else "Not at that time; see occurrences for what is scheduled that day.",
                            )
                        else -> {
                            skips = skips.plus(entry)
                            outcomes += Outcome(input, Status.SKIPPED, time(at), listOf(time(at)))
                        }
                    }
                }
            }
        }

        val toRestore = if (restoreAll) original.upcoming(today).map { it.format() } else restore
        for (raw in toRestore) {
            val input = raw.trim()
            val entry = SkipSet.parseEntry(input)
            if (entry == null) {
                outcomes += Outcome(input, Status.INVALID, null, note = "Use 'YYYY-MM-DD' or 'YYYY-MM-DD HH:MM'.")
                continue
            }
            val label = when (entry) {
                is SkipSet.Entry.Day -> day(entry.date)
                is SkipSet.Entry.Time -> time(entry.at.atZone(zone))
            }
            val hasDayLevel = entry is SkipSet.Entry.Day && skips.times.any { it.toLocalDate() == entry.date }
            if (!skips.contains(entry) && !hasDayLevel) {
                outcomes += Outcome(input, Status.WAS_NOT_SKIPPED, label)
                continue
            }
            if (entry is SkipSet.Entry.Time && entry.date in skips.days) {
                // The whole day is cancelled: restoring one time means "cancel the day except this time".
                val others = occurrencesOn(entry.date).map { it.toLocalDateTime().truncatedTo(ChronoUnit.MINUTES) }.filter { it != entry.at }
                skips = others.fold(skips.minus(SkipSet.Entry.Day(entry.date))) { acc, t -> acc.plus(SkipSet.Entry.Time(t)) }
            } else {
                skips = skips.minus(entry)
            }
            outcomes += Outcome(input, Status.RESTORED, label)
        }

        val pruned = skips.prunedBefore(today.minusDays(SKIP_RETENTION_DAYS))
        val changed = pruned.toCsv() != original.toCsv()
        val result = if (changed) task.copy(skipDates = pruned.toCsv()) else task
        val next = OccurrenceEngine.upcoming(result.toSchedule(), zone, now, createdAt, lastDoneAt, limit = 5)
        return Plan(
            updated = if (changed) result else null,
            outcomes = outcomes,
            skippedAhead = pruned.upcoming(today).map { describeEntry(it, zone) },
            nextFires = next.map(FireCheck::describe),
        )
    }

    /** "2026-11-09..2026-11-13" (also accepts " to " and an en dash) → the two dates, if valid and not too long. */
    fun parseRange(input: String): Pair<LocalDate, LocalDate>? {
        val parts = input.split("..", "–", " to ").map { it.trim() }
        if (parts.size != 2) return null
        val a = runCatching { LocalDate.parse(parts[0]) }.getOrNull() ?: return null
        val b = runCatching { LocalDate.parse(parts[1]) }.getOrNull() ?: return null
        val (from, to) = if (b.isBefore(a)) b to a else a to b
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) return null
        return from to to
    }

    fun describeEntry(e: SkipSet.Entry, zone: ZoneId): String = when (e) {
        is SkipSet.Entry.Day -> "${day(e.date)} (whole day)"
        is SkipSet.Entry.Time -> time(e.at.atZone(zone))
    }

    private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
    fun day(d: LocalDate): String = d.format(DAY)
    private fun time(z: ZonedDateTime): String = FireCheck.describe(z)
}
