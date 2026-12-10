package com.aditya.houseledger.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.data.entities.MemberEntity
import com.aditya.houseledger.ledger.DayTotal
import com.aditya.houseledger.ledger.WalletBalance
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.money.yearMonthOf
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.BackupLog
import com.aditya.houseledger.sync.SyncStatus
import com.aditya.houseledger.ui.backup.backupReminderDue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone

/** Minimal shape until Plan 4 builds budgets; [HomeUiState.topBudget] is always null in this plan. */
data class BudgetProgress(val name: String, val spentPaise: Long, val limitPaise: Long)

data class HomeUiState(
    val loading: Boolean = true,
    val greetingName: String = "",
    val members: List<MemberEntity> = emptyList(),
    val syncStatus: SyncStatus = SyncStatus.SYNCED,
    val balancePaise: Long = 0,
    val monthSpentPaise: Long = 0,
    val monthAddedPaise: Long = 0,
    val wallets: List<WalletBalance> = emptyList(),
    val topBudget: BudgetProgress? = null,
    val sections: List<DaySection> = emptyList(),
    val canLoadMore: Boolean = false,
    val showBackupReminder: Boolean = false,
    /** Plain-language message when the last load failed; cleared by the next successful load. */
    val error: String? = null,
)

const val HOME_PAGE_SIZE = 60

/**
 * Home's state holder. Every figure (balance, month, wallets, day totals) is a SQL result over the full table;
 * the list itself is keyset-paged on (occurredAt, id) so edits and inserts never shift or repeat rows.
 * Runs in [viewModelScope]; a failed load sets [HomeUiState.error] and never stops the change collector.
 */
class HomeViewModel(
    private val session: AccountSession,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val pageSize: Int = HOME_PAGE_SIZE,
    /** Test seam: runs at the start of every refresh. */
    private val beforeRefresh: suspend () -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState(greetingName = firstName(session.user.displayName)))
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private val lock = Mutex()
    private var loaded: List<EntryEntity> = emptyList()
    private var exhausted = false

    private val ledger get() = session.ledger
    init {
        viewModelScope.launch {
            launch { session.syncStatus.collect { s -> _state.update { it.copy(syncStatus = s) } } }
            launch { session.db.memberDao().observeAll().collect { m -> _state.update { it.copy(members = m) } } }
            ledger.observeChanges().collect { guarded { refresh() } }
        }
    }

    fun loadMore() {
        viewModelScope.launch {
            guarded {
                lock.withLock {
                    val last = loaded.lastOrNull() ?: return@withLock
                    if (exhausted) return@withLock
                    val page = ledger.entriesPage(last.occurredAt, last.id, pageSize)
                    exhausted = page.size < pageSize
                    loaded = loaded + page
                    publish()
                }
            }
        }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = "Couldn't load your entries. Pull to retry.") }
        }
    }

    /** Reloads from the top, keeping at least as many rows as are already on screen. */
    private suspend fun refresh() = lock.withLock {
        beforeRefresh()
        val want = maxOf(pageSize, loaded.size)
        loaded = ledger.entriesPage(Long.MAX_VALUE, MAX_ID, want)
        exhausted = loaded.size < want
        publish()
    }

    private suspend fun publish() {
        val now = session.clock.nowMs()
        val today = toOccurredDate(now, zone)
        val month = ledger.monthSummary(yearMonthOf(today))
        val totals: Map<String, DayTotal> = ledger.dayTotals(loaded.map { it.occurredDate }.distinct()).associateBy { it.date }
        val reminder = backupReminderDue(BackupLog(session.db).lastOffPhoneExport(), now)
        val balance = ledger.totalBalance()
        val wallets = ledger.walletBalances()
        _state.update {
            it.copy(
                loading = false,
                balancePaise = balance,
                monthSpentPaise = month.spentPaise,
                monthAddedPaise = month.addedPaise,
                wallets = wallets,
                sections = groupByDay(loaded, totals, today),
                canLoadMore = !exhausted,
                showBackupReminder = reminder,
                error = null,
            )
        }
    }

    private companion object {
        const val MAX_ID = "￿"
        fun firstName(displayName: String) = displayName.trim().substringBefore(' ')
    }
}
