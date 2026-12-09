package com.smartremind.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One line of a [ChecklistEntity]. Items are soft-deleted too, so any removal (by hand or by the
 * assistant) can be undone by writing the old row back. [sortOrder] is the order items were added;
 * the UI shows open items first, then checked ones.
 */
@Entity(
    tableName = "checklist_items",
    indices = [Index(value = ["list_id"])]
)
data class ChecklistItemEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "list_id") val listId: String,
    val text: String,
    val done: Boolean,
    @ColumnInfo(name = "done_at") val doneAt: Long?,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long?
)
