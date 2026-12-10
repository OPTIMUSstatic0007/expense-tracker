package com.aditya.houseledger.android.work

import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/** Decides when [SyncWorker] runs. The sync itself (and its per-row backoff) belongs to the engine. */
class SyncScheduler(
    private val workManager: WorkManager,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val needsNetwork = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Sync as soon as the network allows. A request already waiting is kept. */
    fun requestSoon() {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(needsNetwork)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        workManager.enqueueUniqueWork(NOW_NAME, ExistingWorkPolicy.KEEP, request)
    }

    fun schedulePeriodic() {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(needsNetwork)
            .build()
        workManager.enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** One run at [epochMs] (the earliest failure retry time); a later call replaces the earlier one. */
    fun scheduleRetryAt(epochMs: Long) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(needsNetwork)
            .setInitialDelay((epochMs - now()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .build()
        workManager.enqueueUniqueWork(RETRY_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    companion object {
        const val NOW_NAME = "sync-now"
        const val PERIODIC_NAME = "sync-periodic"
        const val RETRY_NAME = "sync-retry"
    }
}
