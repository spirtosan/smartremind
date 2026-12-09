package com.smartremind.system

import com.smartremind.data.entity.TaskEntity
import com.smartremind.engine.FireInstantEngine.GlobalFire

/** Posts one actionable (Done/Snooze/+Skip) notification per due occurrence. Implemented in full in M3 STEP 6. */
fun interface OccurrenceNotifier {
    suspend fun postOccurrenceNotification(task: TaskEntity, fire: GlobalFire)
}
