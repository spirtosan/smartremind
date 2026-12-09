package com.smartremind.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.smartremind.data.entity.TaskEntity
import com.smartremind.engine.TaskStatus
import com.smartremind.engine.TaskType
import kotlinx.coroutines.flow.Flow

@Dao
internal interface TaskDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: TaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(tasks: List<TaskEntity>)

    @Update
    suspend fun update(task: TaskEntity)

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun getById(id: String): TaskEntity?

    @Query("SELECT * FROM tasks WHERE deleted_at IS NULL AND status != :excludedStatus")
    fun observeActive(excludedStatus: TaskStatus = TaskStatus.ARCHIVED): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE type = :type AND deleted_at IS NULL")
    fun observeByType(type: TaskType): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE deleted_at IS NULL AND next_fire_at IS NOT NULL ORDER BY next_fire_at ASC")
    fun observeScheduled(): Flow<List<TaskEntity>>

    /** Completed screen: one-shot tasks that were marked Done (status DONE), newest first. */
    @Query("SELECT * FROM tasks WHERE deleted_at IS NULL AND status = :status ORDER BY updated_at DESC")
    fun observeByStatus(status: TaskStatus): Flow<List<TaskEntity>>

    /** Completed screen "Clear all": soft-delete every task in the given status in one statement. */
    @Query("UPDATE tasks SET deleted_at = :now, updated_at = :now, dirty = 1 WHERE deleted_at IS NULL AND status = :status")
    suspend fun softDeleteByStatus(status: TaskStatus, now: Long)

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun hardDelete(id: String)

    /** M5 export: every row including soft-deleted (DATA_MODEL.md "full-fidelity, includes soft-deleted rows"). */
    @Query("SELECT * FROM tasks")
    suspend fun getAllForExport(): List<TaskEntity>

    /** M5 import (D-31 replace-all). */
    @Query("DELETE FROM tasks")
    suspend fun deleteAll()
}
