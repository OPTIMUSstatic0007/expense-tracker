package com.aditya.houseledger.session

import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.entities.SyncStateEntity

/** Remembers when the user last exported a backup to somewhere off the phone. */
class BackupLog(private val db: HouseLedgerDatabase) {
    suspend fun recordOffPhoneExport(atMs: Long) {
        db.syncStateDao().upsert(SyncStateEntity(KEY, atMs.toString()))
    }

    suspend fun lastOffPhoneExport(): Long? = db.syncStateDao().getByKey(KEY)?.value?.toLongOrNull()

    private companion object {
        const val KEY = "backup.lastOffPhoneAt"
    }
}
