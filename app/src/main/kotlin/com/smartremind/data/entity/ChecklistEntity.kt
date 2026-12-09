package com.smartremind.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A checklist (shopping list, packing list, …) — Lists feature, doc 03. Optionally linked to ONE
 * reminder via [taskId] (e.g. "Pack by Friday 18:00" carries the packing list). Soft-deleted like
 * tasks ([deletedAt]), so a deleted list stays in the database and in the export.
 *
 * Deliberately no foreign key to tasks: a task is soft-deleted, never removed, and REPLACE-upserts of
 * a parent row with ON DELETE CASCADE would wipe children — so both list tables stand alone.
 */
@Entity(
    tableName = "checklists",
    indices = [Index(value = ["task_id"])]
)
data class ChecklistEntity(
    @PrimaryKey
    val id: String,
    val title: String,
    @ColumnInfo(name = "task_id") val taskId: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long?
)
