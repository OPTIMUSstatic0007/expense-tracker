package com.aditya.houseledger.android.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.core.SystemClock
import com.aditya.houseledger.core.UuidGenerator
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.configured
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.ledger.LedgerRepository
import com.aditya.houseledger.legacy.LegacyTransaction
import com.aditya.houseledger.onboarding.HOUSEHOLD_REGISTERED_KEY
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.Invite
import com.aditya.houseledger.sync.RemoteMember
import com.aditya.houseledger.sync.CloudError
import com.aditya.houseledger.sync.CloudStore
import com.aditya.houseledger.sync.PushOutcome
import com.aditya.houseledger.sync.RemoteDoc
import com.aditya.houseledger.sync.RemoteHousehold
import com.aditya.houseledger.sync.UserProfile
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Minimal CloudStore: pushes succeed (or throw), pulls are empty, the household doc always exists. */
internal class TestCloudStore : CloudStore {
    @Volatile var failPush = false
    @Volatile var removed = false
    @Volatile var pushes = 0

    override suspend fun push(
        hid: String, collection: CloudCollection, id: String, fields: JsonObject, remoteWins: (RemoteDoc) -> Boolean,
    ): PushOutcome {
        pushes++
        if (failPush) throw RuntimeException("offline")
        if (removed) throw CloudError.NotAMember()
        return PushOutcome.Written(pushes.toLong())
    }

    override suspend fun pullSince(hid: String, collection: CloudCollection, sinceMs: Long): List<RemoteDoc> = emptyList()
    override fun changes(hid: String): Flow<Unit> = emptyFlow()
    override suspend fun readHousehold(hid: String): RemoteHousehold? = RemoteHousehold(hid, "Home", "owner", emptyList(), 0L)
    override suspend fun createHousehold(h: RemoteHousehold) = Unit
    override suspend fun readUserProfile(uid: String): UserProfile? = null
    override suspend fun writeUserProfile(p: UserProfile) = Unit
    override suspend fun countLive(hid: String, collection: CloudCollection): Long = 0
    override suspend fun createInvite(invite: Invite): Boolean = true
    override suspend fun readInvite(code: String): Invite? = null
    override suspend fun deleteInvite(code: String) = Unit
    override suspend fun joinHousehold(hid: String, code: String, me: RemoteMember) = Unit
    override suspend fun removeMember(hid: String, uid: String) = Unit
    override suspend fun renameHousehold(hid: String, name: String) = Unit
    override suspend fun readLegacyTransactions(uid: String): List<LegacyTransaction> = emptyList()
}

internal class TestAuth(user: SignedInUser?) : AuthGateway {
    override val user = MutableStateFlow(user)
    override suspend fun signOut() { user.value = null }
}

@RunWith(AndroidJUnit4::class)
class SyncWorkerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "houseledger-syncworker-test.db"
    private val user = SignedInUser("syncworker-test", "Tester", null)
    private val cloud = TestCloudStore()
    private lateinit var sessions: SessionManager
    private lateinit var workManager: WorkManager

    @Before
    fun setUp() {
        cleanFiles()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        workManager = WorkManager.getInstance(context)
        val factory = DatabaseFactory(context)
        val pointsDir = File(context.filesDir, "restore_points_syncworker_test").also { it.mkdirs() }
        sessions = SessionManager { u ->
            val db = factory.builder(dbName).configured()
            AccountSession(
                u, db,
                EntryRepository(db, SystemClock, UuidGenerator, u, { db.householdDao().firstId() ?: error("no household yet") }),
                LedgerRepository(db),
                RestorePointManager(db, factory, pointsDir.path, SystemClock, UuidGenerator, TimeZone.currentSystemDefault()),
                HouseholdBootstrap(db, SystemClock, UuidGenerator), SystemClock, UuidGenerator, cloud,
            )
        }
    }

    @After
    fun tearDown() = runBlocking {
        sessions.signOut()
        cleanFiles()
    }

    private fun cleanFiles() {
        File(context.filesDir, "restore_points_syncworker_test").deleteRecursively()
        val path = context.getDatabasePath(dbName).path
        listOf("", "-wal", "-shm", "-journal").forEach { File(path + it).delete() }
    }

    private suspend fun addDirtyEntry(session: AccountSession) {
        val hid = session.bootstrap.ensure(session.user)
        // Stands in for onboarding's cloud registration, without which the engine refuses to sync.
        session.db.syncStateDao().upsert(SyncStateEntity(HOUSEHOLD_REGISTERED_KEY, hid))
        val wallet = session.db.walletDao().getAll().first()
        val category = session.db.categoryDao().getAll().first()
        session.entries.add(
            EntryDraft(
                kind = EntryKind.EXPENSE, amountPaise = 5_000, walletId = wallet.id,
                categoryId = category.id, occurredAt = SystemClock.nowMs(),
            ),
        )
    }

    private suspend fun dirtyTotal(session: AccountSession): Int =
        session.db.entryDao().observeDirtyCount().first() + session.db.walletDao().observeDirtyCount().first() +
            session.db.categoryDao().observeDirtyCount().first()

    private fun worker(auth: AuthGateway) = TestListenableWorkerBuilder<SyncWorker>(context)
        .setWorkerFactory(object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                SyncWorker(appContext, workerParameters, sessions, auth, SyncScheduler(workManager))
        })
        .build()

    @Test
    fun workerSyncsDirtyRows() = runBlocking {
        val session = sessions.signIn(user)
        addDirtyEntry(session)
        assertTrue(dirtyTotal(session) > 0)

        assertEquals(ListenableWorker.Result.success(), worker(TestAuth(user)).doWork())

        assertEquals(0, dirtyTotal(session))
        assertTrue(cloud.pushes > 0)
    }

    @Test
    fun workerWithoutSessionSucceedsAndDoesNothing() = runBlocking {
        val started = System.currentTimeMillis()
        assertEquals(ListenableWorker.Result.success(), worker(TestAuth(null)).doWork())
        assertTrue("no signed-in user must not wait", System.currentTimeMillis() - started < 5_000)
        assertEquals(0, cloud.pushes)
    }

    @Test
    fun workerWaitsForSessionRestoredAfterColdStart() = runBlocking {
        // Seed a dirty entry, then close the session: it is "not restored yet" when the worker starts.
        addDirtyEntry(sessions.signIn(user))
        sessions.signOut()
        // Firebase already knows the user, but SessionStarter has not opened the session yet.
        val opener = launch {
            delay(600)
            sessions.signIn(user)
        }
        assertEquals(ListenableWorker.Result.success(), worker(TestAuth(user)).doWork())
        opener.join()
        assertTrue("the worker must have synced once the session appeared", cloud.pushes > 0)
    }

    @Test
    fun failureSchedulesRetryWork() = runBlocking {
        val session = sessions.signIn(user)
        addDirtyEntry(session)
        cloud.failPush = true

        assertEquals(ListenableWorker.Result.success(), worker(TestAuth(user)).doWork())

        val infos = workManager.getWorkInfosForUniqueWork(SyncScheduler.RETRY_NAME).get()
        assertEquals(1, infos.size)
        assertEquals(WorkInfo.State.ENQUEUED, infos.single().state)
        val delayMs = infos.single().initialDelayMillis
        assertNotNull(delayMs)
        assertTrue("delay was $delayMs", delayMs in 15_000..31_000)
    }
}
