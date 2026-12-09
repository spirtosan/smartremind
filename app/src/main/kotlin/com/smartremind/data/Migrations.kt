package com.smartremind.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * D-42: first real (non-destructive) Room migration — both phones carry live data, so a
 * destructive fallback is no longer acceptable, now or ever again. Purely additive: one nullable-
 * free column with a SQL DEFAULT matching TaskEntity.alarmMode's @ColumnInfo(defaultValue = "0"),
 * so Room's schema validation agrees with what this migration actually creates.
 */
val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE tasks ADD COLUMN alarm_mode INTEGER NOT NULL DEFAULT 0")
    }
}

/**
 * Lists feature (doc 03): two brand-new tables, nothing existing is touched — purely additive, so
 * live data on both phones survives. The SQL mirrors what Room generates for [com.smartremind.data.entity.ChecklistEntity]
 * and [com.smartremind.data.entity.ChecklistItemEntity] (no defaults, no foreign keys), so schema
 * validation agrees with what this migration creates.
 */
val MIGRATION_3_4: Migration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `checklists` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `task_id` TEXT, " +
                "`created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`))"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_checklists_task_id` ON `checklists` (`task_id`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `checklist_items` (`id` TEXT NOT NULL, `list_id` TEXT NOT NULL, `text` TEXT NOT NULL, " +
                "`done` INTEGER NOT NULL, `done_at` INTEGER, `sort_order` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, " +
                "`updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`))"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_checklist_items_list_id` ON `checklist_items` (`list_id`)")
    }
}

/**
 * Skip dates (2026-10-07): one nullable TEXT column on tasks — the cancelled days / single
 * occurrences of a repeating reminder. Purely additive (no default needed: NULL = nothing skipped),
 * matching TaskEntity.skipDates, so live data on both phones survives.
 */
val MIGRATION_4_5: Migration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE tasks ADD COLUMN skip_dates TEXT")
    }
}
