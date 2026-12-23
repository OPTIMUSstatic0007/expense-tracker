package com.aditya.houseledger.android.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.aditya.houseledger.backup.file.JvmBackupFiles
import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.core.SystemClock
import com.aditya.houseledger.core.UuidGenerator
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.RecurringMode
import com.aditya.houseledger.data.configured
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.ledger.LedgerRepository
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.platform.NoNotifier
import com.aditya.houseledger.recurring.RecurringDraft
import com.aditya.houseledger.recurring.RecurringRepository
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SignedInUser
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The daily worker, and the answers from a notification, on a real database. */
@RunWith(AndroidJUnit4::class)
class RecurringWorkerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "houseledger-recurring-test.db"
    private val user = SignedInUser("recurring-test", "Tester", null)
    private val pointsDir = File(context.filesDir, "restore_points_recurring_test")
    private val today = LocalDate.parse(toOccurredDate(System.currentTimeMillis()))
    private lateinit var sessions: SessionManager

    @Before
    fun setUp() {
        cleanFiles()
        pointsDir.mkdirs()
        val factory = DatabaseFactory(context)
        sessions = SessionManager { u ->
            val db = factory.builder(dbName).configured()
            val points = RestorePointManager(db, factory, pointsDir.path, SystemClock, UuidGenerator, TimeZone.currentSystemDefault())
            AccountSession(
                u, db,
                EntryRepository(db, SystemClock, UuidGenerator, u, { db.householdDao().firstId() ?: error("no household yet") }),
                LedgerRepository(db), points,
                HouseholdBootstrap(db, SystemClock, UuidGenerator), SystemClock, UuidGenerator, TestCloudStore(),
                backupFiles = JvmBackupFiles(db, points, SystemClock, "test", iterations = 1_000),
            )
        }
    }

    @After
    fun tearDown() = runBlocking {
        sessions.signOut()
        cleanFiles()
    }

    private fun cleanFiles() {
        pointsDir.deleteRecursively()
        val path = context.getDatabasePath(dbName).path
        listOf("", "-wal", "-shm", "-journal").forEach { File(path + it).delete() }
    }

    private suspend fun rule(mode: RecurringMode): Pair<AccountSession, String> {
        val session = sessions.signIn(user)
        session.bootstrap.ensure(user)
        val draft = RecurringDraft(
            amountPaise = 1_500_000, walletId = session.db.walletDao().getAll().first().id,
            categoryId = session.db.categoryDao().getAll().first().id, payee = "Rent", day = today.dayOfMonth, mode = mode,
        )
        return session to RecurringRepository(session).add(draft, today)
    }

    private fun worker(signedIn: SignedInUser?, input: Data = Data.EMPTY) = TestListenableWorkerBuilder<RecurringWorker>(context)
        .setInputData(input)
        .setWorkerFactory(object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                RecurringWorker(appContext, workerParameters, sessions, TestAuth(signedIn), NoNotifier)
        })
        .build()

    @Test
    fun workerRunsMaterializer() = runBlocking {
        val (session, id) = rule(RecurringMode.AUTO)
        repeat(2) { assertEquals(ListenableWorker.Result.success(), worker(user).doWork()) }
        assertEquals("$id:${today.toString().take(7)}", session.db.entryDao().getAll().single().id)
    }

    @Test
    fun notificationAnswerAddsTheEntryOnce() = runBlocking {
        val (session, id) = rule(RecurringMode.ASK)
        assertEquals(ListenableWorker.Result.success(), worker(user).doWork())
        assertTrue(session.db.entryDao().getAll().isEmpty())
        val period = today.toString().take(7)
        val answer = workDataOf(
            RecurringWorker.ACTION to RecurringActionReceiver.ADD, RecurringActionReceiver.RULE to id, RecurringActionReceiver.PERIOD to period,
        )
        repeat(2) { assertEquals(ListenableWorker.Result.success(), worker(user, answer).doWork()) }
        assertEquals("$id:$period", session.db.entryDao().getAll().single().id)
    }

    @Test
    fun noSessionDoesNothing() = runBlocking {
        assertEquals(ListenableWorker.Result.success(), worker(null).doWork())
    }
}
