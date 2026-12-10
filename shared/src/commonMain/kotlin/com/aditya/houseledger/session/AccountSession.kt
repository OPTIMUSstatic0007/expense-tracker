package com.aditya.houseledger.session

import com.aditya.houseledger.backup.points.RestorePoints
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.ledger.LedgerRepository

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
) : AutoCloseable {
    override fun close() {
        db.close()
    }
}
