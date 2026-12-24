package com.aditya.houseledger.session

import com.aditya.houseledger.backup.file.BackupFiles
import com.aditya.houseledger.backup.file.NoBackupFiles
import com.aditya.houseledger.backup.points.RestorePoints
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.ledger.LedgerRepository
import com.aditya.houseledger.onboarding.HouseholdNotRegisteredException
import com.aditya.houseledger.onboarding.registeredHouseholdId
import com.aditya.houseledger.sync.CloudStore
import com.aditya.houseledger.sync.SyncEngine
import com.aditya.houseledger.sync.SyncStatus
import com.aditya.houseledger.sync.observeSyncStatus
import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.backup.points.RestorePoint
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Everything bound to one signed-in account. Closing it closes the database and deletes nothing. */
class AccountSession(
    val user: SignedInUser,
    val db: HouseLedgerDatabase,
    val entries: EntryRepository,
    val ledger: LedgerRepository,
    points: RestorePoints,
    val bootstrap: HouseholdBootstrap,
    val clock: Clock,
    val ids: IdGenerator,
    val cloud: CloudStore,
    private val closeWaitMs: Long = 10_000,
    /** Makes and opens this account's backup files. */
    val backupFiles: BackupFiles = NoBackupFiles,
) : AutoCloseable {
    /** Syncs only a household that onboarding has registered in the cloud; until then every run fails fast. */
    val engine = SyncEngine(db, cloud, entries, clock) {
        db.registeredHouseholdId()
            ?: if (db.householdDao().firstId() == null) error("no household yet") else throw HouseholdNotRegisteredException()
    }
    /** The user was removed from this household; what they have on this phone stays. */
    val membershipLost: StateFlow<Boolean> get() = engine.membershipLost
    val syncStatus: Flow<SyncStatus> = observeSyncStatus(db)

    private val pointsInFlight = MutableStateFlow(0)

    /** The restore points of this account. Calls are counted so closing the database can wait for a running one. */
    val points: RestorePoints = object : RestorePoints {
        private suspend fun <T> tracked(block: suspend () -> T): T {
            pointsInFlight.update { it + 1 }
            try {
                return block()
            } finally {
                pointsInFlight.update { it - 1 }
            }
        }

        override suspend fun create(kind: PointKind, label: String): RestorePoint = tracked { points.create(kind, label) }
        override suspend fun list(): List<RestorePoint> = points.list()
        override suspend fun createDailyIfMissing(): RestorePoint? = tracked { points.createDailyIfMissing() }
        override suspend fun prune(): List<RestorePoint> = tracked { points.prune() }
    }

    /** Waits (bounded) until no restore point is being written: closing the database under VACUUM INTO crashes natively. */
    private suspend fun awaitPointsIdle() {
        withContext(NonCancellable) {
            withTimeoutOrNull(closeWaitMs) { pointsInFlight.first { it == 0 } }
        }
    }

    /** Waits (bounded) for an in-flight restore point and sync run, then closes the database while holding the engine lock. */
    suspend fun shutdown() {
        awaitPointsIdle()
        engine.runWhenIdle(closeWaitMs) { db.close() }
    }

    /** Closes after a bounded wait for an in-flight restore point; prefer [shutdown], which also lets a sync finish. */
    override fun close() {
        runBlocking { awaitPointsIdle() }
        db.close()
    }
}
