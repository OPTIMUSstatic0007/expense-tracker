package com.aditya.houseledger.entries

import com.aditya.houseledger.core.CurrentUser
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.data.entities.EntryHistoryEntity
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EntryRepositoryTest {
    private val t0 = 1_796_843_400_000L
    private val minute = 60_000L
    private val day = 24L * 60 * minute
    private val ist = TimeZone.of("Asia/Kolkata")

    private val user = object : CurrentUser { override val uid = "u1"; override val displayName = "Aditya" }
    private class Seq : IdGenerator { var n = 0; override fun newId() = "id${++n}" }

    private class Fixture(val clock: FixedClock, val db: HouseLedgerDatabase, val repo: EntryRepository)

    private fun fixture(zone: TimeZone): Fixture {
        val clock = FixedClock(t0)
        val db = testDb()
        return Fixture(clock, db, EntryRepository(db, clock, Seq(), user, { "h1" }, zone))
    }

    private fun expense(note: String = "", tags: List<String> = emptyList(), amount: Long = 12_500L) = EntryDraft(
        kind = EntryKind.EXPENSE, amountPaise = amount, walletId = "w1", categoryId = "c1",
        note = note, occurredAt = t0, tagIds = tags,
    )

    private fun snapshot(row: EntryHistoryEntity) = Json.decodeFromString(EntryEntity.serializer(), row.snapshotJson)

    @Test
    fun addSetsSyncMetaAndDate() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense())
        val e = assertNotNull(f.db.entryDao().getById(id))
        assertTrue(e.sync.dirty)
        assertEquals("u1", e.sync.editedBy)
        assertEquals(t0, e.sync.editedAt)
        assertEquals("u1", e.createdBy)
        assertEquals("h1", e.householdId)
        assertEquals(com.aditya.houseledger.money.toOccurredDate(t0, ist), e.occurredDate)
        // 1_796_843_400_000 = 2026-12-09T18:30Z = 2026-12-10 00:00 IST
        assertEquals("2026-12-10", e.occurredDate)
        Unit
    }

    @Test
    fun addValidates() = runBlocking {
        val f = fixture(ist)
        assertFailsWith<InvalidEntry> { f.repo.add(expense(amount = 0)) }
        assertFailsWith<InvalidEntry> { f.repo.add(expense(amount = -1)) }
        assertFailsWith<InvalidEntry> { f.repo.add(expense().copy(categoryId = null)) }
        assertFailsWith<InvalidEntry> { f.repo.add(expense().copy(kind = EntryKind.INCOME, categoryId = null)) }
        val transfer = expense().copy(kind = EntryKind.TRANSFER, categoryId = null)
        assertFailsWith<InvalidEntry> { f.repo.add(transfer.copy(toWalletId = "w1")) }
        assertFailsWith<InvalidEntry> { f.repo.add(transfer.copy(toWalletId = null)) }
        assertFailsWith<InvalidEntry> { f.repo.add(transfer.copy(toWalletId = "")) }
        assertFailsWith<InvalidEntry> { f.repo.add(transfer.copy(toWalletId = "  ")) }
        f.repo.add(transfer.copy(toWalletId = "w2"))
        val adj = expense().copy(kind = EntryKind.ADJUSTMENT, categoryId = null)
        assertFailsWith<InvalidEntry> { f.repo.add(adj.copy(amountPaise = 0)) }
        val id = f.repo.add(adj.copy(amountPaise = -5000))
        assertEquals(-5000L, f.db.entryDao().getById(id)!!.amountPaise)
        Unit
    }

    @Test
    fun updateCopiesPreviousIntoHistory() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense(note = "old"))
        f.clock.now += minute
        f.repo.update(f.db.entryDao().getById(id)!!.copy(note = "new"))
        val hist = f.repo.historyOf(id)
        assertEquals(1, hist.size)
        assertEquals(HistoryReason.EDIT, hist[0].reason)
        assertEquals("old", snapshot(hist[0]).note)
        val e = f.db.entryDao().getById(id)!!
        assertEquals("new", e.note)
        assertEquals(t0 + minute, e.sync.editedAt)
        assertTrue(e.sync.dirty)
    }

    @Test
    fun updateTagsOnlyMarksEntryDirtyWithHistory() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense(tags = listOf("t1", "t2")))
        // simulate a completed sync so dirty is false
        f.db.entryDao().upsert(f.db.entryDao().getById(id)!!.let { it.copy(sync = it.sync.copy(dirty = false)) })
        f.clock.now += minute
        f.repo.update(f.db.entryDao().getById(id)!!, tagIds = listOf("t2", "t3"))
        assertEquals(setOf("t2", "t3"), f.db.entryTagDao().getByEntry(id).map { it.tagId }.toSet())
        val e = f.db.entryDao().getById(id)!!
        assertTrue(e.sync.dirty)
        assertEquals(t0 + minute, e.sync.editedAt)
        assertEquals(listOf(HistoryReason.EDIT), f.repo.historyOf(id).map { it.reason })
        // null leaves tags alone
        f.repo.update(e, tagIds = null)
        assertEquals(setOf("t2", "t3"), f.db.entryTagDao().getByEntry(id).map { it.tagId }.toSet())
    }

    @Test
    fun softDeleteKeepsRowAndRecordsHistory() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense())
        f.clock.now += minute
        f.repo.softDelete(id)
        val e = assertNotNull(f.db.entryDao().getById(id))
        assertEquals(t0 + minute, e.sync.deletedAt)
        assertTrue(e.sync.dirty)
        assertEquals(listOf(HistoryReason.DELETE), f.repo.historyOf(id).map { it.reason })
        f.clock.now += minute
        f.repo.undoDelete(id)
        assertNull(f.db.entryDao().getById(id)!!.sync.deletedAt)
        assertEquals(listOf(HistoryReason.DELETE, HistoryReason.UNDELETE), f.repo.historyOf(id).map { it.reason })
    }

    @Test
    fun recentlyDeletedWindow() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense())
        f.repo.softDelete(id)
        f.clock.now = t0 + 29 * day
        assertEquals(listOf(id), f.repo.observeRecentlyDeleted(flowOf(f.clock.now)).first().map { it.id })
        f.clock.now = t0 + 31 * day
        assertTrue(f.repo.observeRecentlyDeleted(flowOf(f.clock.now)).first().isEmpty())
        assertNotNull(f.db.entryDao().getById(id))
        Unit
    }

    @Test
    fun pruneHistoryKeeps90Days() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense())
        val now = t0 + 200 * day
        f.clock.now = now
        f.db.entryHistoryDao().insert(EntryHistoryEntity(entryId = id, reason = HistoryReason.EDIT, snapshotJson = "{}", recordedAt = now - 91 * day))
        f.db.entryHistoryDao().insert(EntryHistoryEntity(entryId = id, reason = HistoryReason.EDIT, snapshotJson = "{}", recordedAt = now - 89 * day))
        f.repo.pruneHistory()
        assertEquals(listOf(now - 89 * day), f.repo.historyOf(id).map { it.recordedAt })
    }

    @Test
    fun upsertAsLocalEditRestoreStampsNow() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense(note = "local"))
        val restored = f.db.entryDao().getById(id)!!.let {
            it.copy(note = "from backup", sync = it.sync.copy(editedAt = t0 - 10 * day, dirty = false))
        }
        f.clock.now += minute
        f.repo.upsertAsLocalEdit(restored, HistoryReason.RESTORE)
        val e = f.db.entryDao().getById(id)!!
        assertEquals(t0 + minute, e.sync.editedAt)
        assertTrue(e.sync.dirty)
        assertEquals("from backup", e.note)
        val hist = f.repo.historyOf(id)
        assertEquals(listOf(HistoryReason.RESTORE), hist.map { it.reason })
        assertEquals("local", snapshot(hist[0]).note)
    }

    @Test
    fun upsertAsLocalEditKeepsEditedAtForLegacyImportAndInsertsWithoutHistory() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense())
        val base = f.db.entryDao().getById(id)!!
        f.db.entryDao().getById(id)
        val fresh = base.copy(id = "legacy1", sync = base.sync.copy(editedAt = t0 - 5 * day))
        f.repo.upsertAsLocalEdit(fresh, HistoryReason.LEGACY_IMPORT, keepEditedAt = true)
        assertEquals(t0 - 5 * day, f.db.entryDao().getById("legacy1")!!.sync.editedAt)
        assertTrue(f.db.entryDao().getById("legacy1")!!.sync.dirty)
        assertTrue(f.repo.historyOf("legacy1").isEmpty())
    }

    @Test
    fun deletingMissingEntryWritesNothing() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense(note = "keep"))
        assertFailsWith<InvalidEntry> { f.repo.softDelete("nope") }
        assertTrue(f.repo.historyOf("nope").isEmpty())
        assertEquals("keep", f.db.entryDao().getById(id)!!.note)
    }

    @Test
    fun daoCallsJoinRepositoryTransactionAndRollBack() = runBlocking {
        val f = fixture(ist)
        val entry = EntryEntity(
            id = "tx1", householdId = "h1", kind = EntryKind.EXPENSE, amountPaise = 100, walletId = "w1",
            toWalletId = null, categoryId = "c1", occurredAt = t0, occurredDate = "2026-12-10", createdBy = "u1",
            createdAt = t0, recurringRuleId = null, legacyPaymentText = null,
            sync = com.aditya.houseledger.data.SyncMeta(editedAt = t0, editedBy = "u1"),
        )
        val hist = EntryHistoryEntity(entryId = "tx1", reason = HistoryReason.EDIT, snapshotJson = "{}", recordedAt = t0)
        class Boom : RuntimeException()

        assertFailsWith<Boom> {
            f.db.writeTx {
                f.db.entryHistoryDao().insert(hist)
                f.db.entryDao().upsert(entry)
                throw Boom()
            }
        }
        assertNull(f.db.entryDao().getById("tx1"))
        assertTrue(f.db.entryHistoryDao().getByEntry("tx1").isEmpty())

        f.db.writeTx {
            f.db.entryHistoryDao().insert(hist)
            f.db.entryDao().upsert(entry)
        }
        assertNotNull(f.db.entryDao().getById("tx1"))
        assertEquals(1, f.db.entryHistoryDao().getByEntry("tx1").size)
    }

    @Test
    fun staleUpdateCannotUndeleteOrRewriteIdentity() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense(note = "orig"))
        val stale = f.db.entryDao().getById(id)!!
        f.clock.now += minute
        f.repo.softDelete(id)
        val deletedAt = f.db.entryDao().getById(id)!!.sync.deletedAt
        f.clock.now += minute
        f.repo.update(stale.copy(note = "stale edit", createdBy = "evil", createdAt = 1L, householdId = "other"))
        val e = f.db.entryDao().getById(id)!!
        assertEquals(deletedAt, e.sync.deletedAt)
        assertNotNull(e.sync.deletedAt)
        assertEquals("u1", e.createdBy)
        assertEquals(t0, e.createdAt)
        assertEquals("h1", e.householdId)
        assertEquals("stale edit", e.note)
        assertTrue(f.repo.historyOf(id).any { it.reason == HistoryReason.EDIT })
    }

    @Test
    fun addWithExistingIdKeepsIdentity() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense(note = "orig"))
        val stored = f.db.entryDao().getById(id)!!
        f.db.entryDao().upsert(stored.copy(sync = stored.sync.copy(serverUpdatedAt = 5L)))
        f.clock.now += minute
        f.repo.add(expense(note = "again").copy(id = id))
        val e = f.db.entryDao().getById(id)!!
        assertEquals(stored.createdAt, e.createdAt)
        assertEquals(stored.createdBy, e.createdBy)
        assertEquals(5L, e.sync.serverUpdatedAt)
        assertEquals("again", e.note)
        val rows = f.repo.historyOf(id)
        assertEquals(1, rows.size)
        assertEquals(HistoryReason.EDIT, rows[0].reason)
    }

    @Test
    fun softDeleteTwiceIsNoOp() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense())
        f.clock.now += minute
        f.repo.softDelete(id)
        val after = f.db.entryDao().getById(id)!!
        f.db.entryDao().upsert(after.copy(sync = after.sync.copy(dirty = false)))
        f.clock.now += minute
        f.repo.softDelete(id)
        val e = f.db.entryDao().getById(id)!!
        assertEquals(after.sync.editedAt, e.sync.editedAt)
        assertEquals(after.sync.deletedAt, e.sync.deletedAt)
        assertEquals(false, e.sync.dirty)
        assertEquals(1, f.repo.historyOf(id).size)
    }

    @Test
    fun undoLiveIsNoOp() = runBlocking {
        val f = fixture(ist)
        val id = f.repo.add(expense())
        val before = f.db.entryDao().getById(id)!!
        f.db.entryDao().upsert(before.copy(sync = before.sync.copy(dirty = false)))
        f.clock.now += minute
        f.repo.undoDelete(id)
        val e = f.db.entryDao().getById(id)!!
        assertEquals(before.sync.editedAt, e.sync.editedAt)
        assertEquals(false, e.sync.dirty)
        assertTrue(f.repo.historyOf(id).isEmpty())
    }

    @Test
    fun householdIdReadOnWrite() = runBlocking {
        val clock = FixedClock(t0)
        val db = testDb()
        val ids = Seq()
        val repo = EntryRepository(db, clock, ids, user, { db.householdDao().firstId() ?: error("no household yet") }, ist)
        val hid = com.aditya.houseledger.household.HouseholdBootstrap(db, clock, ids).ensure(user)
        val wallet = db.walletDao().observeAll().first().first()
        val cat = db.categoryDao().observeAll().first().first()
        val id = repo.add(expense().copy(walletId = wallet.id, categoryId = cat.id))
        assertEquals(hid, db.entryDao().getById(id)!!.householdId)
    }
}
