package com.aditya.houseledger.android.sync

import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.aditya.houseledger.android.work.SyncScheduler
import com.aditya.houseledger.onboarding.registeredHouseholdId
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.sync.CloudStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * While the app is in the foreground and an account session is open: sync when the cloud reports a change, and ask
 * WorkManager for a sync when local edits appear. Leaving the foreground or a session change stops both.
 */
class ForegroundSync(
    private val sessions: SessionManager,
    private val cloud: CloudStore,
    private val scheduler: SyncScheduler,
    private val lifecycle: Lifecycle = ProcessLifecycleOwner.get().lifecycle,
) {
    fun start(scope: CoroutineScope) {
        scope.launch {
            try {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    sessions.current.collectLatest { session ->
                        if (session != null) {
                            coroutineScope {
                                launch { watchCloud(session) }
                                launch { watchLocalEdits(session) }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "Foreground sync stopped", e)
            }
        }
    }

    /** Resubscribes after [RETRY_MS] when the listener dies (for example PERMISSION_DENIED) or has no household yet. */
    @OptIn(FlowPreview::class)
    private suspend fun watchCloud(session: AccountSession) {
        while (true) {
            try {
                // Not before onboarding registered the household: the listener would only be denied.
                val hid = session.db.registeredHouseholdId()
                if (hid != null) {
                    cloud.changes(hid).debounce(DEBOUNCE_MS).collect { syncQuietly(session) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cloud listener failed", e)
                // A refused listener may mean the user was removed from the household; a sync finds out.
                syncQuietly(session)
                session.membershipLost.first { !it }
            }
            delay(RETRY_MS)
        }
    }

    /** Asks for a sync each time the number of rows waiting to be sent goes up. */
    private suspend fun watchLocalEdits(session: AccountSession) {
        val db = session.db
        val total = combine(
            listOf(
                db.entryDao().observeDirtyCount(),
                db.walletDao().observeDirtyCount(),
                db.categoryDao().observeDirtyCount(),
                db.tagDao().observeDirtyCount(),
                db.budgetDao().observeDirtyCount(),
                db.recurringRuleDao().observeDirtyCount(),
            ),
        ) { it.sum() }
        var previous: Int? = null
        try {
            total.collect { now ->
                val before = previous
                previous = now
                if (before != null && now > before) scheduler.requestSoon()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The database closed under us (sign-out); the session change ends this collector anyway.
            Log.w(TAG, "Dirty-count watcher stopped", e)
        }
    }

    private suspend fun syncQuietly(session: AccountSession) {
        try {
            session.engine.syncOnce()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // "no household yet" on a fresh account, or a cloud error the engine will retry; never crash the app.
            Log.w(TAG, "Foreground sync failed", e)
        }
    }

    private companion object {
        const val TAG = "ForegroundSync"
        const val DEBOUNCE_MS = 1_000L
        const val RETRY_MS = 30_000L
    }
}
