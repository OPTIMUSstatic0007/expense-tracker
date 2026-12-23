package com.aditya.houseledger.session

import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.entities.SyncStateEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Remembers when the user last exported a backup to somewhere off the phone. */
class BackupLog(private val db: HouseLedgerDatabase) {
    suspend fun recordOffPhoneExport(atMs: Long) {
        db.syncStateDao().upsert(SyncStateEntity(KEY, atMs.toString()))
    }

    suspend fun lastOffPhoneExport(): Long? = db.syncStateDao().getByKey(KEY)?.value?.toLongOrNull()

    /** The same, again each time a backup is recorded. */
    fun observeLastOffPhoneExport(): Flow<Long?> =
        db.syncStateDao().observeAll().map { rows -> rows.firstOrNull { it.key == KEY }?.value?.toLongOrNull() }.distinctUntilChanged()

    private companion object {
        const val KEY = "backup.lastOffPhoneAt"
    }
}
