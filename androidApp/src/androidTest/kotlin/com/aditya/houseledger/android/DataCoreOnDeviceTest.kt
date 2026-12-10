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
import com.aditya.houseledger.core.CurrentUser
import com.aditya.houseledger.core.SystemClock
import com.aditya.houseledger.core.UuidGenerator
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.configured
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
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
    private val user = object : CurrentUser {
        override val uid = "ondevice-test"
        override val displayName = "Tester"
    }
    private lateinit var pointsDir: File
    private lateinit var factory: DatabaseFactory
    private lateinit var db: HouseLedgerDatabase

    @Before
    fun setUp() {
        cleanFiles()
        pointsDir = File(context.filesDir, "restore_points_ondevice_test").also { it.mkdirs() }
        factory = DatabaseFactory(context)
        db = factory.builder(dbName).configured()
    }

    @After
    fun tearDown() {
        db.close()
        cleanFiles()
    }

    private fun cleanFiles() {
        File(context.filesDir, "restore_points_ondevice_test").deleteRecursively()
        val path = context.getDatabasePath(dbName).path
        listOf("", "-wal", "-shm", "-journal").forEach { File(path + it).delete() }
    }

    private fun manager() = RestorePointManager(
        db, factory, pointsDir.path, SystemClock, UuidGenerator, TimeZone.currentSystemDefault(),
    )

    private suspend fun repoWithOneExpense(): EntryRepository {
        val householdId = HouseholdBootstrap(db, SystemClock, UuidGenerator).ensure(user)
        val repo = EntryRepository(db, SystemClock, UuidGenerator, user, { householdId })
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

    @Test
    fun maintenanceWorkerSucceeds() = runBlocking {
        val repo = repoWithOneExpense()
        val manager = manager()
        val worker = TestListenableWorkerBuilder<DailyMaintenanceWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                    DailyMaintenanceWorker(appContext, workerParameters, manager, repo)
            })
            .build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
        assertEquals(1, manager.list().size)
    }
}
