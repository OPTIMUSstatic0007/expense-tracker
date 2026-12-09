package com.aditya.houseledger.data

import com.aditya.houseledger.data.dao.*
import com.aditya.houseledger.data.entities.*
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SchemaTest {
    private val sync = SyncMeta(editedAt = 1000L, editedBy = "u1", deletedAt = null, dirty = true, serverUpdatedAt = 900L)

    @Test
    fun insertAndReadEveryTable() = runBlocking {
        val db = testDb()
        try {
            val household = HouseholdEntity("h1", "Home", "u1", 5L)
            db.householdDao().upsert(household)
            assertEquals(household, db.householdDao().getById("h1"))
            assertEquals(listOf(household), db.householdDao().observeAll().first())

            val member = MemberEntity("h1", "u1", "Aditya", 0xFF112233L, MemberRole.OWNER, 6L)
            db.memberDao().upsert(member)
            assertEquals(member, db.memberDao().getById("h1", "u1"))
            assertEquals(listOf(member), db.memberDao().observeAll().first())

            val wallet = WalletEntity("w1", "h1", "Cash", WalletKind.CASH, 12345L, 1, false, sync)
            val wallet2 = WalletEntity("w2", "h1", "Bank", WalletKind.BANK, 0L, 2, true, sync)
            db.walletDao().upsert(wallet); db.walletDao().upsert(wallet2)
            assertEquals(wallet, db.walletDao().getById("w1"))
            assertEquals(setOf(wallet, wallet2), db.walletDao().observeAll().first().toSet())

            val category = CategoryEntity("c1", "h1", "Food", "🍔", CategoryKind.EXPENSE, 1, false, sync)
            db.categoryDao().upsert(category)
            assertEquals(category, db.categoryDao().getById("c1"))
            assertEquals(listOf(category), db.categoryDao().observeAll().first())

            val tag = TagEntity("t1", "h1", "trip", sync)
            db.tagDao().upsert(tag)
            assertEquals(tag, db.tagDao().getById("t1"))
            assertEquals(listOf(tag), db.tagDao().observeAll().first())

            val entry = EntryEntity(
                id = "e1", householdId = "h1", kind = EntryKind.TRANSFER, amountPaise = 99_999L,
                walletId = "w1", toWalletId = "w2", categoryId = "c1", payee = "Raju", note = "n",
                occurredAt = 1_700_000_000_000L, occurredDate = "2026-12-10", createdBy = "u1",
                createdAt = 1_700_000_000_001L, recurringRuleId = "r1", legacyPaymentText = "GPay", sync = sync,
            )
            val entry2 = entry.copy(id = "e2", toWalletId = null, categoryId = null, recurringRuleId = null, legacyPaymentText = null)
            db.entryDao().upsert(entry); db.entryDao().insert(entry2)
            assertEquals(entry, db.entryDao().getById("e1"))
            assertEquals(entry2, db.entryDao().getById("e2"))
            assertEquals(setOf(entry, entry2), db.entryDao().getByIds(listOf("e1", "e2")).toSet())
            assertEquals(setOf(entry, entry2), db.entryDao().observeAll().first().toSet())
            assertEquals("", EntryEntity("x", "h1", EntryKind.EXPENSE, 1, "w1", null, null, occurredAt = 0, occurredDate = "d", createdBy = "u", createdAt = 0, recurringRuleId = null, legacyPaymentText = null, sync = sync).payee)

            val entryTag = EntryTagEntity("e1", "t1")
            db.entryTagDao().upsert(entryTag)
            assertEquals(entryTag, db.entryTagDao().getById("e1", "t1"))
            assertEquals(listOf(entryTag), db.entryTagDao().observeAll().first())

            val budget = BudgetEntity("b1", "h1", "c1", 500_000L, "2026-12", sync)
            db.budgetDao().upsert(budget)
            assertEquals(budget, db.budgetDao().getById("b1"))
            assertEquals(listOf(budget), db.budgetDao().observeAll().first())

            val rule = RecurringRuleEntity(
                "r1", "h1", EntryKind.EXPENSE, 10_000L, "w1", null, "c1", "Landlord", "rent",
                RecurringFrequency.MONTHLY, 1, null, RecurringMode.ASK, "2027-01-01", true, sync,
            )
            db.recurringRuleDao().upsert(rule)
            assertEquals(rule, db.recurringRuleDao().getById("r1"))
            assertEquals(listOf(rule), db.recurringRuleDao().observeAll().first())

            val history = EntryHistoryEntity(0, "e1", HistoryReason.EDIT, "{}", 7L)
            val historyId = db.entryHistoryDao().insert(history)
            assertTrue(historyId > 0)
            assertEquals(history.copy(historyId = historyId), db.entryHistoryDao().getById(historyId))
            assertEquals(listOf(history.copy(historyId = historyId)), db.entryHistoryDao().observeAll().first())

            val state = SyncStateEntity("cursor", "123")
            db.syncStateDao().upsert(state)
            assertEquals(state, db.syncStateDao().getByKey("cursor"))
            assertEquals(listOf(state), db.syncStateDao().observeAll().first())

            val failure = SyncFailureEntity("entries", "e1", "boom", 2, 8L, 9L)
            db.syncFailureDao().upsert(failure)
            assertEquals(failure, db.syncFailureDao().getById("entries", "e1"))
            assertEquals(listOf(failure), db.syncFailureDao().observeAll().first())
        } finally {
            db.close()
        }
    }

    @Test
    fun fileDatabasePersistsAcrossReopen() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("hl").toFile()
        try {
            val f = File(dir, "t.db")
            val a = testDb(f)
            a.householdDao().upsert(HouseholdEntity("h1", "Home", "u1", 5L))
            a.close()
            val b = testDb(f)
            assertEquals("Home", b.householdDao().getById("h1")?.name)
            b.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun schemaJsonExported() {
        val hit = File("schemas").walkTopDown().filter { it.isFile && it.name == "1.json" }
            .any { it.parentFile.name == "com.aditya.houseledger.data.HouseLedgerDatabase" }
        assertTrue(hit, "no schemas/**/HouseLedgerDatabase/1.json under ${File(".").absolutePath}")
    }
}
