package com.aditya.houseledger.entries

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.CurrentUser
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.data.entities.EntryHistoryEntity
import com.aditya.houseledger.data.entities.EntryTagEntity
import com.aditya.houseledger.money.toOccurredDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

const val RECENTLY_DELETED_DAYS = 30
const val HISTORY_RETENTION_DAYS = 90
private const val DAY_MS = 24L * 60 * 60 * 1000

/**
 * The only door through which entries are written. Entries are never hard-deleted, and every overwrite or
 * delete copies the previous row into entry_history in the same transaction as the change.
 */
class EntryRepository(
    private val db: HouseLedgerDatabase,
    private val clock: Clock,
    private val ids: IdGenerator,
    private val user: CurrentUser,
    private val householdId: suspend () -> String,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    private val entries get() = db.entryDao()
    private val history get() = db.entryHistoryDao()
    private val entryTags get() = db.entryTagDao()

    suspend fun add(draft: EntryDraft): String {
        validate(draft.kind, draft.amountPaise, draft.walletId, draft.toWalletId, draft.categoryId)
        val now = clock.nowMs()
        val id = draft.id ?: ids.newId()
        val household = householdId()
        val entity = EntryEntity(
            id = id, householdId = household, kind = draft.kind, amountPaise = draft.amountPaise,
            walletId = draft.walletId, toWalletId = draft.toWalletId, categoryId = draft.categoryId,
            payee = draft.payee, note = draft.note, occurredAt = draft.occurredAt,
            occurredDate = toOccurredDate(draft.occurredAt, zone), createdBy = user.uid, createdAt = now,
            recurringRuleId = draft.recurringRuleId, legacyPaymentText = draft.legacyPaymentText,
            sync = SyncMeta(editedAt = now, editedBy = user.uid, deletedAt = null, dirty = true, serverUpdatedAt = null),
        )
        db.writeTx {
            // A caller-supplied id may already exist: never overwrite silently.
            val existing = entries.getById(id)
            if (existing != null) record(existing, HistoryReason.EDIT, now)
            entries.upsert(
                if (existing == null) entity else entity.copy(
                    createdAt = existing.createdAt,
                    createdBy = existing.createdBy,
                    sync = entity.sync.copy(serverUpdatedAt = existing.sync.serverUpdatedAt),
                ),
            )
            replaceTags(id, draft.tagIds)
        }
        return id
    }

    /** Overwrites an existing entry. [tagIds] null leaves the tag set untouched. */
    suspend fun update(updated: EntryEntity, tagIds: List<String>? = null) {
        validate(updated.kind, updated.amountPaise, updated.walletId, updated.toWalletId, updated.categoryId)
        val now = clock.nowMs()
        db.writeTx {
            val previous = entries.getById(updated.id) ?: throw InvalidEntry("Entry ${updated.id} does not exist")
            record(previous, HistoryReason.EDIT, now)
            entries.upsert(
                updated.copy(
                    householdId = previous.householdId,
                    createdBy = previous.createdBy,
                    createdAt = previous.createdAt,
                    occurredDate = toOccurredDate(updated.occurredAt, zone),
                    sync = updated.sync.copy(
                        editedAt = now, editedBy = user.uid, dirty = true,
                        deletedAt = previous.sync.deletedAt, serverUpdatedAt = previous.sync.serverUpdatedAt,
                    ),
                ),
            )
            if (tagIds != null) replaceTags(updated.id, tagIds)
        }
    }

    suspend fun softDelete(id: String) = setDeleted(id, deleted = true)

    suspend fun undoDelete(id: String) = setDeleted(id, deleted = false)

    /**
     * Writes [entity] as a local edit (restore, legacy import). Any existing local row is first copied to
     * history with [reason]. editedAt becomes now unless [keepEditedAt]; the row is always marked dirty.
     */
    suspend fun upsertAsLocalEdit(
        entity: EntryEntity,
        reason: HistoryReason,
        keepEditedAt: Boolean = false,
        tagIds: List<String>? = null,
    ) {
        val now = clock.nowMs()
        db.writeTx {
            val previous = entries.getById(entity.id)
            if (previous != null) record(previous, reason, now)
            entries.upsert(
                entity.copy(
                    sync = entity.sync.copy(
                        editedAt = if (keepEditedAt) entity.sync.editedAt else now,
                        editedBy = if (keepEditedAt) entity.sync.editedBy else user.uid,
                        dirty = true,
                        serverUpdatedAt = previous?.sync?.serverUpdatedAt ?: entity.sync.serverUpdatedAt,
                    ),
                ),
            )
            if (tagIds != null) replaceTags(entity.id, tagIds)
        }
    }

    /**
     * Stores [remote] as the clean local row. A differing local row (content or tags, ignoring the sync flags)
     * is copied to history as REMOTE_OVERWRITE first; an identical one only has its flags refreshed.
     * With [expectedEditedAt] set, nothing is written (returns false) unless the local row still has that
     * `editedAt`; the check runs in the same transaction as the write. Null means no guard.
     */
    suspend fun applyRemote(remote: EntryEntity, tagIds: List<String>, expectedEditedAt: Long? = null): Boolean {
        val now = clock.nowMs()
        val incoming = remote.copy(sync = remote.sync.copy(dirty = false))
        val wantedTags = tagIds.distinct().sorted()
        return db.writeTx {
            val previous = entries.getById(incoming.id)
            if (expectedEditedAt != null && previous?.sync?.editedAt != expectedEditedAt) return@writeTx false
            val localTags = entryTags.getByEntry(incoming.id).map { it.tagId }.sorted()
            val sameContent = previous != null && localTags == wantedTags &&
                previous.ignoringSyncFlags() == incoming.ignoringSyncFlags()
            if (previous != null && sameContent && !previous.sync.dirty &&
                previous.sync.serverUpdatedAt == incoming.sync.serverUpdatedAt
            ) {
                return@writeTx true
            }
            if (previous != null && !sameContent) record(previous, HistoryReason.REMOTE_OVERWRITE, now)
            entries.upsert(incoming)
            if (!sameContent) replaceTags(incoming.id, wantedTags)
            true
        }
    }

    /** Records [snapshot] in entry_history under [reason] without touching the entry itself (e.g. an import clash). */
    suspend fun recordHistory(entryId: String, reason: HistoryReason, snapshot: EntryEntity) {
        require(entryId == snapshot.id) { "History snapshot belongs to a different entry" }
        record(snapshot, reason, clock.nowMs())
    }

    /** The snapshot of the most recent history row of [entryId] recorded under [reason], if any. */
    suspend fun latestHistorySnapshot(entryId: String, reason: HistoryReason): EntryEntity? =
        history.getByEntry(entryId).lastOrNull { it.reason == reason }
            ?.let { Json.decodeFromString(EntryEntity.serializer(), it.snapshotJson) }

    /**
     * Entries deleted within [RECENTLY_DELETED_DAYS] days of the latest value of [now], newest deletion first.
     * The cutoff follows [now], so a screen that stays open ages rows out as the flow ticks.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeRecentlyDeleted(now: Flow<Long>): Flow<List<EntryEntity>> =
        now.distinctUntilChanged().flatMapLatest { at -> entries.observeDeletedSince(at - RECENTLY_DELETED_DAYS * DAY_MS) }

    suspend fun historyOf(entryId: String): List<EntryHistoryEntity> = history.getByEntry(entryId)

    suspend fun pruneHistory() {
        history.deleteRecordedBefore(clock.nowMs() - HISTORY_RETENTION_DAYS * DAY_MS)
    }

    private suspend fun setDeleted(id: String, deleted: Boolean) {
        val now = clock.nowMs()
        db.writeTx {
            val previous = entries.getById(id) ?: throw InvalidEntry("Entry $id does not exist")
            if ((previous.sync.deletedAt != null) == deleted) return@writeTx // already in the requested state
            record(previous, if (deleted) HistoryReason.DELETE else HistoryReason.UNDELETE, now)
            entries.upsert(
                previous.copy(
                    sync = previous.sync.copy(
                        editedAt = now, editedBy = user.uid, deletedAt = if (deleted) now else null, dirty = true,
                    ),
                ),
            )
        }
    }

    private fun EntryEntity.ignoringSyncFlags() = copy(sync = sync.copy(dirty = false, serverUpdatedAt = null))

    private suspend fun record(previous: EntryEntity, reason: HistoryReason, now: Long) {
        history.insert(
            EntryHistoryEntity(
                entryId = previous.id, reason = reason,
                snapshotJson = Json.encodeToString(EntryEntity.serializer(), previous), recordedAt = now,
            ),
        )
    }

    private suspend fun replaceTags(entryId: String, tagIds: List<String>) {
        entryTags.deleteByEntry(entryId)
        tagIds.distinct().forEach { entryTags.insert(EntryTagEntity(entryId, it)) }
    }

    private fun validate(kind: EntryKind, amount: Long, walletId: String, toWalletId: String?, categoryId: String?) {
        if (walletId.isBlank()) throw InvalidEntry("Wallet is required")
        when (kind) {
            EntryKind.EXPENSE, EntryKind.INCOME -> {
                if (amount <= 0) throw InvalidEntry("Amount must be greater than zero")
                if (categoryId.isNullOrBlank()) throw InvalidEntry("Category is required")
            }
            EntryKind.TRANSFER -> {
                if (amount <= 0) throw InvalidEntry("Amount must be greater than zero")
                if (toWalletId.isNullOrBlank() || toWalletId == walletId) throw InvalidEntry("Transfer needs a different destination wallet")
            }
            EntryKind.ADJUSTMENT -> if (amount == 0L) throw InvalidEntry("Adjustment amount cannot be zero")
        }
    }
}

/** The single write-transaction wrapper: DAO calls made inside [block] run in one immediate transaction. */
internal suspend fun <T> HouseLedgerDatabase.writeTx(block: suspend () -> T): T =
    useWriterConnection { it.immediateTransaction { withContext(InWriteTx()) { block() } } }

/** Coroutine-context marker present while running inside [writeTx]; lets VACUUM-style work refuse to start there. */
internal class InWriteTx : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<InWriteTx>
}
