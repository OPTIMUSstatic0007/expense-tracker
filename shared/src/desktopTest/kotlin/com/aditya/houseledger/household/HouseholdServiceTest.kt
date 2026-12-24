package com.aditya.houseledger.household

import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.WalletEntity
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.onboarding.HouseholdOnboarding
import com.aditya.houseledger.onboarding.registeredHouseholdId
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.testSessionManager
import com.aditya.houseledger.sync.CloudError
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.sync.FakeOp
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Two people, each with their own phone, on one cloud that keeps outsiders out. */
class HouseholdServiceTest {
    private val dir = Files.createTempDirectory("household-test").toFile()
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val cloud = FakeCloudStore { clock.now }
    private val managers = mutableListOf<SessionManager>()
    private var next = 0
    private val random: (Int) -> Int = { bound -> (next++ * 7) % bound }

    @AfterTest fun tearDown() {
        runBlocking { managers.forEach { it.signOut() } }
        dir.deleteRecursively()
    }

    private suspend fun person(uid: String, name: String): AccountSession {
        val manager = testSessionManager(dir, clock, cloud.asUser(uid)).also { managers += it }
        return manager.signIn(SignedInUser(uid, name, null)).also {
            HouseholdOnboarding(it.db, it.cloud, it.bootstrap, clock).resolve(it.user)
            it.engine.syncOnce()
        }
    }

    private fun service(s: AccountSession) = HouseholdService(s, random, fixtureZone)
    private suspend fun AccountSession.wallet(name: String) = db.walletDao().getAll().single { it.name == name && it.sync.deletedAt == null }
    private suspend fun AccountSession.category(name: String) = db.categoryDao().getAll().single { it.name == name && it.sync.deletedAt == null }
    private suspend fun AccountSession.spend(paise: Long, wallet: String = "Cash", category: String = "Groceries"): String {
        val time = this@HouseholdServiceTest.clock
        time.now += 1_000
        return entries.add(EntryDraft(EntryKind.EXPENSE, paise, wallet(wallet).id, categoryId = category(category).id, occurredAt = time.now))
    }
    private suspend fun AccountSession.byCategory(): Map<String, Long> {
        val names = db.categoryDao().getAll().associate { it.id to it.name }
        return db.ledgerDao().categorySpend("2000-01-01", "2100-01-01").associate { names.getValue(it.categoryId) to it.totalPaise }
    }
    private suspend fun AccountSession.hid() = db.householdDao().firstId()!!
    private suspend fun AccountSession.live() = db.entryDao().getAll().filter { it.sync.deletedAt == null }

    /** B with 12 entries over Cash and their own HDFC wallet, in Groceries and their own Pets category. */
    private suspend fun busyB(): AccountSession = person("uB", "Bina").also { b ->
        b.db.walletDao().upsert(WalletEntity("hdfc", b.hid(), "HDFC", WalletKind.BANK, 1_000, 9, false, SyncMeta(clock.now, "uB", dirty = true)))
        b.db.categoryDao().upsert(CategoryEntity("pets", b.hid(), "Pets", "x", CategoryKind.EXPENSE, 20, false, SyncMeta(clock.now, "uB", dirty = true)))
        repeat(12) { i -> b.spend(100L * (i + 1), if (i % 2 == 0) "Cash" else "HDFC", if (i % 3 == 0) "Pets" else "Groceries") }
    }

    @Test
    fun inviteJoinSyncsBothWays(): Unit = runBlocking {
        val a = person("uA", "Asha")
        val fromA = a.spend(5_000)
        a.engine.syncOnce()
        val b = person("uB", "Bina")
        val invite = service(a).invite()
        assertEquals(clock.now + INVITE_VALID_MS, invite.expiresAt)

        assertEquals(JoinPreview("Asha's home", "Asha", 0, false), service(b).previewJoin(invite.code))
        service(b).join(invite.code, JoinMode.MOVE_EMPTY)

        assertEquals(a.hid(), b.hid())
        assertEquals(listOf(fromA), b.live().map { it.id })
        assertEquals(a.hid(), cloud.profile("uB")?.householdId)
        assertEquals(a.hid(), b.db.registeredHouseholdId())
        // Nothing of the empty household came along.
        assertEquals(a.db.walletDao().getAll().map { it.id }.toSet(), b.db.walletDao().getAll().map { it.id }.toSet())

        val fromB = b.spend(700)
        b.engine.syncOnce()
        a.engine.syncOnce()
        val seen = assertNotNull(a.db.entryDao().getById(fromB))
        val author = assertNotNull(a.db.memberDao().getById(a.hid(), seen.createdBy))
        assertEquals("Bina" to MemberRole.MEMBER, author.displayName to author.role)
        assertTrue(author.colour != a.db.memberDao().getById(a.hid(), "uA")!!.colour)
    }

    @Test
    fun joinWithEntriesMergesAll(): Unit = runBlocking {
        val a = person("uA", "Asha")
        a.spend(9_900)
        a.engine.syncOnce()
        val b = busyB()
        val before = b.byCategory()
        val ids = b.live().map { it.id }.toSet()
        val balance = b.db.ledgerDao().totalBalance()
        val oldHome = b.hid()
        val invite = service(a).invite()
        assertEquals(12, service(b).previewJoin(invite.code).myLiveEntries)

        service(b).join(invite.code, JoinMode.MERGE)
        a.engine.syncOnce()

        val cash = a.wallet("Cash").id
        for (s in listOf(a, b)) {
            assertEquals(13, s.live().size)
            assertTrue(s.live().map { it.id }.containsAll(ids))
            assertEquals(1, s.db.walletDao().getAll().count { it.name == "Cash" })
            assertEquals(1, s.db.walletDao().getAll().count { it.name == "HDFC" })
            assertEquals(1, s.db.categoryDao().getAll().count { it.name == "Pets" })
            assertEquals(6, s.live().count { it.walletId == cash && it.id in ids })
            assertEquals(balance - 9_900, s.db.ledgerDao().totalBalance())
            assertEquals(before.getValue("Pets"), s.byCategory().getValue("Pets"))
            assertEquals(before.getValue("Groceries") + 9_900, s.byCategory().getValue("Groceries"))
        }
        assertEquals(0, b.db.entryDao().getDirty().size)
        // What was left behind is still in the cloud and in a restore point.
        assertEquals(12, cloud.countLive(oldHome, com.aditya.houseledger.sync.CloudCollection.ENTRIES))
        assertTrue(b.points.list().any { it.label == "before joining Asha's home" })
    }

    @Test
    fun moveEmptyRefusedWithEntries(): Unit = runBlocking {
        val a = person("uA", "Asha")
        val b = person("uB", "Bina")
        b.spend(100)
        val code = service(a).invite().code
        val home = b.hid()
        assertFailsWith<InvalidEntry> { service(b).join(code, JoinMode.MOVE_EMPTY) }
        assertEquals(home, b.hid())
        assertEquals(1, cloud.household(a.hid())!!.members.size)
    }

    @Test
    fun failedJoinChangesNothing(): Unit = runBlocking {
        val a = person("uA", "Asha")
        val b = busyB()
        val code = service(a).invite().code
        val home = b.hid()
        b.engine.syncOnce()
        val before = listOf(b.db.entryDao().getAll(), b.db.walletDao().getAll(), b.db.categoryDao().getAll(), b.db.memberDao().getAll())
        cloud.failNextOp(FakeOp.JOIN, RuntimeException("connection lost"))

        assertFailsWith<RuntimeException> { service(b).join(code, JoinMode.MERGE) }

        assertEquals(home, b.hid())
        assertEquals(before, listOf(b.db.entryDao().getAll(), b.db.walletDao().getAll(), b.db.categoryDao().getAll(), b.db.memberDao().getAll()))
        assertEquals(home, cloud.profile("uB")?.householdId)
        assertEquals(home, b.db.registeredHouseholdId())
    }

    @Test
    fun aJoinCutOffHalfWayKeepsEverythingAndCanBeRepeated(): Unit = runBlocking {
        val a = person("uA", "Asha")
        val b = busyB()
        val code = service(a).invite().code
        // Cut off after the phone has switched, while the profile is written.
        cloud.failNextOp(FakeOp.WRITE_PROFILE, RuntimeException("connection lost"))
        assertFailsWith<HalfDone> { service(b).join(code, JoinMode.MERGE) }
        assertEquals(12, b.live().size)
        assertNull(b.db.registeredHouseholdId())

        service(b).join(code, JoinMode.MERGE)
        a.engine.syncOnce()
        assertEquals(12, b.live().size)
        assertEquals(12, a.live().size)
        assertEquals(a.hid(), cloud.profile("uB")?.householdId)
    }

    @Test
    fun removedMemberSeesRemovedScreenAndKeepsData(): Unit = runBlocking {
        val a = person("uA", "Asha")
        val b = busyB()
        val invite = service(a).invite()
        service(b).join(invite.code, JoinMode.MERGE)
        val shared = a.hid()
        service(a).removeMember("uB")
        assertEquals(listOf("uA"), a.db.memberDao().getAll().map { it.uid })
        val late = b.spend(333)

        assertFailsWith<CloudError.NotAMember> { b.engine.syncOnce() }
        assertEquals(true, b.membershipLost.value)
        assertEquals(13, b.live().size)
        assertEquals(emptyList(), b.db.syncFailureDao().getAll())
        // The code they came in with is no way back.
        assertFailsWith<CloudError.InviteNotFound> { service(b).previewJoin(invite.code) }

        val balance = b.db.ledgerDao().totalBalance()
        val spent = b.byCategory()
        service(b).startOwn()

        assertEquals(false, b.membershipLost.value)
        assertTrue(b.hid() != shared)
        assertEquals("uB", b.db.householdDao().getById(b.hid())!!.ownerUid)
        assertEquals(13, b.live().size)
        assertTrue(b.live().any { it.id == late })
        assertEquals(balance, b.db.ledgerDao().totalBalance())
        assertEquals(spent, b.byCategory())
        assertEquals(b.hid(), cloud.profile("uB")?.householdId)
        assertEquals(13, cloud.countLive(b.hid(), com.aditya.houseledger.sync.CloudCollection.ENTRIES))
        assertEquals(0, b.db.entryDao().getDirty().size)
    }

    @Test
    fun startOwnWithoutAConnectionChangesNothing(): Unit = runBlocking {
        val b = person("uB", "Bina")
        b.spend(100)
        val home = b.hid()
        cloud.offline = true
        assertFailsWith<RuntimeException> { service(b).startOwn() }
        cloud.offline = false
        assertEquals(home, b.hid())
        assertEquals(1, b.live().size)
    }

    @Test
    fun codesThatDoNotWork(): Unit = runBlocking {
        val a = person("uA", "Asha")
        val b = person("uB", "Bina")
        val code = service(a).invite().code
        assertFailsWith<CloudError.InviteNotFound> { service(b).previewJoin("ZZZZZZ") }
        assertFailsWith<InvalidEntry> { service(a).previewJoin(code) }
        clock.now += INVITE_VALID_MS
        assertFailsWith<CloudError.InviteExpired> { service(b).previewJoin(code) }
        assertFailsWith<CloudError.InviteExpired> { service(b).join(code, JoinMode.MOVE_EMPTY) }
    }

    @Test
    fun aTakenCodeIsReplacedByAnother(): Unit = runBlocking {
        val a = person("uA", "Asha")
        val first = service(a).invite().code
        next = 0
        val second = service(a).invite().code
        assertTrue(first != second && second.length == InviteCodes.LENGTH)
    }

    @Test
    fun ownersDoNotLeavePeopleBehindAndMembersDoNotManage(): Unit = runBlocking {
        val a = person("uA", "Asha")
        val b = person("uB", "Bina")
        val c = person("uC", "Chitra")
        service(b).join(service(a).invite().code, JoinMode.MOVE_EMPTY)
        a.engine.syncOnce()
        val other = service(c).invite().code
        assertFailsWith<InvalidEntry> { service(a).previewJoin(other) }
        assertFailsWith<InvalidEntry> { service(b).invite() }
        assertFailsWith<InvalidEntry> { service(b).rename("Mine") }
        assertFailsWith<InvalidEntry> { service(b).removeMember("uA") }
        service(a).rename("  Our flat ")
        b.engine.syncOnce()
        assertEquals("Our flat", b.db.householdDao().getById(b.hid())!!.name)
    }
}
