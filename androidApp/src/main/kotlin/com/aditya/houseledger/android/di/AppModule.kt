package com.aditya.houseledger.android.di

import android.content.Context
import com.aditya.houseledger.android.work.DailyMaintenanceWorker
import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.CurrentUser
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.core.SystemClock
import com.aditya.houseledger.core.UuidGenerator
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.configured
import com.aditya.houseledger.data.preMigrationSnapshotIfNeeded
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.ledger.LedgerRepository
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.dsl.workerOf
import org.koin.dsl.module
import java.io.File

/** Plan 2 replaces this with the signed-in user. */
class LocalPlaceholderUser : CurrentUser {
    override val uid: String = "local"
    override val displayName: String = "Me"
}

val appModule = module {
    single<Clock> { SystemClock }
    single<IdGenerator> { UuidGenerator }
    single<CurrentUser> { LocalPlaceholderUser() }
    single { DatabaseFactory(androidContext()) }

    single {
        val context = androidContext()
        val user = get<CurrentUser>()
        val factory = get<DatabaseFactory>()
        val fileName = "houseledger-${user.uid}.db"
        // Pre-migration snapshots live in a subfolder: RestorePointManager rebuilds its index from every *.db
        // directly inside the points dir, so snapshots there would turn into "recovered" scheduled points.
        val preMigrationDir = File(File(context.filesDir, "restore_points/${user.uid}"), "pre-migration")
        preMigrationSnapshotIfNeeded(
            factory.pathOf(fileName), HouseLedgerDatabase.VERSION, preMigrationDir.path, get(),
        )
        factory.builder(fileName).configured()
    }

    single<LedgerRepository> { LedgerRepository(get()) }
    single { HouseholdBootstrap(get(), get(), get()) }

    // The household id is looked up when the repository is resolved (it may not exist yet on a fresh install,
    // which is fine for pruneHistory). Not a singleton, so a household created later is picked up.
    factory<EntryRepository> {
        val householdId = runBlocking { get<HouseLedgerDatabase>().householdDao().firstId() }.orEmpty()
        EntryRepository(get(), get(), get(), get(), householdId)
    }

    single {
        val context = get<Context>()
        RestorePointManager(
            db = get(),
            factory = get(),
            dir = File(context.filesDir, "restore_points/${get<CurrentUser>().uid}").path,
            clock = get(),
            ids = get(),
            zone = TimeZone.currentSystemDefault(),
        )
    }

    workerOf(::DailyMaintenanceWorker)
}
