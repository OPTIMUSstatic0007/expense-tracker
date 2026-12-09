package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.WalletEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface WalletDao {
    @Insert suspend fun insert(row: WalletEntity)
    @Upsert suspend fun upsert(row: WalletEntity)
    @Query("SELECT * FROM wallets WHERE id = :id") suspend fun getById(id: String): WalletEntity?
    @Query("SELECT * FROM wallets") fun observeAll(): Flow<List<WalletEntity>>
    @Query("SELECT * FROM wallets") suspend fun getAll(): List<WalletEntity>

}
