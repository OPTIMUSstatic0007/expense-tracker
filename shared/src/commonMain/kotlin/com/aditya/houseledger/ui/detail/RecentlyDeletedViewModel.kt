package com.aditya.houseledger.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.session.AccountSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone

/** One deleted entry in the list. */
data class DeletedRow(val entry: EntryEntity, val title: String, val subtitle: String, val deletedLabel: String)

data class RecentlyDeletedUi(
    val loading: Boolean = true,
    /** Entries deleted in the last 30 days, newest deletion first. */
    val rows: List<DeletedRow> = emptyList(),
    val error: String? = null,
)

/** The current time now and then every hour, so a screen left open ages old rows out. */
fun hourlyNow(nowMs: () -> Long): Flow<Long> = flow {
    while (true) {
        emit(nowMs())
        delay(HOUR_MS)
    }
}

private const val HOUR_MS = 60L * 60 * 1000

/**
 * State holder of Recently deleted. [now] decides which deletions still count (30 days back from its latest value);
 * production passes [hourlyNow]. A failed load or restore becomes [RecentlyDeletedUi.error] and the collector keeps going.
 */
class RecentlyDeletedViewModel(
    private val session: AccountSession,
    now: Flow<Long> = hourlyNow(session.clock::nowMs),
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    /** Test seam: runs at the start of every load. */
    private val beforeLoad: suspend () -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(RecentlyDeletedUi())
    val state: StateFlow<RecentlyDeletedUi> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            session.entries.observeRecentlyDeleted(now)
                .catch { e ->
                    if (e is CancellationException) throw e
                    _state.update { it.copy(loading = false, error = LOAD_FAILED) }
                }
                .collect { entries ->
                    try {
                        beforeLoad()
                        publish(entries)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _state.update { it.copy(loading = false, error = LOAD_FAILED) }
                    }
                }
        }
    }

    /** Brings a deleted entry back (history row UNDELETE); the list drops it through the change feed. */
    fun restore(id: String) {
        viewModelScope.launch {
            try {
                session.entries.undoDelete(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = "Couldn't restore that entry. Try again.") }
            }
        }
    }

    private suspend fun publish(entries: List<EntryEntity>) {
        val categories = session.db.categoryDao().getAll().associateBy { it.id }
        val wallets = session.db.walletDao().getAll().associateBy { it.id }
        val names = Names(categories, wallets)
        val rows = entries.map { e ->
            val category = names.categoryOrNull(e.categoryId)
            DeletedRow(
                entry = e,
                title = entryTitleOf(e, category),
                subtitle = listOfNotNull(
                    e.note.takeIf { it.isNotBlank() && e.payee.isNotBlank() },
                    category.takeIf { e.payee.isNotBlank() },
                    names.wallet(e.walletId),
                ).joinToString(" · "),
                deletedLabel = "Deleted ${formatWhen(e.sync.deletedAt ?: e.sync.editedAt, zone)}",
            )
        }
        _state.update { it.copy(loading = false, rows = rows, error = null) }
    }

    private companion object {
        const val LOAD_FAILED = "Couldn't load your deleted entries."
    }
}
