package com.smartremind.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.smartremind.data.converter.EnumConverters
import com.smartremind.data.dao.ChecklistDao
import com.smartremind.data.dao.CompletionLogDao
import com.smartremind.data.dao.MeterReadingDao
import com.smartremind.data.dao.ReminderRuleDao
import com.smartremind.data.dao.TagDao
import com.smartremind.data.dao.TaskDao
import com.smartremind.data.dao.TaskTagDao
import com.smartremind.data.entity.ChecklistEntity
import com.smartremind.data.entity.ChecklistItemEntity
import com.smartremind.data.entity.CompletionLogEntity
import com.smartremind.data.entity.MeterReadingEntity
import com.smartremind.data.entity.ReminderRuleEntity
import com.smartremind.data.entity.TagEntity
import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.entity.TaskTagEntity

@Database(
    entities = [
        TaskEntity::class,
        ReminderRuleEntity::class,
        TagEntity::class,
        TaskTagEntity::class,
        CompletionLogEntity::class,
        MeterReadingEntity::class,
        ChecklistEntity::class,
        ChecklistItemEntity::class
    ],
    version = 5,
    exportSchema = true
)
@TypeConverters(EnumConverters::class)
abstract class AppDatabase : RoomDatabase() {
    internal abstract fun taskDao(): TaskDao
    internal abstract fun reminderRuleDao(): ReminderRuleDao
    internal abstract fun tagDao(): TagDao
    internal abstract fun taskTagDao(): TaskTagDao
    internal abstract fun completionLogDao(): CompletionLogDao
    internal abstract fun meterReadingDao(): MeterReadingDao
    internal abstract fun checklistDao(): ChecklistDao

    companion object {
        const val DATABASE_NAME = "smartremind.db"
    }
}
