package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.BudgetEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BudgetDao {
    @Insert suspend fun insert(row: BudgetEntity)
    @Upsert suspend fun upsert(row: BudgetEntity)
    @Query("SELECT * FROM budgets WHERE id = :id") suspend fun getById(id: String): BudgetEntity?
    @Query("SELECT * FROM budgets") fun observeAll(): Flow<List<BudgetEntity>>
    @Query("SELECT * FROM budgets") suspend fun getAll(): List<BudgetEntity>

    @Query("SELECT * FROM budgets WHERE dirty = 1") suspend fun getDirty(): List<BudgetEntity>
    @Query("SELECT COUNT(*) FROM budgets WHERE dirty = 1") fun observeDirtyCount(): Flow<Int>

    /** Clears dirty only if the row is still the version that was pushed; returns 0 when it was edited meanwhile. */
    @Query("UPDATE budgets SET dirty = 0, serverUpdatedAt = :serverUpdatedAt WHERE id = :id AND editedAt = :editedAt")
    suspend fun markClean(id: String, editedAt: Long, serverUpdatedAt: Long): Int
}
