package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.TagEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TagDao {
    @Insert suspend fun insert(row: TagEntity)
    @Upsert suspend fun upsert(row: TagEntity)
    @Query("SELECT * FROM tags WHERE id = :id") suspend fun getById(id: String): TagEntity?
    @Query("SELECT * FROM tags") fun observeAll(): Flow<List<TagEntity>>
    @Query("SELECT * FROM tags") suspend fun getAll(): List<TagEntity>

}
