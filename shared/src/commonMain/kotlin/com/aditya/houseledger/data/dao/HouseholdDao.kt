package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.HouseholdEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HouseholdDao {
    @Insert suspend fun insert(row: HouseholdEntity)
    @Upsert suspend fun upsert(row: HouseholdEntity)
    @Query("SELECT * FROM households WHERE id = :id") suspend fun getById(id: String): HouseholdEntity?
    @Query("SELECT * FROM households") fun observeAll(): Flow<List<HouseholdEntity>>
    @Query("SELECT * FROM households") suspend fun getAll(): List<HouseholdEntity>
    @Query("SELECT id FROM households ORDER BY createdAt, id LIMIT 1") suspend fun firstId(): String?

}
