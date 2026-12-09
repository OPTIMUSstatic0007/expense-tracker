package com.aditya.houseledger.ledger

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.testing.Ids
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LedgerRepositoryTest {
    private class Setup(val ledger: LedgerRepository, val ids: Ids)

    private fun setup(): Setup = runBlocking {
        val db = testDb()
        val ids = seedLedger(db)
        Setup(LedgerRepository(db), ids)
    }

    @Test fun balances() = runBlocking {
        val s = setup(); val ledger = s.ledger; val ids = s.ids
        assertEquals(44_58_300L, ledger.totalBalance())
        assertEquals(1_78_800L, ledger.walletBalance(ids.cash))
        assertEquals(43_66_000L, ledger.walletBalance(ids.bank))
        assertEquals(-86_500L, ledger.walletBalance(ids.upi))
        assertEquals(0L, ledger.walletBalance(ids.card))
    }

    @Test fun monthSummariesAnyYear() = runBlocking {
        val ledger = setup().ledger
        assertEquals(MonthSummary(2_24_700, 42_00_000), ledger.monthSummary("2026-12"))
        assertEquals(MonthSummary(10_000, 0), ledger.monthSummary("2023-11"))
        assertEquals(MonthSummary(2_000, 0), ledger.monthSummary("2027-01"))
    }

    @Test fun categorySpendCountsOnlyExpensesInRange() = runBlocking {
        val s = setup(); val ledger = s.ledger; val ids = s.ids
        val spend = ledger.categorySpend("2026-12-01", "2026-12-31")
        assertEquals(
            listOf(
                CategoryTotal(ids.electricity, 1_34_000), CategoryTotal(ids.groceries, 90_700),
            ),
            spend,
        )
    }

    @Test fun searchCoversWholeTable() = runBlocking {
        val s = setup(); val ledger = s.ledger; val ids = s.ids
        assertEquals(1, ledger.search(EntryFilter(text = "dmart")).first().size)
        assertEquals(3, ledger.search(EntryFilter(categoryIds = setOf(ids.groceries))).first().size)
        assertEquals(0, ledger.search(EntryFilter(text = "100%")).first().size)
        assertTrue(ledger.search(EntryFilter()).first().none { it.sync.deletedAt != null })
        assertEquals(8, ledger.search(EntryFilter()).first().size)
    }

    @Test fun searchMatchesCategoryNameAndNote() = runBlocking {
        val s = setup(); val ledger = s.ledger; val ids = s.ids
        assertEquals(setOf(ids.electricityExpense), ledger.search(EntryFilter(text = "ELECTRIC")).first().map { it.id }.toSet())
        assertEquals(listOf(ids.milkExpense), ledger.search(EntryFilter(text = "milk")).first().map { it.id })
    }

    @Test fun wildcardsAreLiteral() = runBlocking {
        val ledger = setup().ledger
        assertEquals(0, ledger.search(EntryFilter(text = "%")).first().size)
        assertEquals(0, ledger.search(EntryFilter(text = "_")).first().size)
        assertEquals(0, ledger.search(EntryFilter(text = "\\")).first().size)
        assertEquals(0, ledger.search(EntryFilter(text = "x' OR '1'='1")).first().size)
    }

    @Test fun combinedFiltersAndOrdering() = runBlocking {
        val s = setup(); val ledger = s.ledger; val ids = s.ids
        val dec = ledger.search(EntryFilter(fromDate = "2026-12-01", toDate = "2026-12-31", kinds = setOf(EntryKind.EXPENSE))).first()
        assertEquals(listOf(ids.milkExpense, ids.dmartExpense, ids.electricityExpense).sorted(), dec.take(3).map { it.id }.sorted())
        assertEquals(3, dec.size)
        assertEquals(dec.map { it.occurredAt }.sortedDescending(), dec.map { it.occurredAt })
        assertEquals(1, ledger.search(EntryFilter(walletIds = setOf(ids.upi), toDate = "2026-12-31")).first().size)
        assertEquals(8, ledger.search(EntryFilter(createdBy = "u1")).first().size)
        assertEquals(0, ledger.search(EntryFilter(createdBy = "someone")).first().size)
    }

    @Test fun querySqlBindsValuesInsteadOfConcatenating() {
        val sql = buildEntrySearchQuery(EntryFilter(text = "x' OR '1'='1", categoryIds = setOf("c1"))).sql
        assertFalse(sql.contains("OR '1'"))
        assertTrue(sql.contains("deletedAt IS NULL"))
        assertTrue(sql.contains("ORDER BY occurredAt DESC, id DESC"))
        assertTrue(sql.contains("ESCAPE"))
    }
}
