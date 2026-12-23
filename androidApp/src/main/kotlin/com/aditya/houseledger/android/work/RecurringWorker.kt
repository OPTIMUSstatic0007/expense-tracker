package com.aditya.houseledger.android.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.aditya.houseledger.android.platform.AndroidNotifier
import com.aditya.houseledger.budgets.BudgetWatcher
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.recurring.RecurringMaterializer
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.SessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.util.concurrent.TimeUnit

/** Daily and at app start: adds what is due. Started from a notification button, it first carries out that answer. */
class RecurringWorker(
    context: Context,
    params: WorkerParameters,
    private val sessions: SessionManager,
    private val auth: AuthGateway,
    private val notifier: com.aditya.houseledger.platform.Notifier,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val session = sessions.awaitCurrent(auth)
            ?: return if (auth.user.value == null || runAttemptCount >= MAX_RETRIES) Result.success() else Result.retry()
        return try {
            val materializer = RecurringMaterializer(session, notifier)
            val rule = inputData.getString(RecurringActionReceiver.RULE)
            val period = inputData.getString(RecurringActionReceiver.PERIOD)
            if (rule != null && period != null) {
                // A period already answered, here or on another phone, changes nothing.
                if (inputData.getString(ACTION) == RecurringActionReceiver.ADD) materializer.confirm(rule, period) else materializer.skip(rule, period)
            }
            materializer.run(LocalDate.parse(toOccurredDate(session.clock.nowMs())))
            BudgetWatcher(session, notifier).check()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(DailyMaintenanceWorker.TAG, "Recurring entries failed", e)
            if (runAttemptCount >= MAX_RETRIES) Result.failure() else Result.retry()
        }
    }

    companion object {
        private const val DAILY_NAME = "recurring-daily"
        private const val NOW_NAME = "recurring-now"
        private const val MAX_RETRIES = 5
        const val ACTION = "action"

        fun schedule(work: WorkManager) {
            work.enqueueUniquePeriodicWork(DAILY_NAME, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<RecurringWorker>(24, TimeUnit.HOURS).build())
            work.enqueueUniqueWork(NOW_NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<RecurringWorker>().build())
        }

        fun answer(work: WorkManager, action: String, rule: String, period: String) {
            val data = workDataOf(ACTION to action, RecurringActionReceiver.RULE to rule, RecurringActionReceiver.PERIOD to period)
            // KEEP: the first of two quick taps decides.
            work.enqueueUniqueWork("recurring-$rule:$period", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<RecurringWorker>().setInputData(data).build())
        }
    }
}

/** The Add and Skip buttons of a "due now" notification. */
class RecurringActionReceiver : BroadcastReceiver(), KoinComponent {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action?.takeIf { it == ADD || it == SKIP } ?: return
        val rule = intent.getStringExtra(RULE) ?: return
        val period = intent.getStringExtra(PERIOD) ?: return
        RecurringWorker.answer(WorkManager.getInstance(context), action, rule, period)
        get<AndroidNotifier>().cancelRecurring(rule, period)
    }

    companion object {
        const val ADD = "com.aditya.houseledger.action.RECURRING_ADD"
        const val SKIP = "com.aditya.houseledger.action.RECURRING_SKIP"
        const val RULE = "rule"
        const val PERIOD = "period"
    }
}
