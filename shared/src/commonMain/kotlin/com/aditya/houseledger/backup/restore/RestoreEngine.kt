package com.aditya.houseledger.backup.restore

import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.backup.points.RestorePoints
import com.aditya.houseledger.backup.snapshot.BackupSnapshot
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.CurrentUser
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.entries.writeTx

/**
 * MERGE keeps local state unless the backup copy is newer: a row is overwritten when the backup's editedAt is greater
 * than the local row's. A local tombstone counts as a row whose editedAt is the delete time, so a backup copy made
 * before a deliberate delete leaves it deleted, and a newer one revives it.
 * REPLACE is a full rollback to the backup: it does the same, but every row alive in the backup whose local row is a
 * tombstone is revived regardless of editedAt, and live local rows absent from the backup are soft-deleted.
 */
enum class RestoreMode { MERGE, REPLACE }

data class RestorePreview(
    val entryCount: Int,
    val deletedCount: Int,
    val firstDate: String?,
    val lastDate: String?,
    val totalBalancePaise: Long,
    val householdId: String,
    /** Entries the chosen mode would bring back from a local tombstone (see [RestoreMode]). */
    val entriesToRevive: Int,
)

/**
 * Counts cover entries only. [added] is entries truly missing locally; [revived] is entries brought back from a
 * local tombstone (the backup copy is alive, the local row was deleted).
 */
data class RestoreResult(
    val added: Int,
    val revived: Int,
    val replaced: Int,
    val unchanged: Int,
    val softDeleted: Int,
    val beforeRestorePointId: String,
    /** False when the safety copy taken just before this restore failed its integrity check. */
    val beforeRestorePointHealthy: Boolean = true,
)

/**
 * Writes a [BackupSnapshot] back into the database. Every restored row becomes a local edit (editedAt = now,
 * dirty), so it syncs out like any other change. Entries go through [EntryRepository.upsertAsLocalEdit], which
 * keeps the overwritten row in entry_history.
 */
class RestoreEngine(
    private val db: HouseLedgerDatabase,
    private val entries: EntryRepository,
    private val points: RestorePoints,
    private val clock: Clock,
    private val user: CurrentUser,
) {
    suspend fun preview(snapshot: BackupSnapshot, mode: RestoreMode): RestorePreview {
        val alive = snapshot.entries.filter { it.sync.deletedAt == null }
        // Same rule as LedgerDao.totalBalance: all wallets' opening balances, plus live entries; transfers net to zero.
        val balance = snapshot.wallets.sumOf { it.openingBalancePaise } + alive.sumOf {
            when (it.kind) {
                EntryKind.INCOME, EntryKind.ADJUSTMENT -> it.amountPaise
                EntryKind.EXPENSE -> -it.amountPaise
                EntryKind.TRANSFER -> 0L
            }
        }
        val localDeleted = db.entryDao().getAll().filter { it.sync.deletedAt != null }.associateBy { it.id }
        return RestorePreview(
            entryCount = alive.size,
            deletedCount = snapshot.entries.size - alive.size,
            firstDate = alive.minOfOrNull { it.occurredDate },
            lastDate = alive.maxOfOrNull { it.occurredDate },
            totalBalancePaise = balance,
            householdId = snapshot.manifest.householdId,
            entriesToRevive = alive.count { b -> localDeleted[b.id]?.let { revives(b.sync, it.sync, mode) } == true },
        )
    }

    suspend fun apply(snapshot: BackupSnapshot, mode: RestoreMode): RestoreResult {
        // Refuse before taking a point: nothing to undo, and no pointless point.
        val localHousehold = db.householdDao().firstId()
        check(localHousehold == null || localHousehold == snapshot.manifest.householdId) { "different household" }

        // Outside the transaction: the point's VACUUM INTO cannot run inside one. If it fails nothing has changed.
        val point = points.create(PointKind.BEFORE_ACTION, "before restore")

        val now = clock.nowMs()
        val counts = db.writeTx { applyAll(snapshot, mode, now) }
        return counts.copy(beforeRestorePointId = point.id, beforeRestorePointHealthy = point.healthy)
    }

    private suspend fun applyAll(snapshot: BackupSnapshot, mode: RestoreMode, now: Long): RestoreResult {
        snapshot.household.forEach { h -> if (db.householdDao().getById(h.id) == null) db.householdDao().insert(h) }
        snapshot.members.forEach { m ->
            if (db.memberDao().getById(m.householdId, m.uid) == null) db.memberDao().insert(m)
        }
        mergeSynced(snapshot.wallets, db.walletDao().getAll(), mode, now, { it.id }, { it.sync }, { r, s -> r.copy(sync = s) }) {
            db.walletDao().upsert(it)
        }
        mergeSynced(snapshot.categories, db.categoryDao().getAll(), mode, now, { it.id }, { it.sync }, { r, s -> r.copy(sync = s) }) {
            db.categoryDao().upsert(it)
        }
        mergeSynced(snapshot.tags, db.tagDao().getAll(), mode, now, { it.id }, { it.sync }, { r, s -> r.copy(sync = s) }) {
            db.tagDao().upsert(it)
        }
        mergeSynced(snapshot.budgets, db.budgetDao().getAll(), mode, now, { it.id }, { it.sync }, { r, s -> r.copy(sync = s) }) {
            db.budgetDao().upsert(it)
        }
        mergeSynced(snapshot.recurringRules, db.recurringRuleDao().getAll(), mode, now, { it.id }, { it.sync }, { r, s -> r.copy(sync = s) }) {
            db.recurringRuleDao().upsert(it)
        }
        return applyEntries(snapshot, mode, now)
    }

    /** Backup row alive, local row a tombstone, and (REPLACE, or the backup copy is newer than the delete). */
    private fun revives(backup: SyncMeta, local: SyncMeta, mode: RestoreMode) =
        backup.deletedAt == null && local.deletedAt != null &&
            (mode == RestoreMode.REPLACE || backup.editedAt > local.editedAt)

    private suspend fun applyEntries(snapshot: BackupSnapshot, mode: RestoreMode, now: Long): RestoreResult {
        val local = db.entryDao().getAll().associateBy { it.id }
        val tagsByEntry = snapshot.entryTags.groupBy({ it.entryId }, { it.tagId })
        var added = 0
        var revived = 0
        var replaced = 0
        var unchanged = 0
        var softDeleted = 0
        for (backup in snapshot.entries) {
            val mine = local[backup.id]
            val insert = mine == null
            val revive = mine != null && revives(backup.sync, mine.sync, mode)
            val overwrite = mine != null && mine.sync.deletedAt == null && backup.sync.editedAt > mine.sync.editedAt
            if (!insert && !revive && !overwrite) {
                unchanged++
                continue
            }
            entries.upsertAsLocalEdit(backup, HistoryReason.RESTORE, tagIds = tagsByEntry[backup.id].orEmpty())
            when {
                insert -> added++
                revive -> revived++
                else -> replaced++
            }
        }
        if (mode == RestoreMode.REPLACE) {
            val inBackup = snapshot.entries.mapTo(HashSet()) { it.id }
            for (mine in local.values) {
                if (mine.id in inBackup || mine.sync.deletedAt != null) continue
                entries.upsertAsLocalEdit(
                    mine.copy(sync = mine.sync.copy(deletedAt = now)), HistoryReason.RESTORE,
                )
                softDeleted++
            }
        }
        return RestoreResult(added, revived, replaced, unchanged, softDeleted, beforeRestorePointId = "")
    }

    /** Same MERGE/REPLACE rules as entries, for tables without history. Rows are stamped as local edits. */
    private suspend fun <T> mergeSynced(
        backup: List<T>,
        local: List<T>,
        mode: RestoreMode,
        now: Long,
        id: (T) -> String,
        sync: (T) -> SyncMeta,
        withSync: (T, SyncMeta) -> T,
        write: suspend (T) -> Unit,
    ) {
        val mineById = local.associateBy(id)
        for (row in backup) {
            val mine = mineById[id(row)]
            val insert = mine == null
            val revive = mine != null && revives(sync(row), sync(mine), mode)
            val overwrite = mine != null && sync(mine).deletedAt == null && sync(row).editedAt > sync(mine).editedAt
            if (!insert && !revive && !overwrite) continue
            val stamped = sync(row).copy(
                editedAt = now, editedBy = user.uid, dirty = true,
                serverUpdatedAt = mine?.let { sync(it).serverUpdatedAt } ?: sync(row).serverUpdatedAt,
            )
            write(withSync(row, stamped))
        }
        if (mode == RestoreMode.REPLACE) {
            val inBackup = backup.mapTo(HashSet(), id)
            for (mine in local) {
                if (id(mine) in inBackup || sync(mine).deletedAt != null) continue
                write(withSync(mine, sync(mine).copy(editedAt = now, editedBy = user.uid, deletedAt = now, dirty = true)))
            }
        }
    }
}
