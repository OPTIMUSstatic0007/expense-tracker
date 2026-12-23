package com.aditya.houseledger.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.budgets.BudgetProgress
import com.aditya.houseledger.budgets.BudgetRepository
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.data.entities.MemberEntity
import com.aditya.houseledger.ledger.DayTotal
import com.aditya.houseledger.ledger.WalletBalance
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.money.yearMonthOf
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.BackupLog
import com.aditya.houseledger.sync.SyncStatus
import com.aditya.houseledger.ui.DAY_CHECK_MS
import com.aditya.houseledger.ui.backup.backupReminderDue
import com.aditya.houseledger.ui.todayFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone

data class HomeUiState(
    val loading: Boolean = true,
    val greetingName: String = "",
    val members: List<MemberEntity> = emptyList(),
    val syncStatus: SyncStatus = SyncStatus.SYNCED,
    val balancePaise: Long = 0,
    val monthSpentPaise: Long = 0,
    val monthAddedPaise: Long = 0,
    val wallets: List<WalletBalance> = emptyList(),
    /** The fullest budget of this month; null when none is set. */
    val topBudget: BudgetProgress? = null,
    val sections: List<DaySection> = emptyList(),
    val canLoadMore: Boolean = false,
    val showBackupReminder: Boolean = false,
    /** Whole days since the last off-phone backup; null when none was ever made. */
    val backupAgeDays: Long? = null,
    /** Category id to name, so rows can show what an entry was for. */
    val categoryNames: Map<String, String> = emptyMap(),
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
    private val dayCheckMs: Long = DAY_CHECK_MS,
) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState(greetingName = firstName(session.user.displayName)))
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private val lock = Mutex()
    private var loaded: List<EntryEntity> = emptyList()
    private var exhausted = false

    private val ledger get() = session.ledger
    private val budgets = BudgetRepository(session)
    init {
        viewModelScope.launch {
            launch { guarded { session.syncStatus.collect { s -> _state.update { it.copy(syncStatus = s) } } } }
            launch { guarded { session.db.memberDao().observeAll().collect { m -> _state.update { it.copy(members = m) } } } }
            launch {
                guarded {
                    session.db.categoryDao().observeAll().collect { c ->
                        _state.update { it.copy(categoryNames = c.associate { cat -> cat.id to cat.name }) }
                    }
                }
            }
            guarded {
                // A new backup hides its reminder, and midnight moves "Today" and the month, without any entry changing.
                combine(
                    ledger.observeChanges(), BackupLog(session.db).observeLastOffPhoneExport(), todayFlow(session.clock, zone, dayCheckMs),
                    session.db.budgetDao().observeAll(), // not budgets.observeChanges(): it repeats the ledger, and Home would load twice
                ) { _, _, _, _ -> }.collect { guarded { refresh() } }
            }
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

    /** Soft-deletes an entry (history row DELETE); the list refreshes through the change feed. */
    fun delete(id: String) {
        viewModelScope.launch { guarded("Couldn't delete that entry. Try again.") { session.entries.softDelete(id) } }
    }

    /** Brings a deleted entry back (history row UNDELETE). */
    fun undoDelete(id: String) {
        viewModelScope.launch { guarded("Couldn't bring that entry back. Open Recently deleted to restore it.") { session.entries.undoDelete(id) } }
    }

    private suspend fun guarded(message: String = LOAD_FAILED, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = message) }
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
        val lastBackup = BackupLog(session.db).lastOffPhoneExport()
        val reminder = backupReminderDue(lastBackup, now)
        val balance = ledger.totalBalance()
        val wallets = ledger.walletBalances()
        val topBudget = budgets.topBudget(yearMonthOf(today))
        _state.update {
            it.copy(
                loading = false,
                balancePaise = balance,
                monthSpentPaise = month.spentPaise,
                monthAddedPaise = month.addedPaise,
                wallets = wallets,
                topBudget = topBudget,
                sections = groupByDay(loaded, totals, today),
                canLoadMore = !exhausted,
                showBackupReminder = reminder,
                backupAgeDays = lastBackup?.let { at -> maxOf(0L, (now - at) / DAY_MS) },
                error = null,
            )
        }
    }

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val LOAD_FAILED = "Couldn't load your entries."
        const val MAX_ID = "￿"
        fun firstName(displayName: String) = displayName.trim().substringBefore(' ')
    }
}
