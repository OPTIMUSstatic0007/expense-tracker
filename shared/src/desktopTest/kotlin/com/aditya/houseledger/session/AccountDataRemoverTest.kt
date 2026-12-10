package com.aditya.houseledger.session

import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.noonIst
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AccountDataRemoverTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val clock = FixedClock(noonIst("2026-12-10"))
    private val cloud = FakeCloudStore { clock.now }
    private val a = SignedInUser("A", "Alice", "a@example.com")
    private val hourMs = 3_600_000L

    private fun dbFiles(uid: String) = listOf("", "-wal", "-shm").map { File(tmp.root, "houseledger-$uid.db$it") }

    private fun setup(): Pair<SessionManager, AccountDataRemover> {
        val m = testSessionManager(tmp.root, clock, cloud)
        val remover = AccountDataRemover(m, { uid -> dbFiles(uid).forEach { it.delete() } }, clock)
        return m to remover
    }

    /** Signed in, everything pushed, last backup [backupAgeH] hours ago. */
    private suspend fun cleanSession(m: SessionManager, backupAgeH: Long): AccountSession {
        val s = m.signIn(a)
        s.addOneEntry()
        s.engine.syncOnce()
        BackupLog(s.db).recordOffPhoneExport(clock.nowMs() - backupAgeH * hourMs)
        return s
    }

    @Test
    fun removalBlockedWhileDirty() = runBlocking {
        val (m, remover) = setup()
        val s = m.signIn(a)
        s.addOneEntry()
        BackupLog(s.db).recordOffPhoneExport(clock.nowMs())
        val check = remover.check()
        assertTrue(check is RemovalCheck.BlockedDirty && check.dirtyRows > 0)
        m.signOut()
    }

    @Test
    fun removalNeedsBackupWithin24h() = runBlocking {
        val (m, remover) = setup()
        val s = cleanSession(m, 25)
        assertEquals(RemovalCheck.NeedsRecentBackup(clock.nowMs() - 25 * hourMs), remover.check())
        BackupLog(s.db).recordOffPhoneExport(clock.nowMs() - 23 * hourMs)
        assertEquals(RemovalCheck.Ready, remover.check())
        m.signOut()
    }

    @Test
    fun removalNeedsBackupWhenNeverExported() = runBlocking {
        val (m, remover) = setup()
        m.signIn(a).also { it.addOneEntry(); it.engine.syncOnce() }
        assertEquals(RemovalCheck.NeedsRecentBackup(null), remover.check())
        m.signOut()
    }

    @Test
    fun removeKeepsBeforePointAndDeletesDbFilesOnly() = runBlocking {
        val (m, remover) = setup()
        val s = cleanSession(m, 1)
        val points = s.points
        remover.remove()

        assertNull(m.current.value)
        assertTrue(dbFiles("A").none { it.exists() })
        val pointsDir = File(tmp.root, "restore_points/A")
        assertTrue(pointsDir.exists() && pointsDir.listFiles()!!.isNotEmpty())
        val point = points.list().single { it.label == "before remove data" }
        assertEquals(PointKind.BEFORE_ACTION, point.kind)
        assertTrue(point.healthy)
    }

    @Test
    fun removeRechecks() = runBlocking {
        val (m, remover) = setup()
        val s = cleanSession(m, 1)
        assertEquals(RemovalCheck.Ready, remover.check())
        s.addOneEntry() // makes a row dirty after the check
        try {
            remover.remove()
            fail("expected IllegalStateException")
        } catch (_: IllegalStateException) {
        }
        assertTrue(File(tmp.root, "houseledger-A.db").exists())
        assertFalse(m.current.value == null)
        assertTrue(s.points.list().isEmpty())
        m.signOut()
    }

    @Test
    fun editDuringPointCreationAbortsRemoval() = runBlocking {
        val m = testSessionManager(tmp.root, clock, cloud)
        val s = cleanSession(m, 1)
        val real = s.points
        val hooked = object : com.aditya.houseledger.backup.points.RestorePoints by real {
            override suspend fun create(kind: PointKind, label: String) =
                real.create(kind, label).also { s.addOneEntry() } // an edit lands while the point is being made
        }
        val wrapped = AccountSession(
            s.user, s.db, s.entries, s.ledger, hooked, s.bootstrap, s.clock, s.ids, cloud,
        )
        val m2 = SessionManager { wrapped }
        val remover2 = AccountDataRemover(m2, { uid -> dbFiles(uid).forEach { it.delete() } }, clock)
        m2.signIn(s.user)
        try {
            remover2.remove()
            fail("expected IllegalStateException")
        } catch (_: IllegalStateException) {
        }
        assertTrue(File(tmp.root, "houseledger-A.db").exists())
        assertEquals(wrapped, m2.current.value)
        assertTrue(wrapped.db.entryDao().getDirty().isNotEmpty())
        m2.signOut()
    }
}
