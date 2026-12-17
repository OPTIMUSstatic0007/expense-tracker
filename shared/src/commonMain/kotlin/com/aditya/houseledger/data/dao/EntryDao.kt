package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.EntryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface EntryDao {
    @Insert suspend fun insert(row: EntryEntity)
    @Upsert suspend fun upsert(row: EntryEntity)
    @Query("SELECT * FROM entries WHERE id = :id") suspend fun getById(id: String): EntryEntity?
    @Query("SELECT * FROM entries") fun observeAll(): Flow<List<EntryEntity>>
    @Query("SELECT * FROM entries") suspend fun getAll(): List<EntryEntity>
    @Query("SELECT * FROM entries WHERE id IN (:ids)") suspend fun getByIds(ids: List<String>): List<EntryEntity>
    @Query("SELECT * FROM entries WHERE deletedAt IS NOT NULL AND deletedAt >= :since ORDER BY deletedAt DESC")
    fun observeDeletedSince(since: Long): Flow<List<EntryEntity>>
    @Query(
        "SELECT * FROM entries WHERE deletedAt IS NULL AND (:fromDate IS NULL OR occurredDate >= :fromDate) " +
            "AND (:toDate IS NULL OR occurredDate <= :toDate) ORDER BY occurredDate, occurredAt, id",
    )
    suspend fun getAliveBetween(fromDate: String?, toDate: String?): List<EntryEntity>

    @Query("SELECT * FROM entries WHERE dirty = 1") suspend fun getDirty(): List<EntryEntity>
    @Query("SELECT COUNT(*) FROM entries WHERE dirty = 1") fun observeDirtyCount(): Flow<Int>

    /** Clears dirty only if the row is still the version that was pushed; returns 0 when it was edited meanwhile. */
    @Query("UPDATE entries SET dirty = 0, serverUpdatedAt = :serverUpdatedAt WHERE id = :id AND editedAt = :editedAt")
    suspend fun markClean(id: String, editedAt: Long, serverUpdatedAt: Long): Int

    /**
     * Live entries of [kind] in [walletId] that the legacy import placed there by default: no payment text was
     * recorded, and the id is not one of this app's own (UUID-shaped) ids, so it is an old-app id.
     */
    @Query(
        """SELECT id FROM entries WHERE deletedAt IS NULL AND kind = :kind AND walletId = :walletId AND legacyPaymentText IS NULL
           AND id NOT LIKE '________-____-____-____-____________' ORDER BY occurredAt, id""",
    )
    suspend fun defaultedLegacyIds(kind: com.aditya.houseledger.data.EntryKind, walletId: String): List<String>

    /** Live entries the legacy import recorded with this payment text that still sit in [walletId]. */
    @Query("SELECT COUNT(*) FROM entries WHERE deletedAt IS NULL AND legacyPaymentText = :text AND walletId = :walletId")
    suspend fun countWithPaymentTextIn(text: String, walletId: String): Int
}
