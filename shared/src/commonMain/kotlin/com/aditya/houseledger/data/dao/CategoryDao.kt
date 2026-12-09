package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.CategoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CategoryDao {
    @Insert suspend fun insert(row: CategoryEntity)
    @Upsert suspend fun upsert(row: CategoryEntity)
    @Query("SELECT * FROM categories WHERE id = :id") suspend fun getById(id: String): CategoryEntity?
    @Query("SELECT * FROM categories") fun observeAll(): Flow<List<CategoryEntity>>
    @Query("SELECT * FROM categories") suspend fun getAll(): List<CategoryEntity>

}
