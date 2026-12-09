package com.smartremind.data.repo

import com.smartremind.data.entity.TaskEntity
import com.smartremind.engine.FireInstantEngine
import com.smartremind.engine.SkipSet
import com.smartremind.engine.TaskFireInput
import com.smartremind.engine.TaskSchedule
import com.smartremind.engine.TaskType
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Types whose Task stays ACTIVE and gets a recomputed next_fire_at after Done/Skip (DATA_MODEL.md "status"). */
val RECURRING_TYPES: Set<TaskType> = setOf(
    TaskType.ANNIVERSARY, TaskType.WINDOW, TaskType.NAG, TaskType.RECURRING, TaskType.CONSUMABLE
)

private val DAY_ABBREVIATIONS = mapOf(
    DayOfWeek.MONDAY to "MO",
    DayOfWeek.TUESDAY to "TU",
    DayOfWeek.WEDNESDAY to "WE",
    DayOfWeek.THURSDAY to "TH",
    DayOfWeek.FRIDAY to "FR",
    DayOfWeek.SATURDAY to "SA",
    DayOfWeek.SUNDAY to "SU"
)
private val ABBREVIATION_TO_DAY = DAY_ABBREVIATIONS.entries.associate { (day, abbr) -> abbr to day }

fun Set<DayOfWeek>.toCsv(): String? = takeIf { it.isNotEmpty() }?.joinToString(",") { DAY_ABBREVIATIONS.getValue(it) }

fun String?.parseDaysOfWeekCsv(): Set<DayOfWeek> =
    this?.split(",")?.filter { it.isNotBlank() }?.mapNotNull { ABBREVIATION_TO_DAY[it.trim()] }?.toSet() ?: emptySet()

fun List<LocalTime>.toCsv(): String? = takeIf { it.isNotEmpty() }?.joinToString(",") { it.toString() }

fun String?.parseTimesOfDayCsv(): List<LocalTime> =
    this?.split(",")?.filter { it.isNotBlank() }?.map { LocalTime.parse(it.trim()) } ?: emptyList()

/** Bridges the Room entity to the engine's pure-Kotlin scheduling type (engine has no Android/Room imports). */
fun TaskEntity.toSchedule(): TaskSchedule = TaskSchedule(
    type = type,
    dueLocalDate = dueLocalDate?.let(LocalDate::parse),
    dueLocalTime = dueLocalTime?.let(LocalTime::parse),
    notBefore = notBefore?.let(LocalDate::parse),
    recFreq = recFreq,
    recInterval = recInterval,
    recAnchor = recAnchor,
    recDaysOfWeek = recDaysOfWeek.parseDaysOfWeekCsv(),
    recDayOfMonth = recDayOfMonth,
    recTimesOfDay = recTimesOfDay.parseTimesOfDayCsv(),
    recEndDate = recEndDate?.let(LocalDate::parse),
    nagIntervalHours = nagIntervalHours,
    stockQty = stockQty,
    dosePerIntake = dosePerIntake,
    restockLeadDays = restockLeadDays,
    stockRecordedAt = stockRecordedAt?.let(LocalDate::parse),
    meterInterval = meterInterval,
    lastDoneMeter = lastDoneMeter,
    skips = SkipSet.parse(skipDates)
)

/** Bridges the Room entity to the engine's Room/Android-free FireInstantEngine input (M3 scheduling). */
fun TaskEntity.toFireInput(zone: ZoneId, reminderOffsets: List<String>, lastDoneAt: ZonedDateTime?): TaskFireInput =
    TaskFireInput(
        taskId = id,
        schedule = toSchedule(),
        createdAt = Instant.ofEpochMilli(createdAt).atZone(zone),
        lastDoneAt = lastDoneAt,
        snoozedUntil = snoozedUntil?.let { Instant.ofEpochMilli(it).atZone(zone) },
        reminderOffsets = if (type in FireInstantEngine.LEAD_REMINDER_TYPES) reminderOffsets else emptyList(),
        alarmMode = alarmMode
    )

/**
 * Done/Skip on a repeating task whose [occurrence] is still in the future (after [now]): record that
 * exact occurrence as cancelled so the schedule really advances past it — otherwise the next
 * recompute (which works from "now") would bring it straight back (2026-10-07: "skip tomorrow" said
 * done but the lesson still rang). COMPLETION-anchor + DONE is excluded: a DONE re-anchors that
 * schedule by itself. Entries older than [SKIP_RETENTION_DAYS] are pruned on the way.
 */
fun TaskEntity.withOccurrenceCancelledIfAhead(
    occurrence: ZonedDateTime,
    now: ZonedDateTime,
    action: com.smartremind.engine.CompletionAction
): TaskEntity {
    if (!occurrence.isAfter(now)) return this
    if (recAnchor == com.smartremind.engine.RecurrenceAnchor.COMPLETION && action == com.smartremind.engine.CompletionAction.DONE) return this
    val skips = SkipSet.parse(skipDates)
        .prunedBefore(now.toLocalDate().minusDays(SKIP_RETENTION_DAYS))
        .plus(SkipSet.Entry.Time(occurrence.toLocalDateTime().withSecond(0).withNano(0)))
    return copy(skipDates = skips.toCsv())
}

/** Past skip entries are kept this long (history for the detail screen), then pruned. */
const val SKIP_RETENTION_DAYS: Long = 30
