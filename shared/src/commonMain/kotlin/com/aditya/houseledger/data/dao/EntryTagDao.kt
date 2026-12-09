package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.EntryTagEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface EntryTagDao {
    @Insert suspend fun insert(row: EntryTagEntity)
    @Upsert suspend fun upsert(row: EntryTagEntity)
    @Query("SELECT * FROM entry_tags WHERE entryId = :entryId AND tagId = :tagId") suspend fun getById(entryId: String, tagId: String): EntryTagEntity?
    @Query("SELECT * FROM entry_tags") fun observeAll(): Flow<List<EntryTagEntity>>
    @Query("SELECT * FROM entry_tags") suspend fun getAll(): List<EntryTagEntity>
    @Query("SELECT * FROM entry_tags WHERE entryId = :entryId") suspend fun getByEntry(entryId: String): List<EntryTagEntity>
    @Query("DELETE FROM entry_tags WHERE entryId = :entryId") suspend fun deleteByEntry(entryId: String)
}
