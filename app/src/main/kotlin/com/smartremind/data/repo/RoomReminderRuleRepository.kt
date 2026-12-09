package com.smartremind.data.repo

import com.smartremind.data.dao.ReminderRuleDao
import com.smartremind.data.entity.ReminderRuleEntity
import java.util.UUID

internal class RoomReminderRuleRepository(
    private val reminderRuleDao: ReminderRuleDao,
    private val scheduleChangeNotifier: ScheduleChangeNotifier = ScheduleChangeNotifier.NONE
) : ReminderRuleRepository {

    override suspend fun getForTask(taskId: String): List<ReminderRuleEntity> = reminderRuleDao.getForTask(taskId)

    override suspend fun setForTask(taskId: String, offsetIsos: List<String>) {
        reminderRuleDao.deleteForTask(taskId)
        offsetIsos.forEach { offset ->
            reminderRuleDao.upsert(ReminderRuleEntity(id = UUID.randomUUID().toString(), taskId = taskId, offsetIso = offset))
        }
        scheduleChangeNotifier.onScheduleChanged()
    }
}
