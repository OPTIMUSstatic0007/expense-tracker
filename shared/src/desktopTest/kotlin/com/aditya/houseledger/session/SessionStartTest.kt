package com.aditya.houseledger.session

import com.aditya.houseledger.backup.points.RestorePoint
import com.aditya.houseledger.backup.points.RestorePoints
import com.aditya.houseledger.legacy.LEGACY_FIRST_IMPORT_KEY
import com.aditya.houseledger.legacy.LegacyImporter
import com.aditya.houseledger.legacy.LegacyTransaction
import com.aditya.houseledger.onboarding.HouseholdOnboarding
import com.aditya.houseledger.onboarding.LegacyImportFlow
import com.aditya.houseledger.onboarding.registeredHouseholdId
import com.aditya.houseledger.sync.CloudStore
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.sync.FakeOp
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.SeqIds
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeAuth : AuthGateway {
    val state = MutableStateFlow<SignedInUser?>(null)
    override val user: StateFlow<SignedInUser?> = state
    override suspend fun signOut() { state.value = null }
}

class SessionStartTest {
    private val dir: File = Files.createTempDirectory("session-start").toFile()
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val fake = FakeCloudStore { clock.now }
    private val auth = FakeAuth()
    private val job = Job()
    private val scope = CoroutineScope(job + Dispatchers.Default)
    private val a = SignedInUser("uA", "Asha", "a@example.com")
    private val b = SignedInUser("uB", "Bala", null)
    private var cloud: CloudStore = fake

    @AfterTest fun tearDown() {
        runBlocking { job.cancelAndJoin() } // a restore point must not be mid-VACUUM when the database closes
        runBlocking { sessions.signOut() }
        dir.deleteRecursively()
    }

    private val sessions = testSessionManager(dir, clock, fake)

    private fun starter(cloudStore: CloudStore = cloud) = SessionStarter(
        auth, sessions,
        onboarding = { s -> HouseholdOnboarding(s.db, cloudStore, s.bootstrap, clock) },
        importFlow = { s ->
            LegacyImportFlow(cloudStore, {
                val hid = runBlocking { s.db.householdDao().firstId()!! }
                LegacyImporter(s.db, s.entries, s.bootstrap, s.points, hid, s.user.uid, fixtureZone, clock, SeqIds("imp"), s.user)
            }, s.db)
        },
    ).also { it.start(scope) }

    private suspend fun await(what: String, cond: suspend () -> Boolean) {
        withTimeout(15_000) { while (!cond()) delay(20) }
    }

    private fun legacyTx(id: String) = LegacyTransaction(id, 100.0, "Debit", "Groceries", "", noonIst("2026-11-02"), noonIst("2026-11-02"), false)

    @Test
    fun signInOpensSessionOnboardsSyncsAndImportsOnce(): Unit = runBlocking {
        fake.legacy["uA"] = listOf(legacyTx("t1"), legacyTx("t2"))
        starter()
        auth.state.value = a
        await("imported") { sessions.current.value?.db?.syncStateDao()?.getByKey(LEGACY_FIRST_IMPORT_KEY) != null }
        val s = assertNotNull(sessions.current.value)
        assertEquals("uA", s.user.uid)
        val hid = s.db.householdDao().firstId()!!
        assertNotNull(fake.household(hid))
        assertEquals("uA", s.db.entryDao().getById("t1")!!.createdBy)
        // The second sync pushes the imported rows.
        await("pushed") { fake.writes.map { it.id }.containsAll(listOf("t1", "t2")) }
        val writesAfterFirst = fake.writes.size
        assertTrue(writesAfterFirst > 0)

        // Process restart: same user emitted again, the import must not run twice.
        auth.state.value = null
        await("closed") { sessions.current.value == null }
        auth.state.value = a
        await("reopened") { sessions.current.value != null }
        delay(300)
        val again = sessions.current.value!!
        assertEquals(2, again.db.entryDao().getAll().count { it.id.startsWith("t") })
        assertEquals(writesAfterFirst, fake.writes.size)
    }

    @Test
    fun signOutClosesSessionKeepsFile(): Unit = runBlocking {
        starter()
        auth.state.value = a
        await("open") { sessions.current.value != null }
        auth.state.value = null
        await("closed") { sessions.current.value == null }
        assertTrue(File(dir, "houseledger-uA.db").exists())
    }

    @Test
    fun switchingUserSwitchesSessions(): Unit = runBlocking {
        starter()
        auth.state.value = a
        await("A") { sessions.current.value?.user?.uid == "uA" }
        auth.state.value = b
        await("B") { sessions.current.value?.user?.uid == "uB" && sessions.current.value?.db?.householdDao()?.firstId() != null }
        assertTrue(File(dir, "houseledger-uA.db").exists())
    }

    @Test
    fun onboardingFailureKeepsUserSignedInAndRecordsError(): Unit = runBlocking {
        fake.offline = true
        val st = starter()
        auth.state.value = a
        await("error") { st.lastError.value != null }
        assertEquals("uA", sessions.current.value?.user?.uid)
        assertEquals("uA", auth.user.value?.uid)
    }

    @Test
    fun retryAfterFailedOnboardingCreatesHouseholdAndClearsError(): Unit = runBlocking {
        fake.offline = true
        val st = starter()
        auth.state.value = a
        await("error") { st.lastError.value != null }
        // The profile read failed, so onboarding itself failed: no household anywhere yet.
        assertNull(sessions.current.value!!.db.householdDao().firstId())
        assertNull(fake.profile("uA"))
        fake.offline = false
        st.retry()
        val s = assertNotNull(sessions.current.value)
        val hid = assertNotNull(s.db.householdDao().firstId())
        assertNotNull(fake.household(hid))
        assertEquals(hid, fake.profile("uA")?.householdId)
        assertEquals(hid, s.db.registeredHouseholdId())
        assertNull(st.lastError.value)
    }

    @Test
    fun retryAfterRejectedCloudCreateRegistersAndPushes(): Unit = runBlocking {
        fake.failNextOp(FakeOp.CREATE_HOUSEHOLD, IllegalStateException("PERMISSION_DENIED"))
        val st = starter()
        auth.state.value = a
        await("error") { st.lastError.value != null }
        val s = assertNotNull(sessions.current.value)
        val hid = assertNotNull(s.db.householdDao().firstId())
        assertNull(fake.household(hid))
        assertNull(s.db.registeredHouseholdId())
        assertTrue(fake.writes.isEmpty())

        st.retry()
        assertNull(st.lastError.value)
        assertEquals("uA", fake.household(hid)?.ownerUid)
        assertEquals(hid, fake.profile("uA")?.householdId)
        assertEquals(hid, s.db.registeredHouseholdId())
        // The defaults pushed once the household was registered.
        assertEquals(14, fake.writes.count { it.hid == hid })
    }

    @Test
    fun retryWhenSignedOutDoesNothing(): Unit = runBlocking {
        val st = starter()
        st.retry()
        assertNull(sessions.current.value)
        assertNull(st.lastError.value)
    }

    @Test
    fun unsafeUidIsRefused(): Unit = runBlocking {
        val st = starter()
        auth.state.value = SignedInUser("../evil", "X", null)
        await("error") { st.lastError.value != null }
        assertNull(sessions.current.value)
        assertTrue(dir.listFiles()!!.none { it.name.contains("evil") })
        // a later good user recovers and clears the error
        auth.state.value = a
        await("open") { sessions.current.value?.user?.uid == "uA" }
        await("cleared") { st.lastError.value == null }
    }

    @Test
    fun signInCreatesDailyRestorePoint(): Unit = runBlocking {
        starter()
        auth.state.value = a
        await("point") { sessions.current.value?.points?.list()?.isNotEmpty() == true }
    }

    @Test
    fun dailyPointFailureStillOnboardsAndImports(): Unit = runBlocking {
        fake.legacy["uA"] = listOf(legacyTx("t1"))
        val real = testSessionManager(dir, clock, fake)
        val failing = SessionManager { u ->
            val s = real.signIn(u)
            AccountSession(
                s.user, s.db, s.entries, s.ledger,
                object : RestorePoints by s.points {
                    override suspend fun createDailyIfMissing(): RestorePoint? = throw IllegalStateException("disk full")
                },
                s.bootstrap, s.clock, s.ids, fake,
            )
        }
        val st = SessionStarter(
            auth, failing,
            onboarding = { s -> HouseholdOnboarding(s.db, fake, s.bootstrap, clock) },
            importFlow = { s ->
                LegacyImportFlow(fake, {
                    val hid = runBlocking { s.db.householdDao().firstId()!! }
                    LegacyImporter(s.db, s.entries, s.bootstrap, s.points, hid, s.user.uid, fixtureZone, clock, SeqIds("imp"), s.user)
                }, s.db)
            },
        )
        st.start(scope)
        auth.state.value = a
        await("imported") { failing.current.value?.db?.syncStateDao()?.getByKey(LEGACY_FIRST_IMPORT_KEY) != null }
        assertTrue(st.lastError.value!!.contains("disk full"))
        assertNotNull(failing.current.value!!.db.householdDao().firstId())
        runBlocking { failing.signOut(); real.signOut() }
    }

    @Test
    fun uidSafetyRule() {
        assertTrue(isSafeUid("abcDEF123_-"))
        assertTrue(!isSafeUid(""))
        assertTrue(!isSafeUid("a/b"))
        assertTrue(!isSafeUid("a.b"))
        assertTrue(!isSafeUid("x".repeat(129)))
        assertTrue(isSafeUid("x".repeat(128)))
    }

    @Test
    fun phaseFollowsSignInAndSignOut(): Unit = runBlocking {
        val st = starter()
        assertEquals(StartPhase.SignedOut, st.phase.value)
        auth.state.value = a
        await("open") { st.phase.value == StartPhase.Open }
        auth.state.value = null
        await("signed out") { st.phase.value == StartPhase.SignedOut }
    }

    @Test
    fun aFailedOpenIsOpenFailedWithTheUidAndRetryRecovers(): Unit = runBlocking {
        var failing = true
        val real = testSessionManager(dir, clock, fake)
        val flaky = SessionManager { u -> if (failing) throw IllegalStateException("db corrupt") else real.signIn(u) }
        val st = SessionStarter(
            auth, flaky,
            onboarding = { s -> HouseholdOnboarding(s.db, fake, s.bootstrap, clock) },
            importFlow = { s -> LegacyImportFlow(fake, { error("no import") }, s.db) },
        )
        st.start(scope)
        auth.state.value = a
        await("failed") { st.phase.value is StartPhase.OpenFailed }
        val failed = st.phase.value as StartPhase.OpenFailed
        assertEquals("uA", failed.uid)
        assertTrue(failed.message.contains("db corrupt"))
        assertNull(flaky.current.value)

        failing = false
        st.retry()
        assertEquals(StartPhase.Open, st.phase.value)
        runBlocking { real.signOut() }
    }

    @Test
    fun aLaterFailingStepKeepsThePhaseOpen(): Unit = runBlocking {
        fake.offline = true
        val st = starter()
        auth.state.value = a
        await("error") { st.lastError.value != null }
        assertEquals(StartPhase.Open, st.phase.value)
    }
}
