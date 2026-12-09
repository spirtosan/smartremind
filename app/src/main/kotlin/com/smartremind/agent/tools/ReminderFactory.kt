package com.smartremind.agent.tools

import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.toCsv
import com.smartremind.engine.RecurrenceAnchor
import com.smartremind.engine.RecurrenceFrequency
import com.smartremind.engine.TaskStatus
import com.smartremind.engine.TaskType
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/**
 * Pure builder that turns the model's structured request into a [TaskEntity] — the error-prone
 * mapping the tool layer would otherwise inline. Android- and Room-free, so it is fully unit-tested.
 *
 * It fills only the schedule *fields*; it never computes a fire instant — `next_fire_at` is left
 * null and the engine's RecomputeAndRearm fills it after the repository write (doc 02 invariant:
 * the LLM interprets intent, the engine owns time).
 */
object ReminderFactory {

    /** The typed, already-parsed request. The JSON→this mapping lives in the tool (uses org.json). */
    data class NewReminder(
        val type: TaskType,
        val title: String,
        val notes: String? = null,
        val impact: Int = 1,
        val urgency: Int = 1,
        val estimatedCost: Double? = null,
        val dueLocalDate: LocalDate? = null,
        val dueLocalTime: LocalTime? = null,
        val notBefore: LocalDate? = null,
        val recFreq: RecurrenceFrequency? = null,
        val recInterval: Int = 1,
        val recAnchor: RecurrenceAnchor? = null,
        val recDaysOfWeek: Set<DayOfWeek> = emptySet(),
        val recDayOfMonth: Int? = null,
        val recTimesOfDay: List<LocalTime> = emptyList(),
        val recEndDate: LocalDate? = null,
        val nagIntervalHours: Double? = null,
        val stockQty: Double? = null,
        val dosePerIntake: Double? = null,
        val restockLeadDays: Int? = null,
        val meterName: String? = null,
        val meterInterval: Double? = null,
        val windowHint: String? = null,
        val alarmMode: Boolean = false,
    )

    /**
     * @param id a fresh UUID string (injected so the result is deterministic in tests).
     * @param now epoch millis for created/updated.
     * @param today the local date used to anchor a CONSUMABLE's stock (D-19: stock_recorded_at is
     *   set at creation and every stock change, never created_at or now-as-instant).
     */
    fun build(r: NewReminder, id: String, now: Long, today: LocalDate): TaskEntity {
        // SOMEDAY has no alarms by design (brain.md convention); force alarm mode off for it.
        val alarm = r.alarmMode && r.type != TaskType.SOMEDAY
        // A CONSUMABLE's run-out is anchored to when its stock was last known true.
        val stockRecordedAt = if (r.type == TaskType.CONSUMABLE && r.stockQty != null) today.toString() else null
        return TaskEntity(
            id = id,
            title = r.title,
            notes = r.notes,
            type = r.type,
            status = TaskStatus.ACTIVE,
            impact = r.impact.coerceIn(0, 3),
            urgency = r.urgency.coerceIn(0, 3),
            estimatedCost = r.estimatedCost,
            dueLocalDate = r.dueLocalDate?.toString(),
            dueLocalTime = r.dueLocalTime?.toString(),
            notBefore = r.notBefore?.toString(),
            recFreq = r.recFreq,
            recInterval = if (r.recInterval >= 1) r.recInterval else 1,
            recAnchor = r.recAnchor,
            recDaysOfWeek = r.recDaysOfWeek.toCsv(),
            recDayOfMonth = r.recDayOfMonth,
            recTimesOfDay = r.recTimesOfDay.toCsv(),
            recEndDate = r.recEndDate?.toString(),
            nagIntervalHours = r.nagIntervalHours,
            stockQty = r.stockQty,
            dosePerIntake = r.dosePerIntake,
            restockLeadDays = r.restockLeadDays,
            stockRecordedAt = stockRecordedAt,
            meterName = r.meterName,
            meterInterval = r.meterInterval,
            lastDoneMeter = null,
            windowHint = r.windowHint,
            alarmMode = alarm,
            snoozedUntil = null,
            nextFireAt = null, // the engine computes this after the write — never the model
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
            dirty = 1,
        )
    }
}
