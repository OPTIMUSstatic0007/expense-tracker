package com.aditya.houseledger.sync

import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.entities.SyncFailureEntity
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.entries.writeTx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

data class PushReport(val pushed: Int, val remoteWon: Int, val failed: Int)

/**
 * Pushes dirty rows to the cloud. A row is read, pushed, and only then written back; no database transaction is
 * open across a cloud call. Failures are recorded per row in sync_failures and never dropped.
 */
class SyncEngine(
    private val db: HouseLedgerDatabase,
    private val cloud: CloudStore,
    private val entries: EntryRepository,
    private val clock: Clock,
    private val householdId: suspend () -> String,
) {
    /** One run at a time: push and (later) pull share this lock so they never interleave. */
    private val lock = Mutex()
    private val failures get() = db.syncFailureDao()

    /** A synced table seen through the engine: its dirty rows as documents, and how to store a winning remote doc. */
    private class Syncable(
        val collection: CloudCollection,
        val dirtyRows: suspend () -> List<LocalRow>,
        val markClean: suspend (id: String, editedAt: Long, serverUpdatedAt: Long) -> Int,
        /** Stores the winning remote doc as clean, but only if the local row still has [expectedEditedAt]; false if it bailed. */
        val applyRemote: suspend (hid: String, doc: RemoteDoc, expectedEditedAt: Long) -> Boolean,
    )

    private class LocalRow(val id: String, val editedAt: Long, val editedBy: String, val fields: JsonObject)

    // Referenced rows first: wallets, categories and tags before the entries that point at them.
    private val syncables: List<Syncable> = listOf(
        Syncable(
            CloudCollection.WALLETS,
            { db.walletDao().getDirty().map { LocalRow(it.id, it.sync.editedAt, it.sync.editedBy, CloudMapping.walletToFields(it)) } },
            { id, at, server -> db.walletDao().markClean(id, at, server) },
            { hid, doc, expected -> guardedUpsert(expected, { db.walletDao().getById(doc.id)?.sync?.editedAt }) { db.walletDao().upsert(CloudMapping.walletFromDoc(hid, doc)) } },
        ),
        Syncable(
            CloudCollection.CATEGORIES,
            { db.categoryDao().getDirty().map { LocalRow(it.id, it.sync.editedAt, it.sync.editedBy, CloudMapping.categoryToFields(it)) } },
            { id, at, server -> db.categoryDao().markClean(id, at, server) },
            { hid, doc, expected -> guardedUpsert(expected, { db.categoryDao().getById(doc.id)?.sync?.editedAt }) { db.categoryDao().upsert(CloudMapping.categoryFromDoc(hid, doc)) } },
        ),
        Syncable(
            CloudCollection.TAGS,
            { db.tagDao().getDirty().map { LocalRow(it.id, it.sync.editedAt, it.sync.editedBy, CloudMapping.tagToFields(it)) } },
            { id, at, server -> db.tagDao().markClean(id, at, server) },
            { hid, doc, expected -> guardedUpsert(expected, { db.tagDao().getById(doc.id)?.sync?.editedAt }) { db.tagDao().upsert(CloudMapping.tagFromDoc(hid, doc)) } },
        ),
        Syncable(
            CloudCollection.BUDGETS,
            { db.budgetDao().getDirty().map { LocalRow(it.id, it.sync.editedAt, it.sync.editedBy, CloudMapping.budgetToFields(it)) } },
            { id, at, server -> db.budgetDao().markClean(id, at, server) },
            { hid, doc, expected -> guardedUpsert(expected, { db.budgetDao().getById(doc.id)?.sync?.editedAt }) { db.budgetDao().upsert(CloudMapping.budgetFromDoc(hid, doc)) } },
        ),
        Syncable(
            CloudCollection.RECURRING,
            { db.recurringRuleDao().getDirty().map { LocalRow(it.id, it.sync.editedAt, it.sync.editedBy, CloudMapping.recurringToFields(it)) } },
            { id, at, server -> db.recurringRuleDao().markClean(id, at, server) },
            { hid, doc, expected -> guardedUpsert(expected, { db.recurringRuleDao().getById(doc.id)?.sync?.editedAt }) { db.recurringRuleDao().upsert(CloudMapping.recurringFromDoc(hid, doc)) } },
        ),
        Syncable(
            CloudCollection.ENTRIES,
            {
                db.entryDao().getDirty().map { e ->
                    val tags = db.entryTagDao().getByEntry(e.id).map { it.tagId }
                    LocalRow(e.id, e.sync.editedAt, e.sync.editedBy, CloudMapping.entryToFields(e, tags))
                }
            },
            { id, at, server -> db.entryDao().markClean(id, at, server) },
            { hid, doc, expected ->
                val (entry, tagIds) = CloudMapping.entryFromDoc(hid, doc)
                entries.applyRemote(entry, tagIds, expected)
            },
        ),
    )

    /** Check and write in one transaction, so a local edit cannot slip in between and be overwritten. */
    private suspend fun guardedUpsert(expected: Long, currentEditedAt: suspend () -> Long?, write: suspend () -> Unit): Boolean =
        db.writeTx {
            if (currentEditedAt() != expected) return@writeTx false
            write()
            true
        }

    /**
     * Pushes every dirty row whose failure row is absent or due (all of them when [force]).
     * One row failing never stops the others. If the database is closed under the run (sign-out), the run
     * stops with that exception and the rows stay dirty.
     */
    suspend fun push(force: Boolean = false): PushReport = lock.withLock {
        val hid = householdId()
        var pushed = 0
        var remoteWon = 0
        var failed = 0
        val now = clock.nowMs()
        for (syncable in syncables) {
            for (row in syncable.dirtyRows()) {
                val failure = failures.getById(syncable.collection.path, row.id)
                if (!force && failure != null && failure.nextAttemptAt > now) continue
                when (pushRow(hid, syncable, row, failure)) {
                    RowResult.PUSHED -> pushed++
                    RowResult.REMOTE_WON -> remoteWon++
                    RowResult.FAILED -> failed++
                    RowResult.SKIPPED -> Unit
                }
            }
        }
        PushReport(pushed, remoteWon, failed)
    }

    /** Pushes one row now, ignoring its backoff. */
    suspend fun retry(collection: CloudCollection, rowId: String) {
        lock.withLock {
            val syncable = syncables.first { it.collection == collection }
            val row = syncable.dirtyRows().firstOrNull { it.id == rowId } ?: return@withLock
            pushRow(householdId(), syncable, row, failures.getById(collection.path, rowId))
        }
    }

    private enum class RowResult { PUSHED, REMOTE_WON, FAILED, SKIPPED }

    private suspend fun pushRow(hid: String, syncable: Syncable, row: LocalRow, failure: SyncFailureEntity?): RowResult {
        val table = syncable.collection.path
        try {
            val outcome = cloud.push(hid, syncable.collection, row.id, row.fields) { remote ->
                ConflictRule.remoteWins(remote.editedAt(), remote.editedBy(), row.editedAt, row.editedBy)
            }
            return when (outcome) {
                is PushOutcome.Written -> {
                    // 0 rows updated means the row was edited during the push: it stays dirty for the next push.
                    syncable.markClean(row.id, row.editedAt, outcome.serverUpdatedAtMs)
                    failures.delete(table, row.id)
                    RowResult.PUSHED
                }
                is PushOutcome.RemoteWon -> {
                    // Bails (row stays dirty, failure row kept) if the row changed locally while we were away:
                    // the next push compares the new version against the remote again.
                    if (syncable.applyRemote(hid, outcome.remote, row.editedAt)) {
                        failures.delete(table, row.id)
                        RowResult.REMOTE_WON
                    } else {
                        RowResult.SKIPPED
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordFailure(table, row.id, failure, e)
            return RowResult.FAILED
        }
    }

    /** If the database itself is gone, this write throws and ends the run, which is what we want. */
    private suspend fun recordFailure(table: String, rowId: String, previous: SyncFailureEntity?, error: Exception) {
        val now = clock.nowMs()
        val attempts = (previous?.attempts ?: 0) + 1
        try {
            failures.upsert(
                SyncFailureEntity(
                    tableName = table, rowId = rowId, error = error.message ?: error::class.simpleName.orEmpty(),
                    attempts = attempts, lastAttemptAt = now, nextAttemptAt = now + Backoff.delayAfter(attempts),
                ),
            )
        } catch (storage: Exception) {
            if (storage is CancellationException) throw storage
            storage.addSuppressed(error)
            throw storage
        }
    }

    private fun RemoteDoc.editedAt(): Long = (fields["editedAt"] as? JsonPrimitive)?.longOrNull ?: 0L
    private fun RemoteDoc.editedBy(): String = (fields["editedBy"] as? JsonPrimitive)?.content.orEmpty()
}
