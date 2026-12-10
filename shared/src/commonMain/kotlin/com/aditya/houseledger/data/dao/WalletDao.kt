package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.data.entities.WalletEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface WalletDao {
    @Insert suspend fun insert(row: WalletEntity)
    @Upsert suspend fun upsert(row: WalletEntity)
    @Query("SELECT * FROM wallets WHERE id = :id") suspend fun getById(id: String): WalletEntity?
    @Query("SELECT * FROM wallets") fun observeAll(): Flow<List<WalletEntity>>
    @Query("SELECT * FROM wallets") suspend fun getAll(): List<WalletEntity>
    /** First live, non-archived wallet of [kind] in display order (stable: sortOrder, then id). */
    @Query("SELECT * FROM wallets WHERE kind = :kind AND archived = 0 AND deletedAt IS NULL ORDER BY sortOrder, id LIMIT 1")
    suspend fun firstOfKind(kind: WalletKind): WalletEntity?
    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM wallets") suspend fun maxSortOrder(): Int

}
