package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomRawQuery
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.data.entities.EntryTagEntity
import com.aditya.houseledger.ledger.CategoryTotal
import com.aditya.houseledger.ledger.MonthSummary
import kotlinx.coroutines.flow.Flow

/** Read-only aggregates over the FULL entries table. Every total is one SQL statement; deleted rows never count. */
@Dao
interface LedgerDao {
    @Query(
        """SELECT (SELECT COALESCE(SUM(openingBalancePaise), 0) FROM wallets) +
           (SELECT COALESCE(SUM(CASE kind WHEN 'INCOME' THEN amountPaise WHEN 'EXPENSE' THEN -amountPaise
                                          WHEN 'ADJUSTMENT' THEN amountPaise ELSE 0 END), 0)
            FROM entries WHERE deletedAt IS NULL)""",
    )
    suspend fun totalBalance(): Long

    @Query(
        """SELECT COALESCE((SELECT openingBalancePaise FROM wallets WHERE id = :walletId), 0) +
           (SELECT COALESCE(SUM(CASE
                WHEN walletId = :walletId THEN
                    CASE kind WHEN 'INCOME' THEN amountPaise WHEN 'EXPENSE' THEN -amountPaise
                              WHEN 'TRANSFER' THEN -amountPaise WHEN 'ADJUSTMENT' THEN amountPaise ELSE 0 END
                WHEN kind = 'TRANSFER' AND toWalletId = :walletId THEN amountPaise
                ELSE 0 END), 0)
            FROM entries WHERE deletedAt IS NULL AND (walletId = :walletId OR toWalletId = :walletId))""",
    )
    suspend fun walletBalance(walletId: String): Long

    @Query(
        """SELECT COALESCE(SUM(CASE WHEN kind = 'EXPENSE' THEN amountPaise ELSE 0 END), 0) AS spentPaise,
                  COALESCE(SUM(CASE WHEN kind = 'INCOME' THEN amountPaise ELSE 0 END), 0) AS addedPaise
           FROM entries WHERE deletedAt IS NULL AND occurredDate >= :fromDate AND occurredDate <= :toDate""",
    )
    suspend fun summary(fromDate: String, toDate: String): MonthSummary

    @Query(
        """SELECT categoryId AS categoryId, COALESCE(SUM(amountPaise), 0) AS totalPaise
           FROM entries
           WHERE deletedAt IS NULL AND kind = 'EXPENSE' AND categoryId IS NOT NULL
             AND occurredDate >= :fromDate AND occurredDate <= :toDate
           GROUP BY categoryId ORDER BY totalPaise DESC, categoryId""",
    )
    suspend fun categorySpend(fromDate: String, toDate: String): List<CategoryTotal>

    @RawQuery(observedEntities = [EntryEntity::class, EntryTagEntity::class, CategoryEntity::class])
    fun search(query: RoomRawQuery): Flow<List<EntryEntity>>
}
