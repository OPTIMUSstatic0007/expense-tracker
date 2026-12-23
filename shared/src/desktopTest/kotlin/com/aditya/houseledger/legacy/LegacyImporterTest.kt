package com.aditya.houseledger.legacy

import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.backup.points.RestorePoint
import com.aditya.houseledger.backup.points.RestorePoints
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.testing.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class LegacyImporterTest {
    private lateinit var db: HouseLedgerDatabase
    private lateinit var ids: Ids
    private lateinit var repo: EntryRepository
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val created = mutableListOf<Pair<PointKind, String>>()

    private val points = object : RestorePoints {
        override suspend fun create(kind: PointKind, label: String): RestorePoint {
            created += kind to label
            return RestorePoint("p${created.size}", kind, label, clock.nowMs(), "f", true, 0)
        }
        override suspend fun list() = emptyList<RestorePoint>()
        override suspend fun createDailyIfMissing(): RestorePoint? = null
        override suspend fun prune() = emptyList<RestorePoint>()
    }

    @BeforeTest fun setUp() { db = testDb() }
    @AfterTest fun tearDown() { db.close() }

    private suspend fun importer(): LegacyImporter {
        ids = seedLedger(db, clock)
        val seq = SeqIds("leg")
        repo = EntryRepository(db, clock, seq, fixtureUser, { ids.householdId }, fixtureZone)
        return LegacyImporter(
            db, repo, HouseholdBootstrap(db, clock, seq), points, ids.householdId, "owner1", fixtureZone, clock, seq, fixtureUser,
        )
    }

    private val t0 = noonIst("2026-11-02")
    private fun tx(
        id: String, amount: Double = 100.0, type: String = "Debit", category: String = "Groceries",
        note: String = "", createdAt: Long = t0, updatedAt: Long = t0, deleted: Boolean = false,
    ) = LegacyTransaction(id, amount, type, category, note, createdAt, updatedAt, deleted)

    private fun json(expenseType: String, notes: String = "", paidTo: String = "") =
        """{"notes":"$notes","expenseType":"$expenseType","paidTo":"$paidTo"}"""

    @Test
    fun mapsFieldsAndAmounts(): Unit = runBlocking {
        val imp = importer()
        val before = db.categoryDao().getAll().size
        val report = imp.import(listOf(tx("a1", 845.0, category = "groceries", note = json("GPay", "Ration", "DMart"), updatedAt = t0 + 5)))
        assertEquals(1, report.created)
        val e = db.entryDao().getById("a1")!!
        assertEquals(EntryKind.EXPENSE, e.kind)
        assertEquals(84500, e.amountPaise)
        assertEquals(ids.groceries, e.categoryId)
        assertEquals(before, db.categoryDao().getAll().size)
        assertEquals(ids.upi, e.walletId)
        assertEquals("DMart", e.payee)
        assertEquals("Ration", e.note)
        assertEquals("GPay", e.legacyPaymentText)
        assertTrue(e.sync.dirty)
        assertEquals(t0 + 5, e.sync.editedAt)
        assertEquals("owner1", e.sync.editedBy)
        assertEquals("owner1", e.createdBy)
        assertEquals(t0, e.createdAt)
        assertEquals(t0, e.occurredAt)
        assertEquals("2026-11-02", e.occurredDate)
    }

    @Test
    fun occurredDateUsesGivenZoneNearMidnight(): Unit = runBlocking {
        val imp = importer()
        val lateNight = noonIst("2026-11-02") + 11 * 3_600_000L + 50 * 60_000L // 23:50 IST
        imp.import(listOf(tx("n1", createdAt = lateNight, updatedAt = lateNight)))
        assertEquals("2026-11-02", db.entryDao().getById("n1")!!.occurredDate)
    }

    @Test
    fun floatNoise(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("f1", 0.1 + 0.2)))
        assertEquals(30, db.entryDao().getById("f1")!!.amountPaise)
    }

    @Test
    fun badJsonGoesToNote(): Unit = runBlocking {
        val imp = importer()
        val report = imp.import(listOf(tx("b1", note = "just text")))
        val e = db.entryDao().getById("b1")!!
        assertEquals("just text", e.note)
        assertEquals(ids.cash, e.walletId)
        assertEquals(1, report.expenseDefaultedToCash)
        assertNull(e.legacyPaymentText)
    }

    @Test
    fun blankIncomeGoesToBank(): Unit = runBlocking {
        val imp = importer()
        val report = imp.import(listOf(tx("i1", type = "Credit", category = "Salary", note = json(""))))
        val e = db.entryDao().getById("i1")!!
        assertEquals(EntryKind.INCOME, e.kind)
        assertEquals(ids.bank, e.walletId)
        assertEquals(1, report.incomeDefaultedToBank)
    }

    @Test
    fun unknownMethodGoesToOtherAndCanBeRemapped(): Unit = runBlocking {
        val imp = importer()
        val report = imp.import(listOf(tx("m1", note = json("Mom"))))
        val e = db.entryDao().getById("m1")!!
        val other = db.walletDao().getById(e.walletId)!!
        assertEquals(WalletKind.OTHER, other.kind)
        assertEquals(mapOf("Mom" to 1), report.unmatchedPaymentTexts)
        assertEquals("Mom", e.legacyPaymentText)

        clock.now += 1000
        assertEquals(1, imp.remapPaymentText("Mom", ids.cash))
        val moved = db.entryDao().getById("m1")!!
        assertEquals(ids.cash, moved.walletId)
        assertEquals("u1", moved.sync.editedBy)
        assertEquals(clock.now, moved.sync.editedAt)
        assertEquals(0, imp.remapPaymentText("Mom", ids.cash))
        assertTrue(repo.historyOf("m1").any { it.reason == HistoryReason.EDIT })
    }

    @Test
    fun unknownCategoryCreated(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("c1", category = "Pets")))
        val c = db.categoryDao().getAll().single { it.name == "Pets" }
        assertEquals("\uD83C\uDFF7\uFE0F", c.emoji)
        assertEquals(CategoryKind.EXPENSE, c.kind)
        assertEquals(c.id, db.entryDao().getById("c1")!!.categoryId)
    }

    @Test
    fun unknownTypeAndBadAmountRejected(): Unit = runBlocking {
        val imp = importer()
        val report = imp.import(listOf(tx("r1", type = "Transfer"), tx("r2", amount = Double.NaN), tx("r3", amount = -5.0), tx("ok")))
        assertEquals(3, report.rejected)
        assertEquals(1, report.created)
        assertNull(db.entryDao().getById("r1"))
    }

    @Test
    fun firstImportSkipsDeleted(): Unit = runBlocking {
        val imp = importer()
        val report = imp.import(listOf(tx("d1", deleted = true), tx("k1")))
        assertNull(db.entryDao().getById("d1"))
        assertEquals(1, report.created)
        assertEquals("true", db.syncStateDao().getByKey("legacy.firstImportDone")!!.value)
    }

    @Test
    fun reimportIsIdempotent(): Unit = runBlocking {
        val imp = importer()
        val rows = listOf(tx("x1", note = json("GPay", "a", "b")), tx("x2", type = "Credit", category = "Salary"), tx("x3", note = json("Mom")))
        imp.import(rows)
        val second = imp.import(rows)
        assertEquals(0, second.created)
        assertEquals(0, second.updated)
        assertEquals(3, second.unchanged)
        assertTrue(second.clashes.isEmpty())
    }

    @Test
    fun reimportUpdatesWhenLegacyChanged(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("u1x", 100.0)))
        val report = imp.import(listOf(tx("u1x", 250.0, updatedAt = t0 + 10)))
        assertEquals(1, report.updated)
        assertEquals(25000, db.entryDao().getById("u1x")!!.amountPaise)
        assertTrue(repo.historyOf("u1x").any { it.reason == HistoryReason.LEGACY_IMPORT })
    }

    @Test
    fun reimportCarriesOldAppDelete(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("X"), tx("Y")))
        val report = imp.import(listOf(tx("X", deleted = true, updatedAt = t0 + 10), tx("Y")))
        assertEquals(1, report.tombstoned)
        assertNotNull(db.entryDao().getById("X")!!.sync.deletedAt)
        assertNull(db.entryDao().getById("Y")!!.sync.deletedAt)
    }

    @Test
    fun reimportInsertsTombstoneForUnseenDeletedRow(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("Y")))
        val report = imp.import(listOf(tx("Y"), tx("Z", deleted = true, updatedAt = t0 + 10)))
        assertEquals(1, report.tombstoned)
        assertNotNull(db.entryDao().getById("Z")!!.sync.deletedAt)
        // and a second pass leaves it alone
        assertEquals(2, imp.import(listOf(tx("Y"), tx("Z", deleted = true, updatedAt = t0 + 10))).unchanged)
    }

    @Test
    fun reimportKeepsNewerLocalEdit(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("X", 100.0)))
        clock.now += 1000
        repo.update(db.entryDao().getById("X")!!.copy(amountPaise = 999_00))
        val report = imp.import(listOf(tx("X", 500.0)))
        assertEquals(listOf("X"), report.clashes)
        assertEquals(0, report.updated)
        assertEquals(999_00, db.entryDao().getById("X")!!.amountPaise)
        val clash = repo.historyOf("X").single { it.reason == HistoryReason.IMPORT_CLASH }
        assertTrue(clash.snapshotJson.contains("50000"))
    }

    @Test
    fun reimportDeleteClashesWithNewerLocalEdit(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("X")))
        clock.now += 1000
        repo.update(db.entryDao().getById("X")!!.copy(note = "mine"))
        val report = imp.import(listOf(tx("X", deleted = true, updatedAt = t0 + 10)))
        assertEquals(listOf("X"), report.clashes)
        assertEquals(0, report.tombstoned)
        assertNull(db.entryDao().getById("X")!!.sync.deletedAt)
    }

    @Test
    fun reimportRevivesTombstoneWhenLegacyNewer(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("X")))
        clock.now = t0 + 100
        repo.softDelete("X")
        clock.now = noonIst("2026-12-10")
        val report = imp.import(listOf(tx("X", updatedAt = noonIst("2026-12-11"))))
        assertEquals(1, report.updated)
        assertNull(db.entryDao().getById("X")!!.sync.deletedAt)
    }

    @Test
    fun remapSurvivesUnchangedReimport(): Unit = runBlocking {
        val imp = importer()
        val rows = listOf(tx("m1", note = json("Mom")))
        imp.import(rows)
        clock.now += 1000
        imp.remapPaymentText("Mom", ids.cash)
        val historyBefore = repo.historyOf("m1").size
        val report = imp.import(rows)
        assertEquals(1, report.unchanged)
        assertTrue(report.clashes.isEmpty())
        assertTrue(report.unmatchedPaymentTexts.isEmpty())
        assertEquals(historyBefore, repo.historyOf("m1").size)
        assertEquals(ids.cash, db.entryDao().getById("m1")!!.walletId)
    }

    @Test
    fun remapSurvivesNewerLegacyChange(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("m1", 100.0, note = json("Mom"))))
        clock.now += 1000
        imp.remapPaymentText("Mom", ids.cash)
        val report = imp.import(listOf(tx("m1", 300.0, note = json("Mom"), updatedAt = clock.now + 5000)))
        assertEquals(1, report.updated)
        assertTrue(report.unmatchedPaymentTexts.isEmpty())
        val e = db.entryDao().getById("m1")!!
        assertEquals(30000, e.amountPaise)
        assertEquals(ids.cash, e.walletId)
    }

    @Test
    fun clashIsReportedOncePerLegacyVersion(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("X", 100.0)))
        clock.now += 1000
        repo.update(db.entryDao().getById("X")!!.copy(amountPaise = 999_00))
        val changed = listOf(tx("X", 500.0))
        assertEquals(listOf("X"), imp.import(changed).clashes)
        assertTrue(imp.import(changed).clashes.isEmpty())
        assertEquals(1, repo.historyOf("X").count { it.reason == HistoryReason.IMPORT_CLASH })
    }

    @Test
    fun unchangedAndClashedRowsHaveNoSideEffects(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("P", category = "Pets"), tx("Q")))
        val cats = db.categoryDao().getAll().size
        val report = imp.import(listOf(tx("P", category = "Pets"), tx("Q")))
        assertEquals(2, report.unchanged)
        assertEquals(cats, db.categoryDao().getAll().size)
        assertEquals(0, report.expenseDefaultedToCash)

        // a clashed row with a brand-new category does not create it
        clock.now += 1000
        repo.update(db.entryDao().getById("Q")!!.copy(note = "mine"))
        val r2 = imp.import(listOf(tx("Q", 77.0, category = "Birds")))
        assertEquals(listOf("Q"), r2.clashes)
        assertEquals(cats, db.categoryDao().getAll().size)
        assertEquals(0, r2.expenseDefaultedToCash)
    }

    @Test
    fun makesBeforeImportPoint(): Unit = runBlocking {
        val imp = importer()
        val report = imp.import(listOf(tx("p1x")))
        assertEquals(listOf(PointKind.BEFORE_ACTION to "before import"), created)
        assertEquals("p1", report.beforeImportPointId)
    }

    @Test
    fun moveOutOfADefaultWalletSurvivesReimports(): Unit = runBlocking {
        val imp = importer()
        val rows = listOf(tx("i1", type = "Credit", category = "Salary"), tx("e1"))
        imp.import(rows)
        clock.now += 1000
        repo.update(db.entryDao().getById("i1")!!.copy(walletId = ids.upi))
        repo.update(db.entryDao().getById("e1")!!.copy(walletId = ids.card))

        val same = imp.import(rows)
        assertEquals(2, same.unchanged)
        assertTrue(same.clashes.isEmpty())

        // A later edit in the old app brings its new amount, and leaves the wallet the user picked.
        val later = clock.now + 5000
        val edited = imp.import(listOf(tx("i1", 300.0, type = "Credit", category = "Salary", updatedAt = later), tx("e1", 400.0, updatedAt = later)))
        assertEquals(2, edited.updated)
        assertEquals(0, edited.incomeDefaultedToBank)
        assertEquals(0, edited.expenseDefaultedToCash)
        val income = db.entryDao().getById("i1")!!
        val expense = db.entryDao().getById("e1")!!
        assertEquals(30000 to ids.upi, income.amountPaise.toInt() to income.walletId)
        assertEquals(40000 to ids.card, expense.amountPaise.toInt() to expense.walletId)
    }

    @Test
    fun anUnmovedDefaultFollowsAKindChangeInTheOldApp(): Unit = runBlocking {
        val imp = importer()
        imp.import(listOf(tx("k1")))
        assertEquals(ids.cash, db.entryDao().getById("k1")!!.walletId)
        // Nobody moved it, so once it turns out to be income it belongs in Bank, not in the expense default.
        imp.import(listOf(tx("k1", type = "Credit", updatedAt = t0 + 10)))
        assertEquals(ids.bank, db.entryDao().getById("k1")!!.walletId)
    }
}
