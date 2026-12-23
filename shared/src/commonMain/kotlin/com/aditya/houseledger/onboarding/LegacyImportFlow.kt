package com.aditya.houseledger.onboarding

import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.legacy.LEGACY_FIRST_IMPORT_KEY
import com.aditya.houseledger.legacy.ImportReport
import com.aditya.houseledger.legacy.LegacyImporter
import com.aditya.houseledger.legacy.LegacyTransaction
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.sync.CloudStore
import kotlinx.serialization.json.Json

private const val LAST_REPORT_KEY = "legacy.lastReport"

/** Set once the cloud was read successfully and held no legacy transactions: there is nothing to wait for. */
const val LEGACY_CHECKED_KEY = "legacy.checkedEmpty"

/**
 * Runs the one-time import of the old app's transactions on first sign-in, and on demand afterwards. The importer
 * itself marks the first import done in the same transaction as its writes, so a failure leaves nothing marked and
 * the exception propagates; the next sign-in retries.
 */
class LegacyImportFlow(
    private val cloud: CloudStore,
    private val importer: suspend () -> LegacyImporter,
    private val db: HouseLedgerDatabase,
) {
    /** Null when the first import already happened or the user has no legacy transactions (then [LEGACY_CHECKED_KEY] is set). */
    suspend fun runIfFirstTime(user: SignedInUser): ImportReport? {
        if (db.syncStateDao().getByKey(LEGACY_FIRST_IMPORT_KEY) != null) return null
        val legacy = cloud.readLegacyTransactions(user.uid)
        if (legacy.isEmpty()) {
            db.syncStateDao().upsert(SyncStateEntity(LEGACY_CHECKED_KEY, "true"))
            return null
        }
        return run(legacy)
    }

    suspend fun reimport(user: SignedInUser): ImportReport = run(cloud.readLegacyTransactions(user.uid))

    suspend fun lastReport(): ImportReport? =
        db.syncStateDao().getByKey(LAST_REPORT_KEY)?.let { Json.decodeFromString(ImportReport.serializer(), it.value) }

    private suspend fun run(legacy: List<LegacyTransaction>): ImportReport {
        val report = importer().import(legacy)
        db.syncStateDao().upsert(SyncStateEntity(LAST_REPORT_KEY, Json.encodeToString(ImportReport.serializer(), report)))
        return report
    }
}
