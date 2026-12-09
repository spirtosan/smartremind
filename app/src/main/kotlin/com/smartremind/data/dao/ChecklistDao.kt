package com.smartremind.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.smartremind.data.entity.ChecklistEntity
import com.smartremind.data.entity.ChecklistItemEntity
import kotlinx.coroutines.flow.Flow

/**
 * Deliberately tiny: every mutation is read-modify-upsert in [com.smartremind.data.repo.RoomChecklistRepository],
 * so the logic lives in plain Kotlin that the JVM tests exercise against a fake of this interface.
 */
@Dao
internal interface ChecklistDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertList(list: ChecklistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItems(items: List<ChecklistItemEntity>)

    @Query("SELECT * FROM checklists WHERE id = :id")
    suspend fun getList(id: String): ChecklistEntity?

    @Query("SELECT * FROM checklists WHERE deleted_at IS NULL")
    fun observeLiveLists(): Flow<List<ChecklistEntity>>

    @Query("SELECT * FROM checklists WHERE deleted_at IS NULL")
    suspend fun getLiveLists(): List<ChecklistEntity>

    @Query("SELECT * FROM checklist_items WHERE deleted_at IS NULL")
    fun observeLiveItems(): Flow<List<ChecklistItemEntity>>

    /** Every row of one list, soft-deleted included (the repository filters). */
    @Query("SELECT * FROM checklist_items WHERE list_id = :listId")
    suspend fun getItems(listId: String): List<ChecklistItemEntity>

    /** Export: every row including soft-deleted (full fidelity, like tasks). */
    @Query("SELECT * FROM checklists")
    suspend fun getAllListsForExport(): List<ChecklistEntity>

    @Query("SELECT * FROM checklist_items")
    suspend fun getAllItemsForExport(): List<ChecklistItemEntity>

    /** Import (D-31 replace-all). */
    @Query("DELETE FROM checklist_items")
    suspend fun deleteAllItems()

    @Query("DELETE FROM checklists")
    suspend fun deleteAllLists()
}
