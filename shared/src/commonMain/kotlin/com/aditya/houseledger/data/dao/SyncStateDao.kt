package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.SyncStateEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncStateDao {
    @Insert suspend fun insert(row: SyncStateEntity)
    @Upsert suspend fun upsert(row: SyncStateEntity)
    @Query("SELECT * FROM sync_state WHERE key = :key") suspend fun getByKey(key: String): SyncStateEntity?
    @Query("SELECT * FROM sync_state") fun observeAll(): Flow<List<SyncStateEntity>>

}
