package com.aditya.houseledger.session

import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.noonIst
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SignOutTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val clock = FixedClock(noonIst("2026-12-10"))
    private val cloud = FakeCloudStore { clock.now }
    private val a = SignedInUser("A", "Alice", "a@example.com")

    @Test
    fun signOutWithDirtyRowsKeepsThemAndPushesOnReturn() = runBlocking {
        val m = testSessionManager(tmp.root, clock, cloud)
        val first = m.signIn(a)
        first.addOneEntry()
        val entryId = first.db.entryDao().getAll().single().id
        assertTrue(first.db.entryDao().getDirty().isNotEmpty())
        m.signOut()

        val back = m.signIn(a)
        assertTrue(back.db.entryDao().getDirty().any { it.id == entryId })
        back.engine.syncOnce()
        assertTrue(back.db.entryDao().getDirty().isEmpty())
        assertTrue(cloud.writes.any { it.id == entryId })
        m.signOut()
    }

    @Test
    fun signOutDuringInFlightPushIsSafe() = runBlocking {
        val m = testSessionManager(tmp.root, clock, cloud)
        val session = m.signIn(a)
        session.addOneEntry()
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        cloud.beforePush = { entered.complete(Unit); gate.await() }

        val push = async(kotlinx.coroutines.Dispatchers.Default) { session.engine.push() }
        entered.await()
        val signOut = async(kotlinx.coroutines.Dispatchers.Default) { m.signOut() }
        kotlinx.coroutines.delay(300)
        assertFalse("sign-out must wait for the push", signOut.isCompleted)

        cloud.beforePush = null
        gate.complete(Unit)
        push.await()
        signOut.await()

        val back = m.signIn(a)
        assertTrue("finished pushes were marked clean before the close", back.db.entryDao().getDirty().isEmpty())
        m.signOut()
    }

    @Test
    fun signOutWhenWaitTimesOutLeavesUnfinishedRowsDirty() = runBlocking {
        val m = testSessionManager(tmp.root, clock, cloud, closeWaitMs = 200)
        val session = m.signIn(a)
        session.addOneEntry()
        val dirtyBefore = session.db.entryDao().getDirty().size
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        cloud.beforePush = { entered.complete(Unit); gate.await() }

        val push = async(kotlinx.coroutines.Dispatchers.Default) { runCatching { session.engine.push() } }
        entered.await()
        m.signOut() // times out after 200 ms and closes anyway
        cloud.beforePush = null
        gate.complete(Unit)
        push.await() // the run hits the closed database; it must not hang or corrupt

        val back = m.signIn(a)
        assertEquals(dirtyBefore, back.db.entryDao().getDirty().size)
        back.engine.syncOnce()
        assertTrue(back.db.entryDao().getDirty().isEmpty())
        m.signOut()
    }

    @Test
    fun cancelledSignOutStillClosesTheDatabase() = runBlocking {
        val m = testSessionManager(tmp.root, clock, cloud)
        val session = m.signIn(a)
        session.addOneEntry()
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        cloud.beforePush = { entered.complete(Unit); gate.await() }

        val push = async(kotlinx.coroutines.Dispatchers.Default) { session.engine.push() }
        entered.await()
        val signOut = launch(kotlinx.coroutines.Dispatchers.Default) { m.signOut() }
        delay(300) // sign-out has dropped the session and is waiting for the push
        assertNull(m.current.value)
        signOut.cancel()

        cloud.beforePush = null
        gate.complete(Unit)
        push.await()
        signOut.join()

        assertTrue("the database must be closed", runCatching { session.db.entryDao().getAll() }.isFailure)
        // Neither lock leaked: signing in again works and sees the pushed row clean.
        val back = withTimeout(10_000) { m.signIn(a) }
        assertTrue(back.db.entryDao().getDirty().isEmpty())
        m.signOut()
    }

    @Test
    fun signOutWaitsForAnInFlightRestorePointBeforeClosingTheDatabase() = runBlocking {
        val real = testSessionManager(tmp.root, clock, cloud)
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val m = SessionManager { u ->
            val s = real.signIn(u)
            AccountSession(
                s.user, s.db, s.entries, s.ledger,
                object : com.aditya.houseledger.backup.points.RestorePoints by s.points {
                    override suspend fun createDailyIfMissing(): com.aditya.houseledger.backup.points.RestorePoint? {
                        entered.complete(Unit)
                        gate.await() // stands in for VACUUM INTO still running
                        return null
                    }
                },
                s.bootstrap, s.clock, s.ids, cloud,
            )
        }
        val session = m.signIn(a)
        val point = async(kotlinx.coroutines.Dispatchers.Default) { session.points.createDailyIfMissing() }
        entered.await()
        val signOut = async(kotlinx.coroutines.Dispatchers.Default) { m.signOut() }
        delay(300)
        assertFalse("sign-out must wait for the restore point", signOut.isCompleted)
        assertTrue("the database must still be open", runCatching { session.db.entryDao().getAll() }.isSuccess)

        gate.complete(Unit)
        point.await()
        withTimeout(10_000) { signOut.await() }
        assertTrue("the database must be closed afterwards", runCatching { session.db.entryDao().getAll() }.isFailure)
        real.signOut()
    }
}
