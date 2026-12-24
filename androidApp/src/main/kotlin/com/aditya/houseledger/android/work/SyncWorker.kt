package com.aditya.houseledger.android.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.aditya.houseledger.onboarding.HouseholdNotRegisteredException
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.sync.CloudError
import kotlinx.coroutines.CancellationException

/**
 * Runs one sync of the open account. Never throws: a cloud failure is already recorded per row by the engine,
 * which owns the backoff; this only schedules a wake-up for the earliest row that is waiting.
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters,
    private val sessions: SessionManager,
    private val auth: AuthGateway,
    private val scheduler: SyncScheduler,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val session = sessions.awaitCurrent(auth) ?: return Result.success()
        try {
            session.engine.syncOnce()
            session.db.syncFailureDao().earliestNextAttempt()?.let { scheduler.scheduleRetryAt(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // A fresh account has no (cloud-registered) household until onboarding finishes; that is not a failure,
            // and retrying will not help: onboarding registers it on the next sign-in run.
            if (e.message == NO_HOUSEHOLD || e is HouseholdNotRegisteredException) return Result.success()
            // Removed from the household: the app shows it, and trying again changes nothing.
            if (e is CloudError.NotAMember) return Result.success()
            Log.w(TAG, "Sync failed", e)
            return Result.retry()
        }
        return Result.success()
    }

    // Expedited work on API 26-30 runs as a foreground service and needs this.
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Sync", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Syncing Gharly")
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val TAG = "SyncWorker"
        private const val NO_HOUSEHOLD = "no household yet"
        private const val CHANNEL_ID = "sync"
        private const val NOTIFICATION_ID = 4101
    }
}
