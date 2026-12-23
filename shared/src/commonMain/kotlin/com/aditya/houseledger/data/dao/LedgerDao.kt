package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomRawQuery
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.data.entities.EntryTagEntity
import com.aditya.houseledger.ledger.CategoryTotal
import com.aditya.houseledger.ledger.CategoryUse
import com.aditya.houseledger.ledger.PayeeCategory
import com.aditya.houseledger.ledger.DayTotal
import com.aditya.houseledger.ledger.MonthSummary
import com.aditya.houseledger.ledger.MonthTotal
import com.aditya.houseledger.ledger.WalletBalance
import kotlinx.coroutines.flow.Flow

/** Read-only aggregates over the FULL entries table. Every total is one SQL statement; deleted rows never count. */
@Dao
interface LedgerDao {
    /** Every live entry, plus the opening balances of wallets that still exist (hidden ones count: the money is there). */
    @Query(
        """SELECT (SELECT COALESCE(SUM(openingBalancePaise), 0) FROM wallets WHERE deletedAt IS NULL) +
           (SELECT COALESCE(SUM(CASE kind WHEN 'INCOME' THEN amountPaise WHEN 'EXPENSE' THEN -amountPaise
                                          WHEN 'ADJUSTMENT' THEN amountPaise ELSE 0 END), 0)
            FROM entries WHERE deletedAt IS NULL)""",
    )
    suspend fun totalBalance(): Long

    @Query(
        """SELECT COALESCE((SELECT openingBalancePaise FROM wallets WHERE id = :walletId AND deletedAt IS NULL), 0) +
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

    /**
     * Spent (expenses) and added (income) per calendar month between two dates, inclusive. Months with no alive
     * expense or income are absent; transfers, adjustments and deleted rows count in neither column.
     */
    @Query(
        """SELECT substr(occurredDate, 1, 7) AS yearMonth,
                  COALESCE(SUM(CASE WHEN kind = 'EXPENSE' THEN amountPaise ELSE 0 END), 0) AS spentPaise,
                  COALESCE(SUM(CASE WHEN kind = 'INCOME' THEN amountPaise ELSE 0 END), 0) AS addedPaise
           FROM entries WHERE deletedAt IS NULL AND occurredDate >= :fromDate AND occurredDate <= :toDate
           GROUP BY substr(occurredDate, 1, 7) ORDER BY yearMonth""",
    )
    suspend fun monthlyTotals(fromDate: String, toDate: String): List<MonthTotal>

    @Query(
        """SELECT categoryId AS categoryId, COALESCE(SUM(amountPaise), 0) AS totalPaise
           FROM entries
           WHERE deletedAt IS NULL AND kind = 'EXPENSE' AND categoryId IS NOT NULL
             AND occurredDate >= :fromDate AND occurredDate <= :toDate
           GROUP BY categoryId ORDER BY totalPaise DESC, categoryId""",
    )
    suspend fun categorySpend(fromDate: String, toDate: String): List<CategoryTotal>

    /** Live, non-archived wallets with their balance (Plan 1's rule: opening + income - expense +/- transfers + adjustments). */
    @Query(
        """SELECT w.id AS walletId, w.name AS name, w.kind AS kind,
                  w.openingBalancePaise + COALESCE((SELECT SUM(CASE
                      WHEN e.walletId = w.id THEN
                          CASE e.kind WHEN 'INCOME' THEN e.amountPaise WHEN 'EXPENSE' THEN -e.amountPaise
                                      WHEN 'TRANSFER' THEN -e.amountPaise WHEN 'ADJUSTMENT' THEN e.amountPaise ELSE 0 END
                      WHEN e.kind = 'TRANSFER' AND e.toWalletId = w.id THEN e.amountPaise
                      ELSE 0 END)
                  FROM entries e WHERE e.deletedAt IS NULL AND (e.walletId = w.id OR e.toWalletId = w.id)), 0) AS balancePaise
           FROM wallets w WHERE w.archived = 0 AND w.deletedAt IS NULL ORDER BY w.sortOrder, w.name""",
    )
    suspend fun walletBalances(): List<WalletBalance>

    /** How often each category was used by alive entries dated on or after [sinceDate] (YYYY-MM-DD). */
    @Query(
        """SELECT categoryId AS categoryId, COUNT(*) AS uses FROM entries
           WHERE deletedAt IS NULL AND categoryId IS NOT NULL AND occurredDate >= :sinceDate
           GROUP BY categoryId""",
    )
    suspend fun categoryUsage(sinceDate: String): List<CategoryUse>

    /** Every payee with the categories used for it since [sinceDate]: least used first, and on a tie the older one first. */
    @Query(
        """SELECT lower(trim(payee)) AS payee, categoryId AS categoryId FROM entries
           WHERE deletedAt IS NULL AND categoryId IS NOT NULL AND trim(payee) <> '' AND occurredDate >= :sinceDate
           GROUP BY lower(trim(payee)), categoryId ORDER BY COUNT(*), MAX(occurredAt)""",
    )
    suspend fun payeeCategories(sinceDate: String): List<PayeeCategory>

    /** Keyset page: alive rows strictly before (beforeAt, beforeId) in `occurredAt DESC, id DESC` order. */
    @Query(
        """SELECT * FROM entries WHERE deletedAt IS NULL
           AND (occurredAt < :beforeAt OR (occurredAt = :beforeAt AND id < :beforeId))
           ORDER BY occurredAt DESC, id DESC LIMIT :limit""",
    )
    suspend fun entriesPage(beforeAt: Long, beforeId: String, limit: Int): List<EntryEntity>

    /** Spent (expenses) and added (income) per day over every alive row of those days; transfers and adjustments excluded. */
    @Query(
        """SELECT occurredDate AS date,
                  COALESCE(SUM(CASE WHEN kind = 'EXPENSE' THEN amountPaise ELSE 0 END), 0) AS spentPaise,
                  COALESCE(SUM(CASE WHEN kind = 'INCOME' THEN amountPaise ELSE 0 END), 0) AS addedPaise
           FROM entries WHERE deletedAt IS NULL AND occurredDate IN (:dates) GROUP BY occurredDate""",
    )
    suspend fun dayTotals(dates: List<String>): List<DayTotal>

    /** Every live entry, whatever its kind (this is what the cloud counts too). */
    @Query("SELECT COUNT(*) FROM entries WHERE deletedAt IS NULL")
    suspend fun liveEntryCount(): Int

    /** Live income and expense entries: the ones the old app also had. */
    @Query("SELECT COUNT(*) FROM entries WHERE deletedAt IS NULL AND kind IN ('EXPENSE', 'INCOME')")
    suspend fun incomeExpenseCount(): Int

    /** Emits on every write to entries or wallets (Room invalidation); the value itself is meaningless. */
    @Query("SELECT (SELECT COUNT(*) FROM entries) + (SELECT COUNT(*) FROM wallets)")
    fun observeChanges(): Flow<Int>

    @RawQuery(observedEntities = [EntryEntity::class, EntryTagEntity::class, CategoryEntity::class])
    fun search(query: RoomRawQuery): Flow<List<EntryEntity>>

    /** Distinct years of alive entries, newest first. */
    @Query(
        """SELECT DISTINCT CAST(substr(occurredDate, 1, 4) AS INTEGER) FROM entries
           WHERE deletedAt IS NULL ORDER BY 1 DESC""",
    )
    suspend fun years(): List<Int>

    @RawQuery suspend fun searchPage(query: RoomRawQuery): List<EntryEntity>

    @RawQuery suspend fun searchSummary(query: RoomRawQuery): MonthSummary

    @RawQuery suspend fun searchDayTotals(query: RoomRawQuery): List<DayTotal>
}
