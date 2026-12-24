package com.aditya.houseledger.sync

import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.HouseholdEntity
import com.aditya.houseledger.data.entities.MemberEntity
import com.aditya.houseledger.data.entities.SyncFailureEntity
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.entries.writeTx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

data class PushReport(val pushed: Int, val remoteWon: Int, val failed: Int)
data class PullReport(val applied: Int, val keptLocal: Int, val unchanged: Int)
data class SyncReport(val push: PushReport, val pull: PullReport)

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
    /**
     * Runs [action] once no sync run is in flight, holding the lock so none can start meanwhile. Waits at most
     * [timeoutMs]; after that it runs [action] anyway, and a run still going then fails on the closed database
     * before its markClean, leaving its rows dirty.
     *
     * Not cancellable: the caller (sign-out) has already dropped the session, so a cancel while waiting must not skip
     * [action] and leave the database open. The lock is tracked by a flag set right after it is taken, so a timeout
     * firing at that same instant cannot leave it held.
     */
    suspend fun runWhenIdle(timeoutMs: Long, action: () -> Unit) = withContext(NonCancellable) {
        var got = false
        try {
            withTimeoutOrNull(timeoutMs) {
                lock.lock()
                got = true
            }
            action()
        } finally {
            if (got) lock.unlock()
        }
    }

    private val lost = MutableStateFlow(false)

    /**
     * True once the cloud has said the user is no longer in this household. Nothing is recorded as a failure then, and
     * rows waiting to upload keep waiting. A sync that works again clears it.
     */
    val membershipLost: StateFlow<Boolean> = lost.asStateFlow()

    /** One run under the lock. */
    private suspend fun <T> run(block: suspend () -> T): T = lock.withLock {
        try {
            block()
        } catch (e: CloudError.NotAMember) {
            lost.value = true
            throw e
        }
    }

    /** Runs [block], which moves this phone to another household, while no sync is running; afterwards the user is a member again. */
    suspend fun <T> switchHousehold(block: suspend () -> T): T = lock.withLock { block().also { lost.value = false } }

    /** Brings the household's name and members up to date without a whole sync. */
    suspend fun refreshHousehold() = run {
        cloud.readHousehold(householdId())?.let { projectHousehold(it) }
        Unit
    }

    private val failures get() = db.syncFailureDao()

    /** A synced table seen through the engine: its dirty rows as documents, and how to store a winning remote doc. */
    private class Syncable(
        val collection: CloudCollection,
        val dirtyRows: suspend () -> List<LocalRow>,
        val markClean: suspend (id: String, editedAt: Long, serverUpdatedAt: Long) -> Int,
        /** Stores the winning remote doc as clean, but only if the local row still has [expectedEditedAt]; false if it bailed. */
        val applyRemote: suspend (hid: String, doc: RemoteDoc, expectedEditedAt: Long) -> Boolean,
        /** Decides and applies one pulled doc. Throws [IllegalArgumentException] if the doc cannot be mapped. */
        val pull: suspend (hid: String, doc: RemoteDoc) -> PullResult,
    )

    private enum class PullResult { APPLIED, KEPT_LOCAL, UNCHANGED, UNCHANGED_DIRTY }

    private class LocalRow(val id: String, val editedAt: Long, val editedBy: String, val fields: JsonObject)

    // Referenced rows first: wallets, categories and tags before the entries that point at them.
    private val syncables: List<Syncable> = listOf(
        Syncable(
            CloudCollection.WALLETS,
            { db.walletDao().getDirty().map { LocalRow(it.id, it.sync.editedAt, it.sync.editedBy, CloudMapping.walletToFields(it)) } },
            { id, at, server -> db.walletDao().markClean(id, at, server) },
            { hid, doc, expected -> guardedUpsert(expected, { db.walletDao().getById(doc.id)?.sync?.editedAt }) { db.walletDao().upsert(CloudMapping.walletFromDoc(hid, doc)) } },
            { hid, doc -> pullSimple(hid, doc, CloudMapping::walletFromDoc, { db.walletDao().getById(it) }, { e -> e.sync }, { e, m -> e.copy(sync = m) }) { db.walletDao().upsert(it) } },
        ),
        Syncable(
            CloudCollection.CATEGORIES,
            { db.categoryDao().getDirty().map { LocalRow(it.id, it.sync.editedAt, it.sync.editedBy, CloudMapping.categoryToFields(it)) } },
            { id, at, server -> db.categoryDao().markClean(id, at, server) },
            { hid, doc, expected -> guardedUpsert(expected, { db.categoryDao().getById(doc.id)?.sync?.editedAt }) { db.categoryDao().upsert(CloudMapping.categoryFromDoc(hid, doc)) } },
            { hid, doc -> pullSimple(hid, doc, CloudMapping::categoryFromDoc, { db.categoryDao().getById(it) }, { e -> e.sync }, { e, m -> e.copy(sync = m) }) { db.categoryDao().upsert(it) } },
        ),
        Syncable(
            CloudCollection.TAGS,
            { db.tagDao().getDirty().map { LocalRow(it.id, it.sync.editedAt, it.sync.editedBy, CloudMapping.tagToFields(it)) } },
            { id, at, server -> db.tagDao().markClean(id, at, server) },
            { hid, doc, expected -> guardedUpsert(expected, { db.tagDao().getById(doc.id)?.sync?.editedAt }) { db.tagDao().upsert(CloudMapping.tagFromDoc(hid, doc)) } },
            { hid, doc -> pullSimple(hid, doc, CloudMapping::tagFromDoc, { db.tagDao().getById(it) }, { e -> e.sync }, { e, m -> e.copy(sync = m) }) { db.tagDao().upsert(it) } },
        ),
        Syncable(
            CloudCollection.BUDGETS,
            { db.budgetDao().getDirty().map { LocalRow(it.id, it.sync.editedAt, it.sync.editedBy, CloudMapping.budgetToFields(it)) } },
            { id, at, server -> db.budgetDao().markClean(id, at, server) },
            { hid, doc, expected -> guardedUpsert(expected, { db.budgetDao().getById(doc.id)?.sync?.editedAt }) { db.budgetDao().upsert(CloudMapping.budgetFromDoc(hid, doc)) } },
            { hid, doc -> pullSimple(hid, doc, CloudMapping::budgetFromDoc, { db.budgetDao().getById(it) }, { e -> e.sync }, { e, m -> e.copy(sync = m) }) { db.budgetDao().upsert(it) } },
        ),
        Syncable(
            CloudCollection.RECURRING,
            { db.recurringRuleDao().getDirty().map { LocalRow(it.id, it.sync.editedAt, it.sync.editedBy, CloudMapping.recurringToFields(it)) } },
            { id, at, server -> db.recurringRuleDao().markClean(id, at, server) },
            { hid, doc, expected -> guardedUpsert(expected, { db.recurringRuleDao().getById(doc.id)?.sync?.editedAt }) { db.recurringRuleDao().upsert(CloudMapping.recurringFromDoc(hid, doc)) } },
            { hid, doc -> pullSimple(hid, doc, CloudMapping::recurringFromDoc, { db.recurringRuleDao().getById(it) }, { e -> e.sync }, { e, m -> e.copy(sync = m) }) { db.recurringRuleDao().upsert(it) } },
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
            { hid, doc -> pullEntry(hid, doc) },
        ),
    )

    /** Check and write in one transaction, so a local edit cannot slip in between and be overwritten. */
    private suspend fun guardedUpsert(expected: Long?, currentEditedAt: suspend () -> Long?, write: suspend () -> Unit): Boolean =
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
    suspend fun push(force: Boolean = false): PushReport = run { pushUnlocked(force) }

    private suspend fun pushUnlocked(force: Boolean): PushReport {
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
        return PushReport(pushed, remoteWon, failed)
    }

    /**
     * Pulls every collection from its cursor (minus a 5 minute overlap, because server timestamps can commit out of
     * order), then refreshes the household doc and its members. A doc that cannot be mapped is recorded in
     * sync_failures and skipped; the cursor still moves past it.
     */
    suspend fun pull(): PullReport = run { pullUnlocked() }

    private suspend fun pullUnlocked(): PullReport {
        val hid = householdId()
        var applied = 0
        var kept = 0
        var unchanged = 0
        for (syncable in syncables) {
            val path = syncable.collection.path
            val key = "sync.cursor.$path"
            val cursor = db.syncStateDao().getByKey(key)?.value?.toLongOrNull() ?: 0L
            var newest = cursor
            for (doc in cloud.pullSince(hid, syncable.collection, maxOf(0L, cursor - OVERLAP_MS))) {
                doc.updatedAtMs?.let { newest = maxOf(newest, it) }
                try {
                    when (syncable.pull(hid, doc)) {
                        PullResult.APPLIED -> { applied++; failures.delete(path, doc.id) }
                        PullResult.UNCHANGED -> { unchanged++; failures.delete(path, doc.id) }
                        // A dirty row keeps its push failure and backoff until it actually pushes.
                        PullResult.UNCHANGED_DIRTY -> unchanged++
                        PullResult.KEPT_LOCAL -> kept++
                    }
                } catch (e: IllegalArgumentException) {
                    // The overlap window re-fetches a poison doc on every pull; only a due failure counts as an attempt.
                    val previous = failures.getById(path, doc.id)
                    if (previous == null || previous.nextAttemptAt <= clock.nowMs()) recordFailure(path, doc.id, previous, e)
                }
            }
            if (newest != cursor) db.syncStateDao().upsert(SyncStateEntity(key, newest.toString()))
        }
        cloud.readHousehold(hid)?.let { projectHousehold(it) }
        return PullReport(applied, kept, unchanged)
    }

    /** Members are a local projection of the household doc: rows missing from the cloud doc are removed. */
    private suspend fun projectHousehold(h: RemoteHousehold) = db.writeTx {
        db.householdDao().upsert(HouseholdEntity(h.id, h.name, h.ownerUid, h.createdAt))
        h.members.forEach { db.memberDao().upsert(MemberEntity(h.id, it.uid, it.name, it.colour, it.role, it.joinedAt)) }
        db.memberDao().deleteNotIn(h.id, h.members.map { it.uid })
    }

    private suspend fun <E : Any> pullSimple(
        hid: String,
        doc: RemoteDoc,
        decode: (String, RemoteDoc) -> E,
        load: suspend (String) -> E?,
        syncOf: (E) -> SyncMeta,
        withSync: (E, SyncMeta) -> E,
        write: suspend (E) -> Unit,
    ): PullResult {
        val incoming = decode(hid, doc)
        val local = load(doc.id)
        val same = local != null && withSync(local, comparable(syncOf(local))) == withSync(incoming, comparable(syncOf(incoming)))
        decide(local?.let(syncOf), syncOf(incoming), same)?.let { return it }
        val done = guardedUpsert(local?.let { syncOf(it).editedAt }, { load(doc.id)?.let { syncOf(it).editedAt } }) { write(incoming) }
        return if (done) PullResult.APPLIED else PullResult.KEPT_LOCAL
    }

    private suspend fun pullEntry(hid: String, doc: RemoteDoc): PullResult {
        val (incoming, tags) = CloudMapping.entryFromDoc(hid, doc)
        val local = db.entryDao().getById(doc.id)
        val same = local != null && db.entryTagDao().getByEntry(local.id).map { it.tagId }.sorted() == tags &&
            local.copy(sync = comparable(local.sync)) == incoming.copy(sync = comparable(incoming.sync))
        decide(local?.sync, incoming.sync, same)?.let { return it }
        return if (entries.applyRemote(incoming, tags, local?.sync?.editedAt)) PullResult.APPLIED else PullResult.KEPT_LOCAL
    }

    /** Null means "apply the remote doc"; otherwise the final result. A missing local row is always applied. */
    private fun decide(local: SyncMeta?, remote: SyncMeta, identical: Boolean): PullResult? = when {
        local == null -> null
        local.dirty && !ConflictRule.remoteWins(remote.editedAt, remote.editedBy, local.editedAt, local.editedBy) -> PullResult.KEPT_LOCAL
        identical -> if (local.dirty) PullResult.UNCHANGED_DIRTY else PullResult.UNCHANGED
        else -> null
    }

    /** Local-only bookkeeping is not content. */
    private fun comparable(m: SyncMeta) = m.copy(dirty = false, serverUpdatedAt = null)

    /**
     * Push, pull, and push again while there is something to send (the pull may have left dirty rows, or the user
     * edited meanwhile), at most 3 rounds. A cloud exception ends the run and leaves `sync.lastSuccessAt` alone.
     */
    suspend fun syncOnce(): SyncReport = run {
        var push = PushReport(0, 0, 0)
        var pull = PullReport(0, 0, 0)
        for (round in 1..MAX_ROUNDS) {
            push = push.plus(pushUnlocked(false))
            pull = pull.plus(pullUnlocked())
            if (!hasDispatchableDirtyRows()) break
        }
        db.syncStateDao().upsert(SyncStateEntity("sync.lastSuccessAt", clock.nowMs().toString()))
        lost.value = false
        SyncReport(push, pull)
    }

    private suspend fun hasDispatchableDirtyRows(): Boolean {
        val now = clock.nowMs()
        return syncables.any { s ->
            s.dirtyRows().any { r -> failures.getById(s.collection.path, r.id).let { it == null || it.nextAttemptAt <= now } }
        }
    }

    private fun PushReport.plus(o: PushReport) = PushReport(pushed + o.pushed, remoteWon + o.remoteWon, failed + o.failed)
    private fun PullReport.plus(o: PullReport) = PullReport(applied + o.applied, keptLocal + o.keptLocal, unchanged + o.unchanged)

    private companion object {
        const val OVERLAP_MS = 300_000L
        const val MAX_ROUNDS = 3
    }

    /**
     * Tries one failed row again now, ignoring its backoff. A dirty row is pushed. A row that is not dirty came from a
     * pull (a cloud document that could not be read): it is fetched and applied again. If the document is gone from the
     * cloud there is nothing left to apply, and the failure is cleared. A row that fails again stays in sync_failures
     * with one more attempt. Cloud errors from the fetch propagate to the caller (the failure row stays as it was).
     */
    suspend fun retry(collection: CloudCollection, rowId: String) {
        run {
            val syncable = syncables.first { it.collection == collection }
            val hid = householdId()
            val row = syncable.dirtyRows().firstOrNull { it.id == rowId }
            val failure = failures.getById(collection.path, rowId)
            if (row != null) {
                pushRow(hid, syncable, row, failure)
                return@run
            }
            if (failure == null) return@run
            val doc = cloud.pullSince(hid, collection, 0L).firstOrNull { it.id == rowId }
            if (doc == null) {
                failures.delete(collection.path, rowId)
                return@run
            }
            try {
                syncable.pull(hid, doc)
                failures.delete(collection.path, rowId)
            } catch (e: IllegalArgumentException) {
                recordFailure(collection.path, rowId, failure, e)
            }
        }
    }

    /** Ids in [collection] still waiting to upload. A failed row that is not among them failed while downloading. */
    suspend fun waitingToUpload(collection: CloudCollection): Set<String> =
        syncables.first { it.collection == collection }.dirtyRows().mapTo(HashSet()) { it.id }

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
        } catch (e: CloudError.NotAMember) {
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
