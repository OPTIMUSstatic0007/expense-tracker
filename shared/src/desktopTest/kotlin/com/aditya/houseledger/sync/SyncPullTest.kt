package com.aditya.houseledger.sync

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.EntryEntity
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncPullTest {
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val fake = FakeCloudStore { clock.now }

    private class Rig(val db: HouseLedgerDatabase, val hid: String, val entries: EntryRepository, val engine: SyncEngine)

    private fun rig(): Rig = runBlocking {
        val db = testDb()
        val ids = SeqIds()
        val hid = HouseholdBootstrap(db, clock, ids).ensure(fixtureUser)
        db.tagDao().upsert(TagEntity("t1", hid, "Weekend", SyncMeta(clock.now, fixtureUser.uid)))
        val entries = EntryRepository(db, clock, ids, fixtureUser, { hid }, fixtureZone)
        val engine = SyncEngine(db, fake, entries, clock) { hid }
        engine.push()
        fake.writes.clear()
        Rig(db, hid, entries, engine)
    }

    private suspend fun Rig.addEntry(amount: Long = 5_000): String = entries.add(
        EntryDraft(
            kind = EntryKind.EXPENSE, amountPaise = amount, walletId = db.walletDao().getAll().first().id,
            categoryId = db.categoryDao().getAll().first().id, occurredAt = clock.now,
        ),
    )

    /** An entry as another phone would have written it, built from a template row of this household. */
    private fun remoteEntry(template: EntryEntity, id: String, editedAt: Long, by: String = "u2", change: (EntryEntity) -> EntryEntity = { it }): RemoteDoc {
        val e = change(template.copy(id = id, sync = SyncMeta(editedAt, by, template.sync.deletedAt, dirty = false)))
        return RemoteDoc(id, CloudMapping.entryToFields(e, emptyList()), null)
    }

    private suspend fun Rig.template(): EntryEntity {
        val id = addEntry()
        val e = db.entryDao().getById(id)!!
        engine.push()
        fake.writes.clear()
        return e
    }

    private suspend fun Rig.cursor(path: String) = db.syncStateDao().getByKey("sync.cursor.$path")?.value?.toLong()

    @Test
    fun pullInsertsNewDocsAndAdvancesCursor() = runBlocking {
        val r = rig()
        val t = r.template()
        fake.setRemote(r.hid, CloudCollection.ENTRIES, remoteEntry(t, "r1", clock.now + 10, change = { it.copy(amountPaise = 111) }))
        fake.setRemote(r.hid, CloudCollection.ENTRIES, remoteEntry(t, "r2", clock.now + 10, change = { it.copy(amountPaise = 222) }))
        val newest = fake.remote(r.hid, CloudCollection.ENTRIES, "r2")!!.updatedAtMs!!

        val report = r.engine.pull()

        assertEquals(2, report.applied)
        val row = r.db.entryDao().getById("r1")!!
        assertEquals(111, row.amountPaise)
        assertFalse(row.sync.dirty)
        assertEquals(newest, r.cursor("entries"))
        assertTrue(r.entries.historyOf("r1").isEmpty())
    }

    @Test
    fun pullAppliesRemoteTombstone() = runBlocking {
        val r = rig()
        val t = r.template()
        fake.setRemote(r.hid, CloudCollection.ENTRIES, remoteEntry(t, t.id, clock.now + 10_000, change = { it.copy(sync = it.sync.copy(deletedAt = clock.now + 10_000)) }))

        r.engine.pull()

        val row = r.db.entryDao().getById(t.id)!!
        assertEquals(clock.now + 10_000, row.sync.deletedAt)
        assertFalse(row.sync.dirty)
        assertTrue(r.db.entryDao().observeDeletedSince(0).first().any { it.id == t.id })
    }

    @Test
    fun remoteWinKeepsLocalInHistory() = runBlocking {
        val r = rig()
        val id = r.addEntry(5_000)
        val local = r.db.entryDao().getById(id)!!
        fake.setRemote(r.hid, CloudCollection.ENTRIES, remoteEntry(local, id, local.sync.editedAt + 5_000, change = { it.copy(amountPaise = 777) }))

        val report = r.engine.pull()

        assertEquals(1, report.applied)
        assertEquals(0, report.keptLocal)
        val row = r.db.entryDao().getById(id)!!
        assertEquals(777, row.amountPaise)
        assertFalse(row.sync.dirty)
        assertEquals(listOf(HistoryReason.REMOTE_OVERWRITE), r.entries.historyOf(id).filter { it.reason == HistoryReason.REMOTE_OVERWRITE }.map { it.reason })
        assertEquals(5_000L, r.entries.latestHistorySnapshot(id, HistoryReason.REMOTE_OVERWRITE)!!.amountPaise)
    }

    @Test
    fun localNewerIsKeptAndPushedNext() = runBlocking {
        val r = rig()
        val id = r.addEntry(5_000)
        val local = r.db.entryDao().getById(id)!!
        fake.setRemote(r.hid, CloudCollection.ENTRIES, remoteEntry(local, id, local.sync.editedAt - 5_000, change = { it.copy(amountPaise = 777) }))

        val report = r.engine.pull()

        assertEquals(0, report.applied)
        assertEquals(1, report.keptLocal)
        assertTrue(r.db.entryDao().getById(id)!!.sync.dirty)
        assertEquals(5_000, r.db.entryDao().getById(id)!!.amountPaise)

        r.engine.syncOnce()

        assertFalse(r.db.entryDao().getById(id)!!.sync.dirty)
        assertEquals(JsonPrimitive(5_000L), fake.remote(r.hid, CloudCollection.ENTRIES, id)!!.fields["amountPaise"])
    }

    @Test
    fun repeatedPullIsIdempotent() = runBlocking {
        val r = rig()
        val t = r.template()
        fake.setRemote(r.hid, CloudCollection.ENTRIES, remoteEntry(t, "r1", clock.now + 10, change = { it.copy(amountPaise = 111) }))
        r.engine.pull()
        val cursor = r.cursor("entries")
        val historyRows = r.db.entryHistoryDao().getByEntry("r1").size + r.db.entryHistoryDao().getByEntry(t.id).size

        val second = r.engine.pull()

        assertEquals(0, second.applied)
        assertEquals(0, second.keptLocal)
        assertTrue(second.unchanged >= 1)
        assertEquals(cursor, r.cursor("entries"))
        assertEquals(historyRows, r.db.entryHistoryDao().getByEntry("r1").size + r.db.entryHistoryDao().getByEntry(t.id).size)
        assertTrue(r.db.entryDao().getDirty().isEmpty())
    }

    @Test
    fun overlapCatchesLateTimestamp() = runBlocking {
        val r = rig()
        val t = r.template()
        fake.setRemote(r.hid, CloudCollection.ENTRIES, remoteEntry(t, "new", clock.now + 10))
        r.engine.pull()
        val cursor = r.cursor("entries")!!
        val late = remoteEntry(t, "late", clock.now + 10).copy(updatedAtMs = cursor - 120_000)
        fake.setRemote(r.hid, CloudCollection.ENTRIES, late)

        val report = r.engine.pull()

        assertEquals(1, report.applied)
        assertNotNull(r.db.entryDao().getById("late"))
        assertEquals(cursor, r.cursor("entries"))
    }

    @Test
    fun householdDocUpdatesMembers() = runBlocking {
        val r = rig()
        fake.createHousehold(
            RemoteHousehold(
                r.hid, "Home", fixtureUser.uid,
                listOf(
                    RemoteMember(fixtureUser.uid, "Renamed", 0xFF112233, MemberRole.OWNER, 1L),
                    RemoteMember("u2", "Partner", 0xFF445566, MemberRole.MEMBER, 2L),
                ),
                createdAt = 1L,
            ),
        )
        r.db.memberDao().upsert(com.aditya.houseledger.data.entities.MemberEntity(r.hid, "gone", "Gone", 0, MemberRole.MEMBER, 0))

        r.engine.pull()

        val members = r.db.memberDao().getAll().sortedBy { it.uid }
        assertEquals(setOf(fixtureUser.uid, "u2"), members.map { it.uid }.toSet())
        assertEquals("Renamed", members.first { it.uid == fixtureUser.uid }.displayName)
        assertEquals("Partner", members.first { it.uid == "u2" }.displayName)
        assertEquals("Home", r.db.householdDao().getById(r.hid)!!.name)
    }

    @Test
    fun offlineEditsThenReconnect() = runBlocking {
        val r = rig()
        fake.offline = true
        val id = r.addEntry()
        assertFailsWith<RuntimeException> { r.engine.syncOnce() }
        assertEquals(SyncStatus.FAILED, observeSyncStatus(r.db).first())
        assertNull(r.db.syncStateDao().getByKey("sync.lastSuccessAt"))

        fake.offline = false
        clock.now += 3_600_000
        r.engine.syncOnce()

        assertFalse(r.db.entryDao().getById(id)!!.sync.dirty)
        assertEquals(SyncStatus.SYNCED, observeSyncStatus(r.db).first())
        assertEquals(clock.now.toString(), r.db.syncStateDao().getByKey("sync.lastSuccessAt")!!.value)
    }

    @Test
    fun pullSkipsUnmappableDocAndRecordsFailure() = runBlocking {
        val r = rig()
        val t = r.template()
        val broken = RemoteDoc("bad", buildJsonObject { put("kind", "EXPENSE") }, null)
        fake.setRemote(r.hid, CloudCollection.ENTRIES, broken)
        fake.setRemote(r.hid, CloudCollection.ENTRIES, remoteEntry(t, "good", clock.now + 10))
        val newest = fake.remote(r.hid, CloudCollection.ENTRIES, "good")!!.updatedAtMs!!

        val report = r.engine.pull()

        assertEquals(1, report.applied)
        assertNotNull(r.db.entryDao().getById("good"))
        assertNull(r.db.entryDao().getById("bad"))
        val failure = r.db.syncFailureDao().getById("entries", "bad")!!
        assertEquals(1, failure.attempts)
        assertEquals(failure.lastAttemptAt + 30_000, failure.nextAttemptAt)
        assertTrue(failure.error.isNotBlank())
        assertEquals(newest, r.cursor("entries"))
    }

    @Test
    fun poisonDocIsNotRecountedWithinBackoff() = runBlocking {
        val r = rig()
        fake.setRemote(r.hid, CloudCollection.ENTRIES, RemoteDoc("bad", buildJsonObject { put("kind", "EXPENSE") }, null))
        r.engine.pull()
        clock.now += 10_000
        r.engine.pull()
        r.engine.pull()
        assertEquals(1, r.db.syncFailureDao().getById("entries", "bad")!!.attempts)

        clock.now += 31_000
        r.engine.pull()
        assertEquals(2, r.db.syncFailureDao().getById("entries", "bad")!!.attempts)
    }

    @Test
    fun identicalPullKeepsPushFailureOfDirtyRow() = runBlocking {
        val r = rig()
        val id = r.addEntry(5_000)
        val local = r.db.entryDao().getById(id)!!
        fake.failNext(CloudCollection.ENTRIES, id, RuntimeException("boom"))
        r.engine.push()
        val before = r.db.syncFailureDao().getById("entries", id)!!
        // Remote holds the identical version (same editedAt/editedBy) while the local row is still dirty.
        fake.setRemote(r.hid, CloudCollection.ENTRIES, RemoteDoc(id, CloudMapping.entryToFields(local, emptyList()), null))

        val report = r.engine.pull()

        assertEquals(0, report.applied)
        assertTrue(r.db.entryDao().getById(id)!!.sync.dirty)
        assertEquals(before, r.db.syncFailureDao().getById("entries", id))
    }

    @Test
    fun retryOfAPullFailureFetchesAndAppliesTheFixedDoc() = runBlocking {
        val r = rig()
        val t = r.template()
        fake.setRemote(r.hid, CloudCollection.ENTRIES, RemoteDoc("bad", buildJsonObject { put("kind", "EXPENSE") }, null))
        r.engine.pull()
        assertEquals(1, r.db.syncFailureDao().getById("entries", "bad")!!.attempts)

        // Still broken: retry (ignoring the backoff) records one more attempt and keeps the failure.
        r.engine.retry(CloudCollection.ENTRIES, "bad")
        assertEquals(2, r.db.syncFailureDao().getById("entries", "bad")!!.attempts)
        assertNull(r.db.entryDao().getById("bad"))

        // The document is repaired in the cloud: retry applies it and clears the failure.
        fake.setRemote(r.hid, CloudCollection.ENTRIES, remoteEntry(t, "bad", clock.now + 10))
        r.engine.retry(CloudCollection.ENTRIES, "bad")
        assertNull(r.db.syncFailureDao().getById("entries", "bad"))
        assertNotNull(r.db.entryDao().getById("bad"))
        Unit
    }

    @Test
    fun retryOfAPullFailureWhoseDocIsGoneClearsIt() = runBlocking {
        val r = rig()
        r.db.syncFailureDao().upsert(
            com.aditya.houseledger.data.entities.SyncFailureEntity("entries", "ghost", "x", 3, clock.now, clock.now),
        )
        r.engine.retry(CloudCollection.ENTRIES, "ghost")
        assertNull(r.db.syncFailureDao().getById("entries", "ghost"))
        Unit
    }
}
