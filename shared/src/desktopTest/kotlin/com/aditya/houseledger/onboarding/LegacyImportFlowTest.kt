package com.aditya.houseledger.onboarding

import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.backup.points.RestorePoint
import com.aditya.houseledger.backup.points.RestorePoints
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.legacy.LEGACY_FIRST_IMPORT_KEY
import com.aditya.houseledger.legacy.LegacyImporter
import com.aditya.houseledger.legacy.LegacyTransaction
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.SeqIds
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LegacyImportFlowTest {
    private lateinit var db: HouseLedgerDatabase
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val fake = FakeCloudStore { clock.now }
    private val user = SignedInUser("u1", "Aditya", null)
    private val t0 = noonIst("2026-11-02")

    private var failPoints = false

    private val points = object : RestorePoints {
        override suspend fun create(kind: PointKind, label: String): RestorePoint {
            if (failPoints) throw IllegalStateException("disk full")
            return RestorePoint("p", kind, label, clock.nowMs(), "f", true, 0)
        }
        override suspend fun list() = emptyList<RestorePoint>()
        override suspend fun createDailyIfMissing(): RestorePoint? = null
        override suspend fun prune() = emptyList<RestorePoint>()
    }

    @BeforeTest fun setUp() { db = testDb() }
    @AfterTest fun tearDown() { db.close() }

    private fun tx(id: String, amount: Double = 100.0, updatedAt: Long = t0) =
        LegacyTransaction(id, amount, "Debit", "Groceries", "", t0, updatedAt, false)

    private suspend fun flow(): LegacyImportFlow {
        val ids = seedLedger(db, clock)
        val seq = SeqIds("leg")
        val repo = EntryRepository(db, clock, seq, user, { ids.householdId }, fixtureZone)
        return LegacyImportFlow(fake, {
            LegacyImporter(db, repo, HouseholdBootstrap(db, clock, seq), points, ids.householdId, user.uid, fixtureZone, clock, seq, user)
        }, db)
    }

    @Test
    fun firstImportRunsOnceThenReimportUpdates(): Unit = runBlocking {
        val f = flow()
        fake.legacy["u1"] = listOf(tx("a"), tx("b"), tx("c"))
        val first = assertNotNull(f.runIfFirstTime(user))
        assertEquals(3, first.created)
        assertEquals(first, f.lastReport())
        assertEquals("u1", db.entryDao().getById("a")!!.createdBy)

        assertNull(f.runIfFirstTime(user))
        assertEquals(first, f.lastReport())

        clock.now += 1_000
        fake.legacy["u1"] = listOf(tx("a"), tx("b", amount = 250.0, updatedAt = t0 + 10), tx("c"))
        val again = f.reimport(user)
        assertEquals(1, again.updated)
        assertEquals(2, again.unchanged)
        assertEquals(again, f.lastReport())
    }

    @Test
    fun emptyLegacyCollectionImportsNothingAndStaysFirstTime(): Unit = runBlocking {
        val f = flow()
        assertNull(f.runIfFirstTime(user))
        assertNull(f.lastReport())
        assertNull(db.syncStateDao().getByKey(LEGACY_FIRST_IMPORT_KEY))
        assertNotNull(db.syncStateDao().getByKey(LEGACY_CHECKED_KEY)) // setup is finished: there was nothing to import
    }

    @Test
    fun failedImportLeavesFirstImportUnset(): Unit = runBlocking {
        val f = flow()
        fake.legacy["u1"] = listOf(tx("a"))
        failPoints = true
        assertFailsWith<IllegalStateException> { f.runIfFirstTime(user) }
        assertNull(db.syncStateDao().getByKey(LEGACY_FIRST_IMPORT_KEY))
        assertNull(f.lastReport())

        failPoints = false
        assertEquals(1, assertNotNull(f.runIfFirstTime(user)).created)
    }
}
