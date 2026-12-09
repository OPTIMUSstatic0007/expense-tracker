package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.aditya.houseledger.data.entities.EntryHistoryEntity
import kotlinx.coroutines.flow.Flow

/** History is append-only: no update, no delete. */
@Dao
interface EntryHistoryDao {
    @Insert suspend fun insert(row: EntryHistoryEntity): Long
    @Query("SELECT * FROM entry_history WHERE historyId = :historyId") suspend fun getById(historyId: Long): EntryHistoryEntity?
    @Query("SELECT * FROM entry_history") fun observeAll(): Flow<List<EntryHistoryEntity>>
}
