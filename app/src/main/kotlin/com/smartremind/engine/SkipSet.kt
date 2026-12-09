package com.smartremind.engine

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * Exceptions to a repeating schedule — the days (or single times) the user cancelled: "no Italian
 * tomorrow", "skip the 13th, 15th and 17th next month", "skip only the evening pill on Friday".
 * Plain Kotlin (no Room/Android) so the engine and its tests use it directly.
 *
 * Stored on the task as one CSV string (tasks.skip_dates), sorted, e.g.
 * `2026-10-08,2026-10-20T19:30` where
 *  - `YYYY-MM-DD`        = every occurrence on that whole day is cancelled;
 *  - `YYYY-MM-DDTHH:MM`  = only that one occurrence is cancelled (other times that day still fire).
 *
 * The schedule itself never changes: the engine just steps over any occurrence the set [covers], so
 * the next one after it fires as usual. Removing an entry brings that occurrence back.
 */
data class SkipSet(
    val days: Set<LocalDate> = emptySet(),
    val times: Set<LocalDateTime> = emptySet(),
) {
    fun isEmpty(): Boolean = days.isEmpty() && times.isEmpty()

    /** True when the occurrence at [at] is cancelled (its whole day, or that exact minute). */
    fun covers(at: ZonedDateTime): Boolean =
        at.toLocalDate() in days || at.toLocalDateTime().truncatedTo(ChronoUnit.MINUTES) in times

    fun plus(entry: Entry): SkipSet = when (entry) {
        is Entry.Day -> copy(days = days + entry.date)
        is Entry.Time -> copy(times = times + entry.at)
    }

    /** Removes the entry; removing a whole day also brings back any single times stored on it. */
    fun minus(entry: Entry): SkipSet = when (entry) {
        is Entry.Day -> copy(days = days - entry.date, times = times.filterTo(mutableSetOf()) { it.toLocalDate() != entry.date })
        is Entry.Time -> copy(times = times - entry.at)
    }

    fun contains(entry: Entry): Boolean = when (entry) {
        is Entry.Day -> entry.date in days
        is Entry.Time -> entry.at in times || entry.at.toLocalDate() in days
    }

    /** Drops entries before [date] — they can no longer affect any fire. Keeps the column short. */
    fun prunedBefore(date: LocalDate): SkipSet =
        SkipSet(days.filterTo(mutableSetOf()) { !it.isBefore(date) }, times.filterTo(mutableSetOf()) { !it.toLocalDate().isBefore(date) })

    /** All entries, sorted by date then time (a whole day sorts before single times on it). */
    fun entries(): List<Entry> =
        (days.map { Entry.Day(it) } + times.map { Entry.Time(it) })
            .sortedWith(compareBy<Entry>({ it.date }, { (it as? Entry.Time)?.at?.toLocalTime() }))

    /** Entries from [from] on (the ones still ahead) — what the app and the assistant show. */
    fun upcoming(from: LocalDate): List<Entry> = entries().filter { !it.date.isBefore(from) }

    /** CSV for the tasks.skip_dates column; null when empty. */
    fun toCsv(): String? = entries().takeIf { it.isNotEmpty() }?.joinToString(",") { it.format() }

    sealed interface Entry {
        val date: LocalDate
        fun format(): String

        data class Day(override val date: LocalDate) : Entry {
            override fun format(): String = date.toString()
        }

        data class Time(val at: LocalDateTime) : Entry {
            override val date: LocalDate get() = at.toLocalDate()
            override fun format(): String = at.truncatedTo(ChronoUnit.MINUTES).toString().take(16)
        }
    }

    companion object {
        private val DAY = Regex("""\d{4}-\d{2}-\d{2}""")
        private val TIME = Regex("""(\d{4}-\d{2}-\d{2})[T ](\d{1,2}):(\d{2})""")

        /**
         * One entry: `YYYY-MM-DD` (whole day) or `YYYY-MM-DD HH:MM` / `YYYY-MM-DDTHH:MM` (one time).
         * Null when it is neither (or not a real date/time).
         */
        fun parseEntry(raw: String): Entry? {
            val s = raw.trim()
            return runCatching {
                when {
                    DAY.matches(s) -> Entry.Day(LocalDate.parse(s))
                    TIME.matches(s) -> {
                        val m = TIME.matchEntire(s)!!
                        val date = LocalDate.parse(m.groupValues[1])
                        Entry.Time(date.atTime(m.groupValues[2].toInt(), m.groupValues[3].toInt()))
                    }
                    else -> null
                }
            }.getOrNull()
        }

        /** Lenient: a malformed entry is ignored rather than breaking the whole schedule. */
        fun parse(csv: String?): SkipSet {
            if (csv.isNullOrBlank()) return SkipSet()
            return csv.split(",").mapNotNull { parseEntry(it) }.fold(SkipSet()) { acc, e -> acc.plus(e) }
        }
    }
}
