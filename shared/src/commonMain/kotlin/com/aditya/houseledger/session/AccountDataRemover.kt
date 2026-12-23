package com.aditya.houseledger.session

import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.core.Clock
import kotlinx.coroutines.flow.first

sealed interface RemovalCheck {
    /** Unsynced rows exist; removing now would lose them. */
    data class BlockedDirty(val dirtyRows: Int) : RemovalCheck
    /** No off-phone backup in the last 24 hours. */
    data class NeedsRecentBackup(val lastBackupAt: Long?) : RemovalCheck
    data object Ready : RemovalCheck
}

/**
 * Removes the signed-in account's local data, but only when nothing unsynced would be lost and a recent
 * off-phone backup exists. Restore points under restore_points/<uid>/ are never touched.
 */
class AccountDataRemover(
    private val sessions: SessionManager,
    private val deleteDbFiles: (uid: String) -> Unit,
    private val clock: Clock,
) {
    suspend fun check(): RemovalCheck = check(sessions.requireCurrent())

    private suspend fun check(session: AccountSession): RemovalCheck {
        val db = session.db
        val dirty = listOf(
            db.entryDao().observeDirtyCount(),
            db.walletDao().observeDirtyCount(),
            db.categoryDao().observeDirtyCount(),
            db.tagDao().observeDirtyCount(),
            db.budgetDao().observeDirtyCount(),
            db.recurringRuleDao().observeDirtyCount(),
        ).sumOf { it.first() }
        if (dirty > 0) return RemovalCheck.BlockedDirty(dirty)
        val last = BackupLog(db).lastOffPhoneExport()
        if (last == null || clock.nowMs() - last > DAY_MS) return RemovalCheck.NeedsRecentBackup(last)
        return RemovalCheck.Ready
    }

    /** Re-checks, takes a restore point, signs out (closing the database), then deletes the account's database files. */
    suspend fun remove() {
        val session = sessions.requireCurrent()
        val result = check()
        check(result == RemovalCheck.Ready) { "account data removal is not allowed: $result" }
        session.points.create(PointKind.BEFORE_ACTION, "before remove data")
        // The point copy takes a while; re-check right before closing so an edit made meanwhile aborts the removal.
        var final: RemovalCheck = RemovalCheck.Ready
        val signedOut = sessions.signOutIf { s ->
            final = check(s)
            final == RemovalCheck.Ready
        }
        check(signedOut) { "account data removal is not allowed: $final" }
        deleteDbFiles(session.user.uid)
    }

    /** True once no account is open any more, as after a successful [remove]. */
    fun isClosed(): Boolean = sessions.current.value == null

    private companion object {
        const val DAY_MS = 24L * 3600 * 1000
    }
}
