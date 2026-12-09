package com.smartremind.agent.tools

import com.smartremind.data.entity.TaskEntity
import com.smartremind.engine.SkipSet
import com.smartremind.engine.TaskType
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure, Android-free renderer of a compact plain-language summary of a reminder, plus the stakes
 * classification the smart-confirm flow uses (doc 02 §3). Kept out of the tools so it is unit-tested
 * without org.json or a device.
 *
 * It never invents anything — it only reads back the fields already stored on the task, exactly as
 * the engine will schedule them. The wording mirrors how the app talks about the 8 behaviors.
 */
object ReminderSummary {

    /**
     * High-stakes = a result the model must not get quietly wrong: a hard DEADLINE, a yearly
     * ANNIVERSARY, a CONSUMABLE with a computed run-out, or anything set to ring as a loud alarm.
     * These always get a prominent confirm card; everything else gets a light, undoable line.
     */
    fun isHighStakes(t: TaskEntity): Boolean =
        t.alarmMode ||
            t.type == TaskType.DEADLINE ||
            t.type == TaskType.ANNIVERSARY ||
            t.type == TaskType.CONSUMABLE

    /**
     * e.g. "Recurring · every day · 08:00, 20:00 · alarm" or "Deadline · by 2026-10-31", plus
     * "skips Thu 8 Oct" when days are cancelled (only those from [today] on; default: the real today).
     */
    fun of(t: TaskEntity, today: LocalDate? = null): String {
        val head = typeLabel(t.type)
        val detail = when (t.type) {
            TaskType.EVENT -> dateTime(t.dueLocalDate, t.dueLocalTime)
            TaskType.ANNIVERSARY -> t.dueLocalDate?.let { "$it each year" }
            TaskType.DEADLINE -> t.dueLocalDate?.let { "by $it" + timeSuffix(t.dueLocalTime) }
            TaskType.WINDOW -> t.windowHint?.let { "checking ($it)" } ?: "checking for the date"
            TaskType.NAG -> t.nagIntervalHours?.let { "every ${trimNum(it)} h" + notBeforeSuffix(t.notBefore) }
            TaskType.RECURRING -> recurring(t)
            TaskType.CONSUMABLE -> consumable(t)
            TaskType.SOMEDAY -> "no date"
        }
        val parts = buildList {
            add(head)
            if (!detail.isNullOrBlank()) add(detail)
            skipsText(t, today)?.let { add(it) }
            if (t.alarmMode) add("alarm")
        }
        return parts.joinToString(" · ")
    }

    private fun typeLabel(type: TaskType): String = when (type) {
        TaskType.EVENT -> "Event"
        TaskType.ANNIVERSARY -> "Anniversary"
        TaskType.DEADLINE -> "Deadline"
        TaskType.WINDOW -> "Window"
        TaskType.NAG -> "Nag"
        TaskType.RECURRING -> "Recurring"
        TaskType.CONSUMABLE -> "Consumable"
        TaskType.SOMEDAY -> "Someday"
    }

    private fun recurring(t: TaskEntity): String {
        val cadence = buildString {
            val n = t.recInterval.coerceAtLeast(1)
            val unit = t.recFreq?.name?.lowercase()?.removeSuffix("ly") ?: "period"
            // DAILY -> "dai", so special-case the common ones for natural wording.
            val word = when (t.recFreq?.name) {
                "DAILY" -> "day"
                "WEEKLY" -> "week"
                "MONTHLY" -> "month"
                "YEARLY" -> "year"
                else -> unit
            }
            append(if (n == 1) "every $word" else "every $n ${word}s")
        }
        val days = t.recDaysOfWeek?.takeIf { it.isNotBlank() }?.let { " on $it" } ?: ""
        val times = t.recTimesOfDay?.takeIf { it.isNotBlank() }?.let { " · ${it.replace(",", ", ")}" } ?: ""
        val until = t.recEndDate?.takeIf { it.isNotBlank() }?.let { " · until $it" } ?: ""
        return "$cadence$days$times$until"
    }

    private val SKIP_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    /** "skips Thu 8 Oct, Fri 9 Oct 20:00 +3 more" — the cancelled days still ahead, so a card shows them. */
    fun skipsText(t: TaskEntity, today: LocalDate? = null): String? {
        val set = SkipSet.parse(t.skipDates)
        val entries = set.upcoming(today ?: LocalDate.now())
        if (entries.isEmpty()) return null
        val shown = entries.take(MAX_SKIPS_SHOWN).joinToString(", ") { e ->
            when (e) {
                is SkipSet.Entry.Day -> e.date.format(SKIP_DAY)
                is SkipSet.Entry.Time -> e.at.format(SKIP_DAY) + " " + e.at.toLocalTime()
            }
        }
        val more = entries.size - MAX_SKIPS_SHOWN
        return "skips $shown" + if (more > 0) " +$more more" else ""
    }

    private const val MAX_SKIPS_SHOWN = 4

    private fun consumable(t: TaskEntity): String {
        val stock = t.stockQty?.let { "${trimNum(it)} in stock" }
        val dose = t.dosePerIntake?.let { "${trimNum(it)}/intake" }
        val lead = t.restockLeadDays?.let { "warn ${it}d before" }
        return listOfNotNull(stock, dose, lead).joinToString(", ").ifBlank { "stock tracked" }
    }

    private fun dateTime(date: String?, time: String?): String? =
        date?.let { it + timeSuffix(time) } ?: time?.let { "at $it" }

    private fun timeSuffix(time: String?): String = time?.let { " at $it" } ?: ""
    private fun notBeforeSuffix(nb: String?): String = nb?.let { " (not before $it)" } ?: ""

    /** Drop a trailing ".0" so "30.0" reads as "30" but "2.5" stays "2.5". */
    private fun trimNum(v: Double): String =
        if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()
}
