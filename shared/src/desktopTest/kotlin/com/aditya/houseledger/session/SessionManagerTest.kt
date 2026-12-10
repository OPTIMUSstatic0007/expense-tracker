package com.aditya.houseledger.session

import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.configured
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.ledger.LedgerRepository
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.SeqIds
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SessionManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var opens = 0
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val cloud = FakeCloudStore { clock.now }

    private fun manager(): SessionManager {
        val dir = tmp.root
        val factory = DatabaseFactory(dir)
        return SessionManager { user ->
            opens++
            val db = factory.builder("houseledger-${user.uid}.db").configured()
            val ids = SeqIds(user.uid)
            val points = RestorePointManager(
                db, factory, File(dir, "restore_points/${user.uid}").path, clock, ids, fixtureZone,
            )
            AccountSession(
                user, db,
                EntryRepository(
                    db, clock, ids, user,
                    { db.householdDao().firstId() ?: error("no household yet") }, fixtureZone,
                ),
                LedgerRepository(db), points, HouseholdBootstrap(db, clock, ids), clock, ids, cloud,
            )
        }
    }

    private suspend fun AccountSession.addOneEntry() {
        bootstrap.ensure(user)
        val wallet = db.walletDao().getAll().first()
        val category = db.categoryDao().getAll().first()
        entries.add(
            EntryDraft(
                kind = EntryKind.EXPENSE, amountPaise = 5_000, walletId = wallet.id,
                categoryId = category.id, occurredAt = clock.nowMs(),
            ),
        )
    }

    private suspend fun AccountSession.entryCount(): Int =
        db.entryDao().getAll().size

    private val a = SignedInUser("A", "Alice", "a@example.com")
    private val b = SignedInUser("B", "Bob", null)

    @Test
    fun switchingAccountsSwitchesFiles() = runBlocking {
        val m = manager()
        m.signIn(a).addOneEntry()
        val sessionB = m.signIn(b)
        assertEquals(0, sessionB.entryCount())
        assertTrue(File(tmp.root, "houseledger-A.db").exists())
        assertTrue(File(tmp.root, "houseledger-B.db").exists())
        assertEquals(1, m.signIn(a).entryCount())
        m.signOut()
    }

    @Test
    fun signOutDeletesNothing() = runBlocking {
        val m = manager()
        m.signIn(a).addOneEntry()
        m.signOut()
        assertNull(m.current.value)
        assertTrue(File(tmp.root, "houseledger-A.db").exists())
        assertEquals(1, m.signIn(a).entryCount())
        m.signOut()
    }

    @Test
    fun signInSameUidReturnsOpenSession() = runBlocking {
        val m = manager()
        val first = m.signIn(a)
        assertSame(first, m.signIn(a))
        assertEquals(1, opens)
        assertNotNull(m.current.value)
        m.signOut()
    }

    @Test(expected = IllegalStateException::class)
    fun requireCurrentThrowsWhenSignedOut() {
        manager().requireCurrent()
    }
}
