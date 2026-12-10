package com.aditya.houseledger.onboarding

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.sync.CloudStore
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.sync.RemoteHousehold
import com.aditya.houseledger.sync.RemoteMember
import com.aditya.houseledger.sync.SyncEngine
import com.aditya.houseledger.sync.UserProfile
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.SeqIds
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HouseholdOnboardingTest {
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val fake = FakeCloudStore { clock.now }
    private val user = SignedInUser("u1", "Aditya", "a@example.com")
    private val dbs = mutableListOf<HouseLedgerDatabase>()

    @AfterTest fun tearDown() { dbs.forEach { it.close() } }

    private fun newDb(): HouseLedgerDatabase = testDb().also { dbs += it }

    private fun onboarding(db: HouseLedgerDatabase, cloud: CloudStore = fake, prefix: String = "id") =
        HouseholdOnboarding(db, cloud, HouseholdBootstrap(db, clock, SeqIds(prefix)), clock)

    @Test
    fun firstSignInCreatesHouseholdInCloud(): Unit = runBlocking {
        val db = newDb()
        val result = onboarding(db).resolve(user)
        val created = assertIs<OnboardingResult.Created>(result)

        val remote = assertNotNull(fake.readHousehold(created.hid))
        assertEquals("u1", remote.ownerUid)
        assertEquals(listOf("u1"), remote.members.map { it.uid })
        assertEquals(MemberRole.OWNER, remote.members.single().role)
        assertEquals(created.hid, fake.readUserProfile("u1")?.householdId)

        val wallets = db.walletDao().getAll()
        assertEquals(4, wallets.size)
        assertTrue(wallets.all { it.sync.dirty })
        val cats = db.categoryDao().getAll()
        assertEquals(10, cats.size)
        assertTrue(cats.all { it.sync.dirty })
    }

    @Test
    fun reinstallAdoptsCloudHousehold(): Unit = runBlocking {
        // Device A creates the household and pushes some data.
        val dbA = newDb()
        val idsA = SeqIds("a")
        val hid = assertIs<OnboardingResult.Created>(onboarding(dbA, prefix = "a").resolve(user)).hid
        val repoA = EntryRepository(dbA, clock, idsA, user, { hid }, fixtureZone)
        val wallet = dbA.walletDao().getAll().first().id
        val cat = dbA.categoryDao().getAll().first().id
        repeat(3) { i ->
            repoA.add(EntryDraft(EntryKind.EXPENSE, 1_000L * (i + 1), wallet, categoryId = cat, occurredAt = clock.now))
        }
        SyncEngine(dbA, fake, repoA, clock) { hid }.push()

        // Fresh install of the same account.
        val dbB = newDb()
        val result = onboarding(dbB, prefix = "b").resolve(user)
        assertEquals(OnboardingResult.Adopted(hid), result)
        assertEquals(0, dbB.walletDao().getAll().size)
        assertEquals(1, dbB.memberDao().getAll().size)

        val repoB = EntryRepository(dbB, clock, SeqIds("b2"), user, { hid }, fixtureZone)
        SyncEngine(dbB, fake, repoB, clock) { hid }.syncOnce()

        assertEquals(dbA.walletDao().getAll().map { it.id }.sorted(), dbB.walletDao().getAll().map { it.id }.sorted())
        assertEquals(4, dbB.walletDao().getAll().size)
        assertEquals(dbA.categoryDao().getAll().map { it.id }.sorted(), dbB.categoryDao().getAll().map { it.id }.sorted())
        assertEquals(10, dbB.categoryDao().getAll().size)
        assertEquals(dbA.entryDao().getAll().map { it.id }.sorted(), dbB.entryDao().getAll().map { it.id }.sorted())
        assertEquals(3, dbB.entryDao().getAll().size)
    }

    @Test
    fun adoptResetsStaleCursors(): Unit = runBlocking {
        val db = newDb()
        db.syncStateDao().upsert(com.aditya.houseledger.data.entities.SyncStateEntity("sync.cursor.entries", "999999"))
        fake.createHousehold(RemoteHousehold("h1", "Home", "u1", listOf(RemoteMember("u1", "Aditya", 1, MemberRole.OWNER, 1)), 1))
        fake.writeUserProfile(UserProfile("u1", "Aditya", "h1", 1))
        assertIs<OnboardingResult.Adopted>(onboarding(db).resolve(user))
        assertEquals("0", db.syncStateDao().getByKey("sync.cursor.entries")?.value)
    }

    @Test
    fun existingLocalHouseholdIsKept(): Unit = runBlocking {
        val db = newDb()
        val hid = HouseholdBootstrap(db, clock, SeqIds()).ensure(user)
        val result = onboarding(db).resolve(user)
        assertEquals(OnboardingResult.Existing(hid), result)
        assertEquals(null, fake.readUserProfile("u1"))
        assertEquals(1, db.householdDao().getAll().size)
    }

    @Test
    fun profilePointingAtHouseholdUserIsNotIn(): Unit = runBlocking {
        fake.createHousehold(
            RemoteHousehold("hx", "Other home", "u9", listOf(RemoteMember("u9", "Zed", 1, MemberRole.OWNER, 1)), 1),
        )
        fake.writeUserProfile(UserProfile("u1", "Aditya", "hx", 1))
        val db = newDb()
        val result = onboarding(db).resolve(user)
        val created = assertIs<OnboardingResult.Created>(result)
        assertTrue(created.hid != "hx")
        assertEquals(listOf(created.hid), db.householdDao().getAll().map { it.id })
        assertEquals(created.hid, fake.readUserProfile("u1")?.householdId)
    }
}
