package com.aditya.houseledger.android.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.session.SessionManager
import kotlinx.coroutines.CancellationException

/** Daily: today's restore point, retention pruning, entry-history pruning. One failing step never skips the others. */
class DailyMaintenanceWorker(
    context: Context,
    params: WorkerParameters,
    private val sessions: SessionManager,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val session = sessions.current.value ?: return Result.success()
        val restorePoints = session.points as RestorePointManager
        var failed = false
        suspend fun step(name: String, block: suspend () -> Unit) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failed = true
                Log.e(TAG, "Maintenance step '$name' failed", e)
            }
        }
        step("createDailyIfMissing") { restorePoints.createDailyIfMissing() }
        step("prune") { restorePoints.prune() }
        step("pruneHistory") { session.entries.pruneHistory() }
        return if (failed) Result.retry() else Result.success()
    }

    companion object {
        const val TAG = "DailyMaintenance"
        const val UNIQUE_NAME = "daily-maintenance"
    }
}
