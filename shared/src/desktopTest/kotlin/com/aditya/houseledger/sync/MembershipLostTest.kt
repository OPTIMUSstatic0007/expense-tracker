package com.aditya.houseledger.sync

import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.SeqIds
import com.aditya.houseledger.testing.fixtureUser
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class MembershipLostTest {
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val cloud = FakeCloudStore { clock.now }
    private val db = testDb()
    private val hid = runBlocking { HouseholdBootstrap(db, clock, SeqIds()).ensure(fixtureUser) }
    private val engine = SyncEngine(db, cloud, EntryRepository(db, clock, SeqIds("e"), fixtureUser, { hid }, fixtureZone), clock) { hid }

    @Test
    fun notAMemberSetsFlagWithoutFailures() = runBlocking {
        val wallet = db.walletDao().getDirty().first()
        val waiting = db.walletDao().getDirty().size
        cloud.failNext(CloudCollection.WALLETS, wallet.id, CloudError.NotAMember())

        assertFailsWith<CloudError.NotAMember> { engine.syncOnce() }

        assertEquals(true, engine.membershipLost.value)
        assertEquals(emptyList(), db.syncFailureDao().getAll())
        assertEquals(waiting, db.walletDao().getDirty().size)
        assertNull(db.syncStateDao().getByKey("sync.lastSuccessAt"))
    }

    @Test
    fun aPullThatIsRefusedSetsItToo() = runBlocking {
        cloud.failNextOp(FakeOp.READ_HOUSEHOLD, CloudError.NotAMember())
        assertFailsWith<CloudError.NotAMember> { engine.pull() }
        assertEquals(true, engine.membershipLost.value)
    }

    @Test
    fun aLostConnectionDoesNot_andBeingLetInAgainClearsIt() = runBlocking {
        cloud.offline = true
        assertFailsWith<RuntimeException> { engine.syncOnce() }
        assertEquals(false, engine.membershipLost.value)

        cloud.offline = false
        db.syncFailureDao().getAll().forEach { db.syncFailureDao().delete(it.tableName, it.rowId) }
        cloud.failNextOp(FakeOp.READ_HOUSEHOLD, CloudError.NotAMember())
        assertFailsWith<CloudError.NotAMember> { engine.syncOnce() }
        assertEquals(true, engine.membershipLost.value)
        engine.syncOnce()
        assertEquals(false, engine.membershipLost.value)
    }
}
