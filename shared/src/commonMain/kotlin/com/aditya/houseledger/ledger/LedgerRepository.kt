package com.aditya.houseledger.ledger

import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.money.monthRange
import kotlinx.coroutines.flow.Flow

data class MonthSummary(val spentPaise: Long, val addedPaise: Long)
/** One month's spent and added; [yearMonth] is "YYYY-MM". */
data class MonthTotal(val yearMonth: String, val spentPaise: Long, val addedPaise: Long)
data class CategoryTotal(val categoryId: String, val totalPaise: Long)
data class DayTotal(val date: String, val spentPaise: Long, val addedPaise: Long)
data class WalletBalance(val walletId: String, val name: String, val kind: WalletKind, val balancePaise: Long)
data class CategoryUse(val categoryId: String, val uses: Int)
data class PayeeCategory(val payee: String, val categoryId: String)

/** Totals and search, all computed by SQL over the full table (never over a loaded page). */
class LedgerRepository(private val db: HouseLedgerDatabase) {
    private val dao get() = db.ledgerDao()

    suspend fun totalBalance(): Long = dao.totalBalance()

    suspend fun walletBalance(walletId: String): Long = dao.walletBalance(walletId)

    suspend fun monthSummary(yearMonth: String): MonthSummary {
        val (from, to) = monthRange(yearMonth)
        return dao.summary(from, to)
    }

    /** Spent and added over every alive entry dated [fromDate]..[toDate] inclusive. */
    suspend fun rangeSummary(fromDate: String, toDate: String): MonthSummary = dao.summary(fromDate, toDate)

    /** Spent and added per month over the date range, one SQL statement; months without entries are absent. */
    suspend fun monthlyTotals(fromDate: String, toDate: String): List<MonthTotal> = dao.monthlyTotals(fromDate, toDate)

    suspend fun categorySpend(fromDate: String, toDate: String): List<CategoryTotal> =
        dao.categorySpend(fromDate, toDate)

    /** Every live entry of every kind, by SQL. */
    suspend fun liveEntryCount(): Int = dao.liveEntryCount()

    /** Live income and expense entries (what the old app had), by SQL. */
    suspend fun incomeExpenseCount(): Int = dao.incomeExpenseCount()

    /** Spent and added over every live entry of all time; transfers and adjustments are in neither. */
    suspend fun allTimeSummary(): MonthSummary = dao.summary("0000-01-01", "9999-12-31")

    suspend fun walletBalances(): List<WalletBalance> = dao.walletBalances()

    suspend fun entriesPage(beforeAt: Long, beforeId: String, limit: Int): List<EntryEntity> =
        dao.entriesPage(beforeAt, beforeId, limit)

    suspend fun dayTotals(dates: List<String>): List<DayTotal> = if (dates.isEmpty()) emptyList() else dao.dayTotals(dates)

    fun observeChanges(): Flow<Int> = dao.observeChanges()

    fun search(filter: EntryFilter): Flow<List<EntryEntity>> = dao.search(buildEntrySearchQuery(filter))

    /** Years that have at least one alive entry, newest first. */
    suspend fun years(): List<Int> = dao.years()

    /** Spent and added over every entry matching [filter] (same WHERE as [search]), never over a loaded page. */
    suspend fun searchTotals(filter: EntryFilter): MonthSummary = dao.searchSummary(buildEntryTotalsQuery(filter))

    /** One keyset page of matches, strictly before ([beforeAt], [beforeId]); start with `Long.MAX_VALUE` and a high id. */
    suspend fun searchPage(filter: EntryFilter, beforeAt: Long, beforeId: String, limit: Int): List<EntryEntity> =
        dao.searchPage(buildEntryPageQuery(filter, beforeAt, beforeId, limit))

    /** Per-day spent/added over the matches of [filter] on those [dates]. */
    suspend fun searchDayTotals(filter: EntryFilter, dates: List<String>): List<DayTotal> =
        if (dates.isEmpty()) emptyList() else dao.searchDayTotals(buildEntryDayTotalsQuery(filter, dates))
}
