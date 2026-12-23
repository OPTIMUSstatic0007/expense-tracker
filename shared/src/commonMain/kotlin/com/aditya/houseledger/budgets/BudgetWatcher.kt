package com.aditya.houseledger.budgets

import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.platform.Notifier
import com.aditya.houseledger.session.AccountSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.datetime.TimeZone

/** Notifies when this month's spending reaches 80% or 100% of a budget: once per budget, month and threshold on this phone. */
class BudgetWatcher(
    private val session: AccountSession,
    private val notifier: Notifier,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    private val budgets = BudgetRepository(session)

    suspend fun check() {
        val month = toOccurredDate(session.clock.nowMs(), zone).take(7)
        for (b in budgets.progress(month)) {
            // Recorded before it is shown, in one transaction, so two checks at the same moment can't both notify.
            val reached = session.db.writeTx {
                val key = "budget.notified.${b.budgetId}.$month"
                val before = session.db.syncStateDao().getByKey(key)?.value?.toIntOrNull() ?: 0
                BudgetThresholds.crossed(before, b.percent)?.also { session.db.syncStateDao().upsert(SyncStateEntity(key, "$it")) }
            } ?: continue
            notifier.budgetThreshold(b.categoryName, reached, b.spentPaise, b.limitPaise)
        }
    }

    /** Checks after every change, whether made here or by a sync. A failed check waits for the next change. */
    @OptIn(FlowPreview::class)
    suspend fun watch(debounceMs: Long = 500) {
        budgets.observeChanges().debounce(debounceMs).collect {
            try {
                check()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nothing is lost: the budgets screen shows the same figures, and the daily job checks again.
            }
        }
    }
}
