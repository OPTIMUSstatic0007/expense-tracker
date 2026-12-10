package com.aditya.houseledger.android

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.aditya.houseledger.android.di.appModule
import com.aditya.houseledger.android.work.DailyMaintenanceWorker
import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SignedInUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.factory.KoinWorkerFactory
import org.koin.core.context.startKoin
import java.util.concurrent.TimeUnit

class HouseLedgerApp : Application(), Configuration.Provider {

    // Koin's worker factory; the default WorkManager initializer is removed in the manifest.
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(KoinWorkerFactory()).build()

    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@HouseLedgerApp)
            modules(appModule)
        }
        scheduleDailyMaintenance()
        // Opening the database is off the main thread. Never crash app start.
        // Until the sign-in screen lands, the app signs in as the local placeholder account.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val session = get<SessionManager>().signIn(SignedInUser("local", "Me", null))
                (session.points as RestorePointManager).createDailyIfMissing()
            } catch (e: Throwable) {
                Log.e(DailyMaintenanceWorker.TAG, "Daily restore point at app start failed", e)
            }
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
