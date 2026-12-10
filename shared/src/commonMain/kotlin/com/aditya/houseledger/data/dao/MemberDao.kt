package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.MemberEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MemberDao {
    @Insert suspend fun insert(row: MemberEntity)
    @Upsert suspend fun upsert(row: MemberEntity)
    @Query("SELECT * FROM members WHERE householdId = :householdId AND uid = :uid") suspend fun getById(householdId: String, uid: String): MemberEntity?
    @Query("SELECT * FROM members") fun observeAll(): Flow<List<MemberEntity>>
    @Query("DELETE FROM members WHERE householdId = :householdId AND uid NOT IN (:keep)") suspend fun deleteNotIn(householdId: String, keep: List<String>)
    @Query("SELECT * FROM members") suspend fun getAll(): List<MemberEntity>

}
