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

    // --- search totals, paging, years (Task 8) ---

    private val fixtureIds = com.aditya.houseledger.testing.SeqIds("x")

    private suspend fun addExpenses(db: com.aditya.houseledger.data.HouseLedgerDatabase, ids: Ids, count: Int, paise: Long, note: String, tags: List<String> = emptyList(), kind: EntryKind = EntryKind.EXPENSE): List<String> {
        val clock = com.aditya.houseledger.testing.FixedClock(com.aditya.houseledger.testing.noonIst("2026-12-10"))
        val repo = com.aditya.houseledger.entries.EntryRepository(db, clock, fixtureIds, com.aditya.houseledger.testing.fixtureUser, { ids.householdId }, com.aditya.houseledger.testing.fixtureZone)
        return (0 until count).map {
            repo.add(com.aditya.houseledger.entries.EntryDraft(kind = kind, amountPaise = paise, walletId = ids.cash, categoryId = ids.groceries, note = note, occurredAt = com.aditya.houseledger.testing.noonIst("2026-11-01") + it * 1000L, tagIds = tags))
        }
    }

    private suspend fun addTag(db: com.aditya.houseledger.data.HouseLedgerDatabase, ids: Ids, id: String, name: String) =
        db.tagDao().insert(com.aditya.houseledger.data.entities.TagEntity(id, ids.householdId, name, com.aditya.houseledger.data.SyncMeta(1, "u1")))

    @Test fun filterTotalCoversAllMatches() = runBlocking {
        val db = testDb(); val ids = seedLedger(db)
        addExpenses(db, ids, 300, 10_00, "bulkmatch")
        val ledger = LedgerRepository(db)
        val filter = EntryFilter(text = "bulkmatch")
        val firstPage = ledger.searchPage(filter, Long.MAX_VALUE, "\uFFFF", 60)
        assertEquals(60, firstPage.size) // the list only loaded the first page ...
        assertEquals(MonthSummary(300 * 10_00L, 0), ledger.searchTotals(filter)) // ... the totals cover all 300
        // Day totals are SQL over the filtered day, not over the 60 loaded rows.
        val day = ledger.searchDayTotals(filter, firstPage.map { it.occurredDate }.distinct())
        assertEquals(listOf(DayTotal("2026-11-01", 300 * 10_00L, 0)), day)
    }

    @Test fun searchTotalsIgnoreTransfersAdjustmentsAndDeleted() = runBlocking {
        val db = testDb(); val ids = seedLedger(db)
        val ledger = LedgerRepository(db)
        // Everything in Dec 2026 through the search path equals the month summary.
        val dec = EntryFilter(fromDate = "2026-12-01", toDate = "2026-12-31")
        assertEquals(ledger.monthSummary("2026-12"), ledger.searchTotals(dec))
        assertEquals(MonthSummary(0, 0), ledger.searchTotals(EntryFilter(kinds = setOf(EntryKind.TRANSFER, EntryKind.ADJUSTMENT))))
    }

    @Test fun tagFilterRuns() = runBlocking {
        val db = testDb(); val ids = seedLedger(db)
        addTag(db, ids, "trip", "trip"); addTag(db, ids, "home", "home")
        val tripAndHome = addExpenses(db, ids, 2, 50_00, "tagged", tags = listOf("trip", "home"))
        val homeOnly = addExpenses(db, ids, 1, 70_00, "tagged", tags = listOf("home"))
        val ledger = LedgerRepository(db)
        val trip = ledger.search(EntryFilter(tagIds = setOf("trip"))).first()
        assertEquals(tripAndHome.toSet(), trip.map { it.id }.toSet())
        assertEquals((tripAndHome + homeOnly).toSet(), ledger.search(EntryFilter(tagIds = setOf("home"))).first().map { it.id }.toSet())
        // An entry carrying both selected tags is one row and counted once.
        val both = EntryFilter(tagIds = setOf("trip", "home"))
        assertEquals(3, ledger.search(both).first().size)
        assertEquals(MonthSummary(2 * 50_00L + 70_00L, 0), ledger.searchTotals(both))
        assertEquals(3, ledger.searchPage(both, Long.MAX_VALUE, "\uFFFF", 10).size)
    }

    @Test fun yearsComeFromData() = runBlocking {
        val db = testDb(); val ids = seedLedger(db)
        val ledger = LedgerRepository(db)
        assertEquals(listOf(2027, 2026, 2023), ledger.years()) // seed has 2023, 2026, 2027; the deleted one is in 2026 anyway
        addExpenses(db, ids, 1, 1_00, "old").also {
            // a 2019 entry
            val repo = com.aditya.houseledger.entries.EntryRepository(db, com.aditya.houseledger.testing.FixedClock(com.aditya.houseledger.testing.noonIst("2026-12-10")), fixtureIds, com.aditya.houseledger.testing.fixtureUser, { ids.householdId }, com.aditya.houseledger.testing.fixtureZone)
            repo.add(com.aditya.houseledger.entries.EntryDraft(kind = EntryKind.EXPENSE, amountPaise = 1_00, walletId = ids.cash, categoryId = ids.groceries, occurredAt = com.aditya.houseledger.testing.noonIst("2019-03-04")))
        }
        assertEquals(listOf(2027, 2026, 2023, 2019), ledger.years())
    }

    @Test fun yearsIgnoreDeletedEntries() = runBlocking {
        val db = testDb(); val ids = seedLedger(db)
        val repo = com.aditya.houseledger.entries.EntryRepository(db, com.aditya.houseledger.testing.FixedClock(com.aditya.houseledger.testing.noonIst("2026-12-10")), fixtureIds, com.aditya.houseledger.testing.fixtureUser, { ids.householdId }, com.aditya.houseledger.testing.fixtureZone)
        val gone = repo.add(com.aditya.houseledger.entries.EntryDraft(kind = EntryKind.EXPENSE, amountPaise = 1_00, walletId = ids.cash, categoryId = ids.groceries, occurredAt = com.aditya.houseledger.testing.noonIst("2019-03-04")))
        repo.softDelete(gone)
        assertEquals(listOf(2027, 2026, 2023), LedgerRepository(db).years())
    }

    @Test fun memberFilter() = runBlocking {
        val db = testDb(); val ids = seedLedger(db)
        val ledger = LedgerRepository(db)
        assertEquals(MonthSummary(2_24_700 + 10_000 + 2_000, 42_00_000), ledger.searchTotals(EntryFilter(createdBy = "u1")))
        assertEquals(MonthSummary(0, 0), ledger.searchTotals(EntryFilter(createdBy = "someone-else")))
        assertEquals(0, ledger.searchPage(EntryFilter(createdBy = "someone-else"), Long.MAX_VALUE, "\uFFFF", 10).size)
    }

    @Test fun kindFilter() = runBlocking {
        val db = testDb(); val ids = seedLedger(db)
        val ledger = LedgerRepository(db)
        assertEquals(MonthSummary(0, 42_00_000), ledger.searchTotals(EntryFilter(kinds = setOf(EntryKind.INCOME))))
        assertEquals(listOf(ids.transferEntry), ledger.searchPage(EntryFilter(kinds = setOf(EntryKind.TRANSFER)), Long.MAX_VALUE, "\uFFFF", 10).map { it.id })
        assertEquals(setOf(ids.transferEntry, ids.salaryEntry), ledger.search(EntryFilter(kinds = setOf(EntryKind.TRANSFER, EntryKind.INCOME))).first().map { it.id }.toSet())
    }
}
