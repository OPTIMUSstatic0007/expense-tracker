package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.SyncFailureEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncFailureDao {
    @Insert suspend fun insert(row: SyncFailureEntity)
    @Upsert suspend fun upsert(row: SyncFailureEntity)
    @Query("SELECT * FROM sync_failures WHERE tableName = :tableName AND rowId = :rowId") suspend fun getById(tableName: String, rowId: String): SyncFailureEntity?
    @Query("SELECT * FROM sync_failures") fun observeAll(): Flow<List<SyncFailureEntity>>
    @Query("SELECT * FROM sync_failures") suspend fun getAll(): List<SyncFailureEntity>
    @Query("SELECT COUNT(*) FROM sync_failures") fun observeCount(): Flow<Int>
    @Query("DELETE FROM sync_failures WHERE tableName = :tableName AND rowId = :rowId") suspend fun delete(tableName: String, rowId: String)
    @Query("SELECT * FROM sync_failures WHERE nextAttemptAt <= :now") suspend fun dueBefore(now: Long): List<SyncFailureEntity>
    @Query("SELECT MIN(nextAttemptAt) FROM sync_failures") suspend fun earliestNextAttempt(): Long?
}
