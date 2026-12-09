package com.smartremind.data.repo

import androidx.room.withTransaction
import com.smartremind.data.AppDatabase
import com.smartremind.data.dao.CompletionLogDao
import com.smartremind.data.dao.TaskDao
import com.smartremind.data.entity.CompletionLogEntity
import com.smartremind.data.entity.TaskEntity
import com.smartremind.engine.CompletionAction
import com.smartremind.engine.OccurrenceLocalFormat
import com.smartremind.engine.TaskStatus
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal class RoomCompletionRepository(
    private val database: AppDatabase,
    private val completionLogDao: CompletionLogDao,
    private val taskDao: TaskDao,
    private val scheduleChangeNotifier: ScheduleChangeNotifier = ScheduleChangeNotifier.NONE
) : CompletionRepository {

    override suspend fun recordCompletion(entry: CompletionLogEntity, now: Long) {
        val meterValue = entry.meterValue
        if (meterValue == null) {
            completionLogDao.insert(entry)
        } else {
            database.withTransaction {
                completionLogDao.insert(entry)
                val task = taskDao.getById(entry.taskId) ?: return@withTransaction
                taskDao.update(task.copy(lastDoneMeter = meterValue, updatedAt = now, dirty = 1))
            }
        }
        scheduleChangeNotifier.onScheduleChanged()
    }

    override fun observeForTask(taskId: String): Flow<List<CompletionLogEntity>> = completionLogDao.observeForTask(taskId)

    override suspend fun getLastByAction(taskId: String, action: CompletionAction): CompletionLogEntity? =
        completionLogDao.getLastByAction(taskId, action)

    override suspend fun completeTask(task: TaskEntity, action: CompletionAction, now: Long, zone: ZoneId): String {
        val nowZdt = Instant.ofEpochMilli(now).atZone(zone)
        val occurrenceInstant = task.nextFireAt?.let { Instant.ofEpochMilli(it).atZone(zone) } ?: nowZdt
        val occurrenceLocal = OccurrenceLocalFormat.format(occurrenceInstant)
        val completionId = UUID.randomUUID().toString()
        database.withTransaction {
            completionLogDao.insert(
                CompletionLogEntity(
                    id = completionId,
                    taskId = task.id,
                    occurrenceLocal = occurrenceLocal,
                    action = action,
                    completedAt = now,
                    meterValue = null,
                    note = null
                )
            )
            val updated = if (task.type !in RECURRING_TYPES) {
                task.copy(status = TaskStatus.DONE, nextFireAt = null, snoozedUntil = null, updatedAt = now, dirty = 1)
            } else {
                val lastDoneAt = if (action == CompletionAction.DONE) {
                    nowZdt
                } else {
                    completionLogDao.getLastByAction(task.id, CompletionAction.DONE)?.completedAt
                        ?.let { Instant.ofEpochMilli(it).atZone(zone) }
                }
                // Acting on an occurrence that is still AHEAD (skip tomorrow's lesson, tick off tonight's
                // pill early): the engine computes from `now`, so without a record it would land on that
                // very occurrence again. Cancel it in the task's SkipSet so the schedule moves past it.
                val acted = task.withOccurrenceCancelledIfAhead(occurrenceInstant, nowZdt, action)
                val nextFireAt = NextFireAtCalculator.compute(acted, zone, nowZdt, lastDoneAt)
                acted.copy(nextFireAt = nextFireAt, snoozedUntil = null, updatedAt = now, dirty = 1)
            }
            taskDao.update(updated)
        }
        scheduleChangeNotifier.onScheduleChanged()
        return completionId
    }

    override suspend fun undoCompletion(completionId: String, before: TaskEntity, now: Long) {
        database.withTransaction {
            completionLogDao.deleteById(completionId)
            taskDao.update(before.copy(updatedAt = now, dirty = 1))
        }
        scheduleChangeNotifier.onScheduleChanged()
    }
}
