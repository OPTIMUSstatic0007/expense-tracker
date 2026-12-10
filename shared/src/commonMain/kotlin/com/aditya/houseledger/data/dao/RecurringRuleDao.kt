package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.RecurringRuleEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RecurringRuleDao {
    @Insert suspend fun insert(row: RecurringRuleEntity)
    @Upsert suspend fun upsert(row: RecurringRuleEntity)
    @Query("SELECT * FROM recurring_rules WHERE id = :id") suspend fun getById(id: String): RecurringRuleEntity?
    @Query("SELECT * FROM recurring_rules") fun observeAll(): Flow<List<RecurringRuleEntity>>
    @Query("SELECT * FROM recurring_rules") suspend fun getAll(): List<RecurringRuleEntity>

    @Query("SELECT * FROM recurring_rules WHERE dirty = 1") suspend fun getDirty(): List<RecurringRuleEntity>
    @Query("SELECT COUNT(*) FROM recurring_rules WHERE dirty = 1") fun observeDirtyCount(): Flow<Int>

    /** Clears dirty only if the row is still the version that was pushed; returns 0 when it was edited meanwhile. */
    @Query("UPDATE recurring_rules SET dirty = 0, serverUpdatedAt = :serverUpdatedAt WHERE id = :id AND editedAt = :editedAt")
    suspend fun markClean(id: String, editedAt: Long, serverUpdatedAt: Long): Int
}
