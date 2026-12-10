package com.aditya.houseledger.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.aditya.houseledger.android.work.DailyMaintenanceWorker
import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.android.cloud.UnconfiguredCloudStore
import com.aditya.houseledger.core.SystemClock
import com.aditya.houseledger.core.UuidGenerator
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.configured
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.ledger.LedgerRepository
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SignedInUser
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DataCoreOnDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "houseledger-ondevice-test.db"
    private lateinit var pointsDir: File
    private lateinit var sessions: SessionManager
    private lateinit var session: AccountSession

    @Before
    fun setUp() = runBlocking {
        cleanFiles()
        pointsDir = File(context.filesDir, "restore_points_ondevice_test").also { it.mkdirs() }
        val factory = DatabaseFactory(context)
        sessions = SessionManager { u ->
            val db = factory.builder(dbName).configured()
            AccountSession(
                u, db,
                EntryRepository(db, SystemClock, UuidGenerator, u, { db.householdDao().firstId() ?: error("no household yet") }),
                LedgerRepository(db),
                RestorePointManager(db, factory, pointsDir.path, SystemClock, UuidGenerator, TimeZone.currentSystemDefault()),
                HouseholdBootstrap(db, SystemClock, UuidGenerator), SystemClock, UuidGenerator,
                UnconfiguredCloudStore(),
            )
        }
        session = sessions.signIn(SignedInUser("ondevice-test", "Tester", null))
        Unit
    }

    @After
    fun tearDown() = runBlocking {
        sessions.signOut()
        cleanFiles()
    }

    private fun cleanFiles() {
        File(context.filesDir, "restore_points_ondevice_test").deleteRecursively()
        val path = context.getDatabasePath(dbName).path
        listOf("", "-wal", "-shm", "-journal").forEach { File(path + it).delete() }
    }

    private fun manager() = session.points

    private suspend fun repoWithOneExpense(): EntryRepository {
        val db = session.db
        session.bootstrap.ensure(session.user)
        val repo = session.entries
        val wallet = db.walletDao().getAll().first()
        val category = db.categoryDao().getAll().first()
        repo.add(
            EntryDraft(
                kind = EntryKind.EXPENSE, amountPaise = 12_500, walletId = wallet.id,
                categoryId = category.id, occurredAt = SystemClock.nowMs(),
            ),
        )
        return repo
    }

    @Test
    fun createsDbAddsEntryAndHealthyPoint() = runBlocking {
        repoWithOneExpense()
        val point = manager().create(PointKind.SCHEDULED, "test")
        assertTrue(point.healthy)
        val file = File(pointsDir, point.fileName)
        assertTrue(file.exists())
        val copy = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            copy.rawQuery("SELECT COUNT(*) FROM entries", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
        } finally {
            copy.close()
        }
    }

    private val noUser = object : com.aditya.houseledger.session.AuthGateway {
        override val user = kotlinx.coroutines.flow.MutableStateFlow<SignedInUser?>(null)
        override suspend fun signOut() = Unit
    }

    @Test
    fun maintenanceWorkerSucceeds() = runBlocking {
        repoWithOneExpense()
        val manager = manager()
        val worker = TestListenableWorkerBuilder<DailyMaintenanceWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                    DailyMaintenanceWorker(appContext, workerParameters, sessions, noUser)
            })
            .build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
        assertEquals(1, manager.list().size)
    }
}
