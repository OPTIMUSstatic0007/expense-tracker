package com.aditya.houseledger.android

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.aditya.houseledger.android.di.appModule
import com.aditya.houseledger.android.sync.ForegroundSync
import com.aditya.houseledger.android.work.DailyMaintenanceWorker
import com.aditya.houseledger.android.work.SyncScheduler
import com.aditya.houseledger.android.work.WeeklyExportWorker
import com.aditya.houseledger.session.SessionStarter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.factory.KoinWorkerFactory
import org.koin.core.context.startKoin
import java.util.concurrent.TimeUnit

class HouseLedgerApp : Application(), Configuration.Provider {

    // Koin's worker factory; the default WorkManager initializer is removed in the manifest.
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(KoinWorkerFactory()).build()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@HouseLedgerApp)
            modules(appModule)
        }
        scheduleDailyMaintenance()
        scheduleWeeklyExport()
        // The session opens off the main thread once Firebase reports a signed-in user; no user means no session.
        try {
            get<SessionStarter>().start(appScope)
        } catch (e: Throwable) {
            Log.e(DailyMaintenanceWorker.TAG, "Session start failed", e)
        }
        startSyncTriggers()
    }

    /**
     * Periodic sync, one sync as soon as the network allows (through WorkManager, whose worker waits for the session
     * to be restored), and the foreground listener.
     */
    private fun startSyncTriggers() {
        try {
            val scheduler = get<SyncScheduler>()
            scheduler.schedulePeriodic()
            scheduler.requestSoon()
            get<ForegroundSync>().start(appScope)
        } catch (e: Throwable) {
            Log.e(DailyMaintenanceWorker.TAG, "Could not start sync triggers", e)
        }
    }

    /** Always scheduled; the worker does nothing while the weekly backup is off. */
    private fun scheduleWeeklyExport() {
        try {
            val request = PeriodicWorkRequestBuilder<WeeklyExportWorker>(7, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
                .build()
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                WeeklyExportWorker.UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request,
            )
        } catch (e: Throwable) {
            Log.e(DailyMaintenanceWorker.TAG, "Could not schedule the weekly backup", e)
        }
    }

    private fun scheduleDailyMaintenance() {
        try {
            val request = PeriodicWorkRequestBuilder<DailyMaintenanceWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
                .build()
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                DailyMaintenanceWorker.UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request,
            )
        } catch (e: Throwable) {
            Log.e(DailyMaintenanceWorker.TAG, "Could not schedule daily maintenance", e)
        }
    }
}
