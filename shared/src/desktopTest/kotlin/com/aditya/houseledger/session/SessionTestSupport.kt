package com.aditya.houseledger.session

import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.configured
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.ledger.LedgerRepository
import com.aditya.houseledger.onboarding.HOUSEHOLD_REGISTERED_KEY
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.SeqIds
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.backup.file.JvmBackupFiles
import java.io.File

/** File-backed sessions in [dir], shared by the sign-out and data-removal tests. */
internal fun testSessionManager(dir: File, clock: FixedClock, cloud: com.aditya.houseledger.sync.CloudStore, closeWaitMs: Long = 10_000): SessionManager {
    val factory = DatabaseFactory(dir)
    return SessionManager { user ->
        val db = factory.builder("houseledger-${user.uid}.db").configured()
        val ids = SeqIds(user.uid)
        val points = RestorePointManager(db, factory, File(dir, "restore_points/${user.uid}").path, clock, ids, fixtureZone)
        AccountSession(
            user, db,
            EntryRepository(db, clock, ids, user, { db.householdDao().firstId() ?: error("no household yet") }, fixtureZone),
            LedgerRepository(db), points, HouseholdBootstrap(db, clock, ids), clock, ids, cloud, closeWaitMs,
            JvmBackupFiles(db, points, clock, "test", iterations = 1_000),
        )
    }
}

internal suspend fun AccountSession.addOneEntry() {
    val hid = bootstrap.ensure(user)
    // Stands in for onboarding's cloud registration, without which the engine refuses to sync.
    db.syncStateDao().upsert(SyncStateEntity(HOUSEHOLD_REGISTERED_KEY, hid))
    val wallet = db.walletDao().getAll().first()
    val category = db.categoryDao().getAll().first()
    entries.add(
        EntryDraft(
            kind = EntryKind.EXPENSE, amountPaise = 5_000, walletId = wallet.id,
            categoryId = category.id, occurredAt = clock.nowMs(),
        ),
    )
}
