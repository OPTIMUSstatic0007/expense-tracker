package com.aditya.houseledger.onboarding

import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.backup.points.RestorePoint
import com.aditya.houseledger.backup.points.RestorePoints
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.ledger.LedgerRepository
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.sync.CloudStore
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.sync.FakeOp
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
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private object NoRestorePoints : RestorePoints {
    override suspend fun create(kind: PointKind, label: String): RestorePoint = error("unused")
    override suspend fun list(): List<RestorePoint> = emptyList()
    override suspend fun createDailyIfMissing(): RestorePoint? = null
    override suspend fun prune(): List<RestorePoint> = emptyList()
}

class HouseholdOnboardingTest {
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val fake = FakeCloudStore { clock.now }
    private val user = SignedInUser("u1", "Aditya", "a@example.com")
    private val dbs = mutableListOf<HouseLedgerDatabase>()

    @AfterTest fun tearDown() { dbs.forEach { it.close() } }

    private fun newDb(): HouseLedgerDatabase = testDb().also { dbs += it }

    private fun session(db: HouseLedgerDatabase) = AccountSession(
        user, db, EntryRepository(db, clock, SeqIds("e"), user, { db.householdDao().firstId()!! }, fixtureZone),
        LedgerRepository(db), NoRestorePoints, HouseholdBootstrap(db, clock, SeqIds("s")), clock, SeqIds("s"), fake,
    )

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
    fun existingRegisteredHouseholdIsKeptWithoutCloudWrites(): Unit = runBlocking {
        val db = newDb()
        val hid = assertIs<OnboardingResult.Created>(onboarding(db).resolve(user)).hid
        fake.failNextOp(FakeOp.CREATE_HOUSEHOLD, IllegalStateException("must not be called"))
        fake.failNextOp(FakeOp.WRITE_PROFILE, IllegalStateException("must not be called"))
        assertEquals(OnboardingResult.Existing(hid), onboarding(db).resolve(user))
        assertEquals(1, db.householdDao().getAll().size)
        assertEquals(hid, db.registeredHouseholdId())
    }

    @Test
    fun existingUnregisteredHouseholdGetsRegistered(): Unit = runBlocking {
        // A local household from a run that never reached the cloud.
        val db = newDb()
        val hid = HouseholdBootstrap(db, clock, SeqIds()).ensure(user)
        assertNull(db.registeredHouseholdId())
        assertEquals(OnboardingResult.Existing(hid), onboarding(db).resolve(user))
        assertEquals(hid, fake.profile("u1")?.householdId)
        assertEquals("u1", fake.household(hid)?.ownerUid)
        assertEquals(hid, db.registeredHouseholdId())
        assertEquals(1, db.householdDao().getAll().size)
    }

    @Test
    fun createHouseholdFailsThenRetryRegisters(): Unit = runBlocking {
        val db = newDb()
        fake.failNextOp(FakeOp.CREATE_HOUSEHOLD, IllegalStateException("PERMISSION_DENIED"))
        assertFailsWith<IllegalStateException> { onboarding(db).resolve(user) }
        val hid = assertNotNull(db.householdDao().firstId())
        assertNull(fake.household(hid))
        assertNull(fake.profile("u1"))
        assertNull(db.registeredHouseholdId())
        // Nothing may push to a household the cloud does not have.
        assertFailsWith<HouseholdNotRegisteredException> { session(db).engine.syncOnce() }
        assertTrue(fake.writes.isEmpty())

        assertEquals(OnboardingResult.Existing(hid), onboarding(db).resolve(user))
        assertEquals(listOf("u1"), assertNotNull(fake.household(hid)).members.map { it.uid })
        assertEquals(hid, fake.profile("u1")?.householdId)
        assertEquals(hid, db.registeredHouseholdId())
        assertEquals(1, db.householdDao().getAll().size)
        assertEquals(4, db.walletDao().getAll().size)

        session(db).engine.syncOnce()
        assertEquals(14, fake.writes.size)
    }

    @Test
    fun profileWriteFailsThenRetryRegisters(): Unit = runBlocking {
        val db = newDb()
        fake.failNextOp(FakeOp.WRITE_PROFILE, RuntimeException("network"))
        assertFailsWith<RuntimeException> { onboarding(db).resolve(user) }
        val hid = assertNotNull(db.householdDao().firstId())
        assertNotNull(fake.household(hid))
        assertNull(fake.profile("u1"))
        assertNull(db.registeredHouseholdId())

        // The repeat create of the existing household doc is a merge and must succeed.
        assertEquals(OnboardingResult.Existing(hid), onboarding(db).resolve(user))
        assertEquals(hid, fake.profile("u1")?.householdId)
        assertEquals(listOf("u1"), assertNotNull(fake.household(hid)).members.map { it.uid })
        assertEquals(hid, db.registeredHouseholdId())

        // A reinstall now adopts the same household instead of creating a second one.
        val other = newDb()
        assertEquals(OnboardingResult.Adopted(hid), onboarding(other, prefix = "b").resolve(user))
    }

    @Test
    fun offlineFirstSignInCreatesNothingAnywhere(): Unit = runBlocking {
        val db = newDb()
        fake.offline = true
        assertFailsWith<RuntimeException> { onboarding(db).resolve(user) }
        assertNull(db.householdDao().firstId())
        fake.offline = false
        val created = assertIs<OnboardingResult.Created>(onboarding(db).resolve(user))
        assertEquals(created.hid, db.registeredHouseholdId())
    }

    @Test
    fun adoptMarksHouseholdRegistered(): Unit = runBlocking {
        fake.createHousehold(RemoteHousehold("h1", "Home", "u1", listOf(RemoteMember("u1", "Aditya", 1, MemberRole.OWNER, 1)), 1))
        fake.writeUserProfile(UserProfile("u1", "Aditya", "h1", 1))
        val db = newDb()
        assertIs<OnboardingResult.Adopted>(onboarding(db).resolve(user))
        assertEquals("h1", db.registeredHouseholdId())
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
