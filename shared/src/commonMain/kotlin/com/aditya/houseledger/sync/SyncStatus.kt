package com.aditya.houseledger.sync

import com.aditya.houseledger.data.HouseLedgerDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

enum class SyncStatus { SYNCED, PENDING, FAILED }

/** FAILED if any failure row exists, else PENDING if any synced row is dirty, else SYNCED. */
fun observeSyncStatus(db: HouseLedgerDatabase): Flow<SyncStatus> {
    val counts = listOf(
        db.syncFailureDao().observeCount(),
        db.entryDao().observeDirtyCount(),
        db.walletDao().observeDirtyCount(),
        db.categoryDao().observeDirtyCount(),
        db.tagDao().observeDirtyCount(),
        db.budgetDao().observeDirtyCount(),
        db.recurringRuleDao().observeDirtyCount(),
    )
    return combine(counts) { c ->
        when {
            c[0] > 0 -> SyncStatus.FAILED
            c.drop(1).any { it > 0 } -> SyncStatus.PENDING
            else -> SyncStatus.SYNCED
        }
    }.distinctUntilChanged()
}
