package com.aditya.houseledger.session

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
import kotlinx.coroutines.flow.Flow

/** Everything bound to one signed-in account. Closing it closes the database and deletes nothing. */
class AccountSession(
    val user: SignedInUser,
    val db: HouseLedgerDatabase,
    val entries: EntryRepository,
    val ledger: LedgerRepository,
    val points: RestorePoints,
    val bootstrap: HouseholdBootstrap,
    val clock: Clock,
    val ids: IdGenerator,
    cloud: CloudStore,
    private val closeWaitMs: Long = 10_000,
) : AutoCloseable {
    /** Syncs only a household that onboarding has registered in the cloud; until then every run fails fast. */
    val engine = SyncEngine(db, cloud, entries, clock) {
        db.registeredHouseholdId()
            ?: if (db.householdDao().firstId() == null) error("no household yet") else throw HouseholdNotRegisteredException()
    }
    val syncStatus: Flow<SyncStatus> = observeSyncStatus(db)

    /** Waits (bounded) for an in-flight sync run, then closes the database while holding the engine lock. */
    suspend fun shutdown() {
        engine.runWhenIdle(closeWaitMs) { db.close() }
    }

    /** Closes immediately; prefer [shutdown], which lets a running sync finish first. */
    override fun close() {
        db.close()
    }
}
