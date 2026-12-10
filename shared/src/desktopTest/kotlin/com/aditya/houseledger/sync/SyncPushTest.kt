package com.aditya.houseledger.sync

import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.TagEntity
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.SeqIds
import com.aditya.houseledger.testing.fixtureUser
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Delegates to [inner] but runs [afterPush] after each push has reached the (fake) cloud, before the engine hears back. */
private class HookedCloud(
    private val inner: FakeCloudStore,
    var afterPush: suspend () -> Unit = {},
) : CloudStore by inner {
    override suspend fun push(
        hid: String, collection: CloudCollection, id: String, fields: JsonObject, remoteWins: (RemoteDoc) -> Boolean,
    ): PushOutcome = inner.push(hid, collection, id, fields, remoteWins).also { afterPush() }
}

class SyncPushTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val clock = FixedClock(noonIst("2026-12-10"))
    private val fake = FakeCloudStore { clock.now }
    private val cloud = HookedCloud(fake)

    private class Rig(val db: HouseLedgerDatabase, val hid: String, val entries: EntryRepository, val engine: SyncEngine)

    /** Bootstraps a household and one tag, then pushes everything once so each test starts clean. */
    private fun rig(db: HouseLedgerDatabase = testDb()): Rig = runBlocking {
        val ids = SeqIds()
        val hid = HouseholdBootstrap(db, clock, ids).ensure(fixtureUser)
        db.tagDao().upsert(TagEntity("t1", hid, "Weekend", SyncMeta(clock.now, fixtureUser.uid)))
        val entries = EntryRepository(db, clock, ids, fixtureUser, { hid }, fixtureZone)
        val engine = SyncEngine(db, cloud, entries, clock) { hid }
        engine.push()
        fake.writes.clear()
        Rig(db, hid, entries, engine)
    }

    private suspend fun Rig.addEntry(amount: Long = 5_000, tags: List<String> = emptyList()): String = entries.add(
        EntryDraft(
            kind = EntryKind.EXPENSE, amountPaise = amount, walletId = db.walletDao().getAll().first().id,
            categoryId = db.categoryDao().getAll().first().id, occurredAt = clock.now, tagIds = tags,
        ),
    )

    @Test
    fun pushWritesDirtyRowsAndCleansThem() = runBlocking {
        val r = rig()
        val e1 = r.addEntry(tags = listOf("t1"))
        val e2 = r.addEntry(7_000)
        val wallet = r.db.walletDao().getAll().first()
        r.db.walletDao().upsert(wallet.copy(name = "Renamed", sync = wallet.sync.copy(editedAt = clock.now, dirty = true)))

        val report = r.engine.push()

        assertEquals(PushReport(pushed = 3, remoteWon = 0, failed = 0), report)
        assertEquals(3, fake.writes.size)
        listOf(e1, e2).forEach { id ->
            val row = r.db.entryDao().getById(id)!!
            assertFalse(row.sync.dirty)
            assertNotNull(row.sync.serverUpdatedAt)
        }
        val w = r.db.walletDao().getById(wallet.id)!!
        assertFalse(w.sync.dirty)
        assertNotNull(w.sync.serverUpdatedAt)
        assertEquals(JsonArray(listOf(JsonPrimitive("t1"))), fake.remote(r.hid, CloudCollection.ENTRIES, e1)!!.fields["tagIds"])
    }

    @Test
    fun editDuringPushStaysDirty() = runBlocking {
        val r = rig()
        val id = r.addEntry()
        val pushedAt = clock.now
        cloud.afterPush = {
            cloud.afterPush = {}
            clock.now += 1_000
            r.entries.update(r.db.entryDao().getById(id)!!.copy(amountPaise = 9_999))
        }

        r.engine.push()

        val row = r.db.entryDao().getById(id)!!
        assertTrue(row.sync.dirty)
        assertEquals(pushedAt + 1_000, row.sync.editedAt)
        assertEquals(1, fake.writes.size)

        r.engine.push()

        assertEquals(2, fake.writes.size)
        assertEquals(JsonPrimitive(9_999L), fake.writes.last().fields["amountPaise"])
        assertFalse(r.db.entryDao().getById(id)!!.sync.dirty)
    }

    @Test
    fun pushRemoteWonKeepsLocalInHistory() = runBlocking {
        val r = rig()
        val id = r.addEntry(5_000)
        val local = r.db.entryDao().getById(id)!!
        val remote = local.copy(amountPaise = 777, sync = local.sync.copy(editedAt = local.sync.editedAt + 5_000, editedBy = "u2"))
        fake.setRemote(r.hid, CloudCollection.ENTRIES, RemoteDoc(id, CloudMapping.entryToFields(remote, emptyList()), null))

        val report = r.engine.push()

        assertEquals(PushReport(pushed = 0, remoteWon = 1, failed = 0), report)
        val row = r.db.entryDao().getById(id)!!
        assertEquals(777, row.amountPaise)
        assertFalse(row.sync.dirty)
        val history = r.entries.historyOf(id)
        assertEquals(1, history.size)
        assertEquals(HistoryReason.REMOTE_OVERWRITE, history.single().reason)
        assertEquals(5_000L, r.entries.latestHistorySnapshot(id, HistoryReason.REMOTE_OVERWRITE)!!.amountPaise)
        assertTrue(fake.writes.isEmpty())
    }

    @Test
    fun failureIsRecordedWithBackoffAndRetried() = runBlocking {
        val r = rig()
        val id = r.addEntry()
        val t0 = clock.now
        fake.failNext(CloudCollection.ENTRIES, id, RuntimeException("boom"))

        assertEquals(PushReport(0, 0, 1), r.engine.push())

        val failure = r.db.syncFailureDao().getById("entries", id)!!
        assertEquals(1, failure.attempts)
        assertEquals("boom", failure.error)
        assertEquals(t0, failure.lastAttemptAt)
        assertEquals(t0 + 30_000, failure.nextAttemptAt)

        clock.now = t0 + 10_000
        assertEquals(PushReport(0, 0, 0), r.engine.push())
        assertEquals(1, r.db.syncFailureDao().getById("entries", id)!!.attempts)
        assertTrue(fake.writes.isEmpty())

        clock.now = t0 + 31_000
        assertEquals(PushReport(1, 0, 0), r.engine.push())
        assertNull(r.db.syncFailureDao().getById("entries", id))
        assertFalse(r.db.entryDao().getById(id)!!.sync.dirty)
    }

    @Test
    fun failureNeverDroppedAfterManyAttempts() = runBlocking {
        val r = rig()
        val id = r.addEntry()
        repeat(10) {
            fake.failNext(CloudCollection.ENTRIES, id, RuntimeException("still down"))
            clock.now += 3_700_000
            r.engine.push()
        }

        val all = r.db.syncFailureDao().getAll()
        assertEquals(1, all.size)
        assertEquals(10, all.single().attempts)
        assertEquals(all.single().lastAttemptAt + 3_600_000, all.single().nextAttemptAt)
        assertTrue(r.db.entryDao().getById(id)!!.sync.dirty)
    }

    @Test
    fun retryIgnoresBackoff() = runBlocking {
        val r = rig()
        val id = r.addEntry()
        fake.failNext(CloudCollection.ENTRIES, id, RuntimeException("boom"))
        r.engine.push()
        assertEquals(PushReport(0, 0, 0), r.engine.push())

        r.engine.retry(CloudCollection.ENTRIES, id)

        assertNull(r.db.syncFailureDao().getById("entries", id))
        assertFalse(r.db.entryDao().getById(id)!!.sync.dirty)
        assertEquals(1, fake.writes.size)
    }

    @Test
    fun oneFailingRowDoesNotStopTheOthers() = runBlocking {
        val r = rig()
        val bad = r.addEntry(1_000)
        val good = r.addEntry(2_000)
        fake.failNext(CloudCollection.ENTRIES, bad, RuntimeException("boom"))

        assertEquals(PushReport(1, 0, 1), r.engine.push())
        assertFalse(r.db.entryDao().getById(good)!!.sync.dirty)
        assertTrue(r.db.entryDao().getById(bad)!!.sync.dirty)
    }

    @Test
    fun cancellationIsNotRecordedAsAFailure() = runBlocking {
        val r = rig()
        val id = r.addEntry()
        fake.failNext(CloudCollection.ENTRIES, id, CancellationException("cancelled"))

        assertFailsWith<CancellationException> { r.engine.push() }

        assertTrue(r.db.syncFailureDao().getAll().isEmpty())
        assertTrue(r.db.entryDao().getById(id)!!.sync.dirty)
    }

    @Test
    fun statusFlow() = runBlocking {
        val r = rig()
        assertEquals(SyncStatus.SYNCED, observeSyncStatus(r.db).first())

        val id = r.addEntry()
        assertEquals(SyncStatus.PENDING, observeSyncStatus(r.db).first())

        fake.failNext(CloudCollection.ENTRIES, id, RuntimeException("boom"))
        r.engine.push()
        assertEquals(SyncStatus.FAILED, observeSyncStatus(r.db).first())

        r.engine.retry(CloudCollection.ENTRIES, id)
        assertEquals(SyncStatus.SYNCED, observeSyncStatus(r.db).first())
    }

    @Test
    fun signOutMidPushKeepsRowDirty() = runBlocking {
        val file = File(tmp.root, "houseledger-u1.db")
        val r = rig(testDb(file))
        val id = r.addEntry()
        // The sign-out lands after the cloud accepted the write but before the engine marks the row clean.
        cloud.afterPush = { r.db.close() }

        assertFailsWith<Exception> { r.engine.push() }
        assertEquals(1, fake.writes.size)

        val reopened = testDb(file)
        try {
            assertTrue(reopened.entryDao().getById(id)!!.sync.dirty)
            assertTrue(reopened.syncFailureDao().getAll().isEmpty())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun applyRemoteWritesHistoryOnlyWhenContentDiffers() = runBlocking {
        val r = rig()
        val id = r.addEntry(5_000, tags = listOf("t1"))
        r.engine.push()
        val clean = r.db.entryDao().getById(id)!!

        r.entries.applyRemote(clean, listOf("t1"))
        assertTrue(r.entries.historyOf(id).isEmpty())

        r.entries.applyRemote(clean.copy(note = "from the other phone"), emptyList())
        assertEquals(listOf(HistoryReason.REMOTE_OVERWRITE), r.entries.historyOf(id).map { it.reason })
        assertEquals("from the other phone", r.db.entryDao().getById(id)!!.note)
        assertTrue(r.db.entryTagDao().getByEntry(id).isEmpty())
    }

    @Test
    fun editBetweenRemoteWonAndApplyStaysDirtyForEntry() = runBlocking {
        val r = rig()
        val id = r.addEntry(5_000)
        val local = r.db.entryDao().getById(id)!!
        val remote = local.copy(amountPaise = 777, sync = local.sync.copy(editedAt = local.sync.editedAt + 5_000, editedBy = "u2"))
        fake.setRemote(r.hid, CloudCollection.ENTRIES, RemoteDoc(id, CloudMapping.entryToFields(remote, emptyList()), null))
        fake.failNext(CloudCollection.ENTRIES, id, RuntimeException("earlier failure"))
        r.engine.push()
        clock.now += 40_000
        cloud.afterPush = {
            cloud.afterPush = {}
            clock.now += 1_000
            r.entries.update(r.db.entryDao().getById(id)!!.copy(amountPaise = 4_242))
        }
        val editedAt = clock.now + 1_000
        val historyBefore = r.entries.historyOf(id).size

        val report = r.engine.push()

        assertEquals(PushReport(0, 0, 0), report)
        val row = r.db.entryDao().getById(id)!!
        assertTrue(row.sync.dirty)
        assertEquals(4_242, row.amountPaise)
        assertEquals(editedAt, row.sync.editedAt)
        assertTrue(r.entries.historyOf(id).none { it.reason == HistoryReason.REMOTE_OVERWRITE })
        assertEquals(historyBefore + 1, r.entries.historyOf(id).size) // only the local EDIT
        assertNotNull(r.db.syncFailureDao().getById("entries", id))
        Unit
    }

    @Test
    fun editBetweenRemoteWonAndApplyStaysDirtyForWallet() = runBlocking {
        val r = rig()
        val wallet = r.db.walletDao().getAll().first()
        val dirty = wallet.copy(name = "Local name", sync = wallet.sync.copy(editedAt = clock.now, dirty = true))
        r.db.walletDao().upsert(dirty)
        val remote = dirty.copy(name = "Remote name", sync = dirty.sync.copy(editedAt = clock.now + 5_000, editedBy = "u2"))
        fake.setRemote(r.hid, CloudCollection.WALLETS, RemoteDoc(wallet.id, CloudMapping.walletToFields(remote), null))
        cloud.afterPush = {
            cloud.afterPush = {}
            clock.now += 1_000
            val cur = r.db.walletDao().getById(wallet.id)!!
            r.db.walletDao().upsert(cur.copy(name = "Newest local", sync = cur.sync.copy(editedAt = clock.now, dirty = true)))
        }
        val editedAt = clock.now + 1_000

        val report = r.engine.push()

        assertEquals(PushReport(0, 0, 0), report)
        val row = r.db.walletDao().getById(wallet.id)!!
        assertTrue(row.sync.dirty)
        assertEquals("Newest local", row.name)
        assertEquals(editedAt, row.sync.editedAt)
        Unit
    }
}
