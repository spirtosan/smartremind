package com.smartremind

import android.app.Application
import android.util.Log
import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.AutoBackupScheduling
import com.smartremind.data.repo.NextFireAtCalculator
import com.smartremind.data.repo.toCsv
import com.smartremind.di.AppContainer
import com.smartremind.engine.RecurrenceAnchor
import com.smartremind.engine.RecurrenceFrequency
import com.smartremind.engine.TaskStatus
import com.smartremind.engine.TaskType
import com.smartremind.system.BackupWorker
import com.smartremind.system.HousekeepingWorker
import com.smartremind.system.NotificationChannels
import com.smartremind.ui.theme.ThemeModeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

class SmartRemindApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ThemeModeStore(this).apply()
        NotificationChannels.ensureCreated(this)
        HousekeepingWorker.schedule(this)
        CoroutineScope(Dispatchers.Default).launch {
            try {
                seedWeeklyReviewTaskIfNeeded()
            } catch (e: Exception) {
                Log.e("SmartRemindApplication", "Weekly review seeding failed", e)
            }
        }
        CoroutineScope(Dispatchers.Default).launch {
            try {
                reconcileAutoBackupScheduling()
            } catch (e: Exception) {
                Log.e("SmartRemindApplication", "Auto-backup scheduling reconciliation failed", e)
            }
        }
        CoroutineScope(Dispatchers.Default).launch {
            try {
                container.settingsRepository.migrateEventDefaultOffsetsIfNeeded()
            } catch (e: Exception) {
                Log.e("SmartRemindApplication", "D-43 EVENT default offsets migration failed", e)
            }
        }
    }

    /**
     * D-32: re-derives whether [BackupWorker] should be enqueued from current settings on every
     * launch, not just on a settings write — covers app updates / WorkManager state loss between
     * versions. Idempotent either way (enqueueUniquePeriodicWork/cancelUniqueWork are no-ops if
     * already in the desired state).
     */
    private suspend fun reconcileAutoBackupScheduling() {
        val settings = container.backupSettingsRepository.settings.first()
        if (AutoBackupScheduling.shouldBeEnqueued(settings.autoBackupEnabled, settings.folderUri)) {
            BackupWorker.enqueue(this)
        } else {
            BackupWorker.cancel(this)
        }
    }

    /**
     * D-28: seeds the "Weekly review" reminder (RECURRING CALENDAR, weekly, Sunday 18:00) once, on
     * first run after this version. Idempotent via the stored seeded-task-id flag; the user may
     * freely delete or edit the resulting task afterward without it ever being reseeded. Must never
     * crash startup — the launch site above catches and logs failures, and markSeeded only runs
     * after a successful write so a failed attempt is retried on next launch.
     */
    private suspend fun seedWeeklyReviewTaskIfNeeded() {
        if (container.weeklyReviewSeedRepository.isSeeded()) return
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val entity = TaskEntity(
            id = id,
            title = getString(R.string.weekly_review_task_title),
            notes = null,
            type = TaskType.RECURRING,
            status = TaskStatus.ACTIVE,
            impact = 1,
            urgency = 1,
            estimatedCost = null,
            dueLocalDate = null,
            dueLocalTime = null,
            notBefore = null,
            recFreq = RecurrenceFrequency.WEEKLY,
            recInterval = 1,
            recAnchor = RecurrenceAnchor.CALENDAR,
            recDaysOfWeek = setOf(DayOfWeek.SUNDAY).toCsv(),
            recDayOfMonth = null,
            recTimesOfDay = listOf(LocalTime.of(18, 0)).toCsv(),
            recEndDate = null,
            nagIntervalHours = null,
            stockQty = null,
            dosePerIntake = null,
            restockLeadDays = null,
            stockRecordedAt = null,
            meterName = null,
            meterInterval = null,
            lastDoneMeter = null,
            windowHint = null,
            snoozedUntil = null,
            nextFireAt = null,
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
            dirty = 1
        )
        val nowZdt = Instant.ofEpochMilli(now).atZone(zone)
        val withNextFire = entity.copy(nextFireAt = NextFireAtCalculator.compute(entity, zone, nowZdt, lastDoneAt = null))
        container.taskRepository.upsert(withNextFire, now)
        container.weeklyReviewSeedRepository.markSeeded(id)
    }
}
