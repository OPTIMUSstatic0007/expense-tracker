package com.aditya.houseledger.ledger

import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.money.monthRange
import kotlinx.coroutines.flow.Flow

data class MonthSummary(val spentPaise: Long, val addedPaise: Long)
data class CategoryTotal(val categoryId: String, val totalPaise: Long)

/** Totals and search, all computed by SQL over the full table (never over a loaded page). */
class LedgerRepository(private val db: HouseLedgerDatabase) {
    private val dao get() = db.ledgerDao()

    suspend fun totalBalance(): Long = dao.totalBalance()

    suspend fun walletBalance(walletId: String): Long = dao.walletBalance(walletId)

    suspend fun monthSummary(yearMonth: String): MonthSummary {
        val (from, to) = monthRange(yearMonth)
        return dao.summary(from, to)
    }

    suspend fun categorySpend(fromDate: String, toDate: String): List<CategoryTotal> =
        dao.categorySpend(fromDate, toDate)

    fun search(filter: EntryFilter): Flow<List<EntryEntity>> = dao.search(buildEntrySearchQuery(filter))
}
