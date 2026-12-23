package com.aditya.houseledger.android.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.aditya.houseledger.android.platform.KeystoreSecretStore
import com.aditya.houseledger.backup.file.JvmBackupFiles
import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.core.SystemClock
import com.aditya.houseledger.core.UuidGenerator
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.configured
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.ledger.LedgerRepository
import com.aditya.houseledger.platform.BackupPlatform
import com.aditya.houseledger.platform.FileGateway
import com.aditya.houseledger.platform.FileRef
import com.aditya.houseledger.platform.FolderRef
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.BackupLog
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.WeeklyExport
import com.aditya.houseledger.session.recoveryKeyName
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

private class FolderGateway : FileGateway {
    val saved = mutableListOf<Pair<String, ByteArray>>()
    var gone = false
    override suspend fun createDocument(suggestedName: String, mime: String): FileRef? = null
    override suspend fun openDocument(mimes: List<String>): FileRef? = null
    override suspend fun write(ref: FileRef, bytes: ByteArray) = Unit
    override suspend fun read(ref: FileRef) = ByteArray(0)
    override suspend fun pickFolder(): FolderRef? = null
    override suspend fun writeInFolder(folder: FolderRef, name: String, bytes: ByteArray) {
        if (gone) throw IOException("permission revoked")
        saved += name to bytes
    }
}

/** The worker with the real Keystore-backed secret store. */
@RunWith(AndroidJUnit4::class)
class WeeklyExportWorkerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "houseledger-weekly-test.db"
    private val user = SignedInUser("weekly-test", "Tester", null)
    private val files = FolderGateway()
    private val platform = BackupPlatform(files, KeystoreSecretStore(context))
    private val pointsDir = File(context.filesDir, "restore_points_weekly_test")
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
        sessions.current.value?.let { WeeklyExport(it, platform).disable() }
        platform.secrets.remove(recoveryKeyName(user.uid))
        sessions.signOut()
        cleanFiles()
    }

    private fun cleanFiles() {
        pointsDir.deleteRecursively()
        val path = context.getDatabasePath(dbName).path
        listOf("", "-wal", "-shm", "-journal").forEach { File(path + it).delete() }
    }

    private suspend fun enabledSession(): AccountSession {
        val session = sessions.signIn(user)
        session.bootstrap.ensure(user)
        platform.secrets.put(recoveryKeyName(user.uid), session.backupFiles.newRecoveryKey().toCharArray())
        WeeklyExport(session, platform).enable(FolderRef("tree", "Backups"), "correct horse")
        files.saved.clear()
        return session
    }

    private fun worker(signedIn: SignedInUser?) = TestListenableWorkerBuilder<WeeklyExportWorker>(context)
        .setWorkerFactory(object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                WeeklyExportWorker(appContext, workerParameters, sessions, TestAuth(signedIn), platform)
        })
        .build()

    @Test
    fun writesBackupAndRecordsTime() = runBlocking {
        val session = enabledSession()
        val started = System.currentTimeMillis()
        assertEquals(ListenableWorker.Result.success(), worker(user).doWork())
        val (name, bytes) = files.saved.single()
        assertTrue(name, Regex("""HouseLedger-\d{4}-\d{2}-\d{2}\.hlbackup""").matches(name))
        session.backupFiles.decode(bytes, "correct horse".toCharArray()) // the password survived Keystore
        assertTrue(BackupLog(session.db).lastOffPhoneExport()!! >= started)
        assertNull(WeeklyExport(session, platform).lastError())
    }

    @Test
    fun missingFolderRecordsErrorAndSucceeds() = runBlocking {
        val session = enabledSession()
        val before = BackupLog(session.db).lastOffPhoneExport()
        files.gone = true
        assertEquals(ListenableWorker.Result.success(), worker(user).doWork())
        assertNotNull(WeeklyExport(session, platform).lastError())
        assertEquals(before, BackupLog(session.db).lastOffPhoneExport())
    }

    @Test
    fun noSessionDoesNothing() = runBlocking {
        assertEquals(ListenableWorker.Result.success(), worker(null).doWork())
        assertTrue(files.saved.isEmpty())
    }
}
