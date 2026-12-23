package com.aditya.houseledger.android.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.aditya.houseledger.platform.BackupPlatform
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.WeeklyExport

/**
 * Weekly: writes a backup into the folder the user chose. A failed backup is recorded for Data health and not retried in a
 * loop. Only a session that did not open in time is retried, because nothing was attempted yet and the next run is a week away.
 */
class WeeklyExportWorker(
    context: Context,
    params: WorkerParameters,
    private val sessions: SessionManager,
    private val auth: AuthGateway,
    private val platform: BackupPlatform,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val session = sessions.awaitCurrent(auth)
            ?: return if (auth.user.value == null || runAttemptCount >= MAX_RETRIES) Result.success() else Result.retry()
        WeeklyExport(session, platform).run()
        return Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "weekly-export"
        private const val MAX_RETRIES = 5
    }
}
