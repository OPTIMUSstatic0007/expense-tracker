package com.aditya.houseledger.android.session

import android.content.Context
import com.aditya.houseledger.backup.file.JvmBackupFiles
import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.configured
import com.aditya.houseledger.data.preMigrationSnapshotIfNeeded
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.ledger.LedgerRepository
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.sync.CloudStore
import kotlinx.datetime.TimeZone
import java.io.File

/** Builds the per-account graph: `houseledger-<uid>.db`, restore points in `restore_points/<uid>/`. */
class AndroidSessionOpener(
    private val context: Context,
    private val factory: DatabaseFactory,
    private val clock: Clock,
    private val ids: IdGenerator,
    private val cloud: CloudStore,
) {
    private fun appVersion(): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    suspend fun open(user: SignedInUser): AccountSession {
        val fileName = "houseledger-${user.uid}.db"
        val pointsDir = File(context.filesDir, "restore_points/${user.uid}")
        // Pre-migration snapshots live in a subfolder: RestorePointManager rebuilds its index from every *.db
        // directly inside the points dir, so snapshots there would turn into "recovered" scheduled points.
        // The snapshot is taken before the database is built.
        preMigrationSnapshotIfNeeded(
            factory.pathOf(fileName), HouseLedgerDatabase.VERSION, File(pointsDir, "pre-migration").path, clock,
        )
        val db = factory.builder(fileName).configured()
        // The household id is read when a write needs it (it may not exist yet on a fresh install).
        val entries = EntryRepository(
            db, clock, ids, user, { db.householdDao().firstId() ?: error("no household yet") },
        )
        val points = RestorePointManager(
            db = db, factory = factory, dir = pointsDir.path, clock = clock, ids = ids,
            zone = TimeZone.currentSystemDefault(),
        )
        return AccountSession(
            user, db, entries, LedgerRepository(db), points, HouseholdBootstrap(db, clock, ids), clock, ids, cloud,
            backupFiles = JvmBackupFiles(db, points, clock, appVersion()),
        )
    }
}
