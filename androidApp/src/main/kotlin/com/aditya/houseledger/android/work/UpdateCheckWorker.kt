package com.aditya.houseledger.android.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.aditya.houseledger.update.UpdateCheck
import java.util.concurrent.TimeUnit

/** Looks for a newer release once a day. A failed look simply waits for the next day. */
class UpdateCheckWorker(context: Context, params: WorkerParameters, private val updates: UpdateCheck) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Forced: the work already runs only once a day, and one that starts a minute early must not be skipped.
        updates.refresh(force = true)
        return Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "update-check"

        fun schedule(work: WorkManager) {
            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            work.enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
