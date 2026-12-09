package com.smartremind.system

import com.smartremind.data.entity.CompletionLogEntity
import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.CompletionRepository
import com.smartremind.data.repo.DeliveryWatermarkRepository
import com.smartremind.data.repo.NextFireAtCalculator
import com.smartremind.data.repo.ReminderRuleRepository
import com.smartremind.data.repo.SettingsRepository
import com.smartremind.data.repo.TaskRepository
import com.smartremind.data.repo.toFireInput
import com.smartremind.data.repo.toFireSettings
import com.smartremind.data.repo.toSchedule
import com.smartremind.engine.CalendarRecurrenceEngine
import com.smartremind.engine.CompletionAction
import com.smartremind.engine.FireInstantEngine
import com.smartremind.engine.OccurrenceLocalFormat
import com.smartremind.engine.RecurrenceAnchor
import com.smartremind.engine.TaskFireInput
import com.smartremind.engine.TaskStatus
import com.smartremind.engine.TaskType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The single M3 entry point (D-07/D-10/D-23), called from: alarm fire, boot receiver, MainActivity
 * onStart, the housekeeping worker, and after every repository write that can change scheduling.
 *
 * On each run: (1) auto-skips missed CALENDAR-grid occurrences and recomputes every active task's
 * next_fire_at cache, (2) checks the delivered watermark for anything missed while the device was
 * asleep/off and posts a loud overdue summary if so (then advances the watermark), (3) re-arms the
 * single next AlarmManager alarm (or cancels it if nothing is scheduled).
 */
class RecomputeAndRearm(
    private val taskRepository: TaskRepository,
    private val completionRepository: CompletionRepository,
    private val reminderRuleRepository: ReminderRuleRepository,
    private val settingsRepository: SettingsRepository,
    private val deliveryWatermarkRepository: DeliveryWatermarkRepository,
    private val alarmArmer: AlarmArmer,
    private val overdueSummaryNotifier: OverdueSummaryNotifier,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val nowProvider: () -> ZonedDateTime = { ZonedDateTime.now(zone) }
) {
    // run() itself writes to taskRepository/completionRepository (recompute/auto-skip), and those
    // repositories call back into run() via ScheduleChangeNotifier — without a guard that would
    // recurse. tryLock (non-blocking, non-reentrant) is that guard, but a failed tryLock must NOT
    // just drop the call: a genuinely concurrent caller (e.g. a task created mid-pass) may have
    // changed state the in-flight pass already read past. Instead it flags [rerunRequested] so the
    // current lock holder loops and does another full pass — with a fresh `now` — once its current
    // one finishes. Nested calls from run()'s own writes flag a rerun too, but that extra pass is a
    // no-op once state has converged (every write below is conditional on something having actually
    // changed), so the loop always terminates.
    private val runLock = Mutex()
    private val rerunRequested = AtomicBoolean(false)

    suspend fun run(now: ZonedDateTime = ZonedDateTime.now(zone)) {
        if (!runLock.tryLock()) {
            rerunRequested.set(true)
            return
        }
        try {
            var passNow = now
            do {
                rerunRequested.set(false)
                runLocked(passNow)
                passNow = nowProvider()
            } while (rerunRequested.get())
        } finally {
            runLock.unlock()
        }
    }

    private suspend fun runLocked(now: ZonedDateTime) {
        val tasks = activeTasks()
        val settings = settingsRepository.settings.first()
        val fireSettings = settings.toFireSettings()

        val inputs = tasks.map { task ->
            autoSkipMissedCalendarOccurrences(task, now)
            val lastDoneAt = lastDoneAtFor(task)
            recomputeNextFireAt(task, lastDoneAt, now)
            task.toFireInput(zone, reminderOffsetsFor(task), lastDoneAt)
        }

        val watermark = Instant.ofEpochMilli(deliveryWatermarkRepository.get()).atZone(zone)
        if (watermark.isBefore(now)) {
            val missed = FireInstantEngine.missedSince(inputs, zone, watermark, now, fireSettings)
            if (missed.isNotEmpty()) {
                overdueSummaryNotifier.postOverdueSummary(missed.size)
            }
            deliveryWatermarkRepository.advanceTo(now.toInstant().toEpochMilli())
        }

        val globalNext = FireInstantEngine.globalNext(inputs, zone, now, fireSettings)
        val mainSlotIsAlarm = globalNext != null && globalNext.second.any { it.isAlarm }
        if (globalNext != null) {
            alarmArmer.arm(globalNext.first.toInstant().toEpochMilli(), settings.exactAlarmsOptIn, mainSlotIsAlarm)
        } else {
            alarmArmer.cancel()
        }

        // Dedicated alarm-clock slot: always hold the next alarm-mode fire so it rings on time even
        // when an earlier (inexact, possibly battery-saver-delayed) notification occupies the main
        // slot. Skipped when the main slot already IS that alarm, to avoid a double delivery.
        val nextAlarm = FireInstantEngine.nextAlarm(inputs, zone, now)
        val alarmAlreadyArmed = mainSlotIsAlarm && nextAlarm != null && globalNext?.first == nextAlarm
        alarmArmer.armAlarmClock(if (alarmAlreadyArmed) null else nextAlarm?.toInstant()?.toEpochMilli())
    }

    /**
     * Read-only pre-step for AlarmReceiver (STEP 4): everything due in (watermark, now], paired with
     * its TaskEntity for notification building. Does NOT touch the watermark or the alarm — callers
     * that post individual notifications for this batch must advance the watermark themselves
     * afterward, then call [run] for the rest (recompute/auto-skip/re-arm). This keeps the normal
     * on-time per-occurrence notifications distinct from the [overdueSummaryNotifier]'s grouped
     * catch-up summary: by the time [run] re-reads the (now just-advanced) watermark, this batch is
     * no longer "missed", so it isn't posted twice.
     */
    suspend fun collectDueSinceWatermark(now: ZonedDateTime = ZonedDateTime.now(zone)): List<Pair<TaskEntity, FireInstantEngine.GlobalFire>> {
        val watermark = Instant.ofEpochMilli(deliveryWatermarkRepository.get()).atZone(zone)
        if (!watermark.isBefore(now)) return emptyList()

        val tasks = activeTasks()
        val fireSettings = settingsRepository.settings.first().toFireSettings()
        val inputs = tasks.map { buildFireInput(it) }
        val missed = FireInstantEngine.missedSince(inputs, zone, watermark, now, fireSettings)

        val tasksById = tasks.associateBy { it.id }
        return missed.mapNotNull { fire -> tasksById[fire.taskId]?.let { it to fire } }
    }

    // Only ever-active (not yet completed, not archived, not soft-deleted) tasks participate in
    // scheduling; observeActive()'s default excludes ARCHIVED only, so DONE one-shots must be
    // filtered out here too.
    private suspend fun activeTasks(): List<TaskEntity> =
        taskRepository.observeActive().first().filter { it.status == TaskStatus.ACTIVE }

    private suspend fun buildFireInput(task: TaskEntity): TaskFireInput {
        val lastDoneAt = lastDoneAtFor(task)
        return task.toFireInput(zone, reminderOffsetsFor(task), lastDoneAt)
    }

    private suspend fun lastDoneAtFor(task: TaskEntity): ZonedDateTime? =
        if (task.recAnchor == RecurrenceAnchor.COMPLETION) {
            completionRepository.getLastByAction(task.id, CompletionAction.DONE)?.completedAt
                ?.let { Instant.ofEpochMilli(it).atZone(zone) }
        } else {
            null
        }

    private suspend fun reminderOffsetsFor(task: TaskEntity): List<String> =
        if (task.type in FireInstantEngine.LEAD_REMINDER_TYPES) {
            reminderRuleRepository.getForTask(task.id).map { it.offsetIso }
        } else {
            emptyList()
        }

    private suspend fun recomputeNextFireAt(task: TaskEntity, lastDoneAt: ZonedDateTime?, now: ZonedDateTime) {
        val newValue = if (task.type == TaskType.SOMEDAY) null else NextFireAtCalculator.compute(task, zone, now, lastDoneAt)
        if (newValue != task.nextFireAt) {
            taskRepository.update(task.copy(nextFireAt = newValue))
        }
    }

    /**
     * DATA_MODEL.md "Recurrence semantics": CALENDAR-anchor occurrences don't pile up — only WINDOW
     * (always CALENDAR-grid) and RECURRING(CALENDAR) tasks are affected; COMPLETION-anchor recurrence
     * has no independent grid to miss. Uses the task's *stale* (pre-recompute) next_fire_at as the
     * "since" boundary, so this must run before [recomputeNextFireAt] overwrites it.
     */
    private suspend fun autoSkipMissedCalendarOccurrences(task: TaskEntity, now: ZonedDateTime) {
        val isCalendarGrid = task.type == TaskType.WINDOW ||
            (task.type == TaskType.RECURRING && task.recAnchor == RecurrenceAnchor.CALENDAR)
        if (!isCalendarGrid) return

        val schedule = task.toSchedule()
        val freq = schedule.recFreq ?: return
        val since = task.nextFireAt?.let { Instant.ofEpochMilli(it).atZone(zone) } ?: return
        if (!since.isBefore(now)) return

        val occurrences = CalendarRecurrenceEngine.occurrencesBetween(
            freq = freq,
            interval = schedule.recInterval,
            daysOfWeek = schedule.recDaysOfWeek,
            dayOfMonth = schedule.recDayOfMonth,
            timesOfDay = schedule.recTimesOfDay,
            endDate = schedule.recEndDate,
            anchorDate = schedule.dueLocalDate ?: Instant.ofEpochMilli(task.createdAt).atZone(zone).toLocalDate(),
            zone = zone,
            since = since,
            now = now,
            skips = schedule.skips
        )
        val resolution = CalendarRecurrenceEngine.resolveMissed(occurrences)
        for (occurrence in resolution.toAutoSkip) {
            completionRepository.recordCompletion(
                CompletionLogEntity(
                    id = UUID.randomUUID().toString(),
                    taskId = task.id,
                    occurrenceLocal = OccurrenceLocalFormat.format(occurrence),
                    action = CompletionAction.SKIPPED,
                    completedAt = now.toInstant().toEpochMilli(),
                    meterValue = null,
                    note = null
                )
            )
        }
    }
}
