package com.aditya.houseledger.ui.health

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.detail.FieldChange
import com.aditya.houseledger.ui.detail.Names
import com.aditya.houseledger.ui.detail.diffFields
import com.aditya.houseledger.ui.detail.entryTitleOf
import com.aditya.houseledger.ui.detail.formatWhen
import com.aditya.houseledger.ui.detail.isComplete
import com.aditya.houseledger.ui.detail.withFieldsOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json

/** One version that lost a conflict. [changes] is what taking it back would change, field by field. */
data class LostChangeRow(
    val historyId: Long,
    val entryId: String,
    val title: String,
    val reasonLabel: String,
    val whenLabel: String,
    val changes: List<FieldChange>,
    /** False when the entry is deleted, gone, or already has these values. */
    val canUse: Boolean,
    /** Why it can't be used, when it can't. */
    val note: String?,
)

data class ConflictHistoryUi(
    val loading: Boolean = true,
    val rows: List<LostChangeRow> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

private const val LIMIT = 500

/**
 * State holder of "Changes that lost a conflict": history rows recorded as REMOTE_OVERWRITE (an edit from another phone
 * replaced this phone's version) and IMPORT_CLASH (a re-import met a newer local edit). "Use this version" writes that
 * snapshot's fields back as a normal edit, so the current state goes to history first and nothing is lost.
 */
class ConflictHistoryViewModel(
    private val session: AccountSession,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) : ViewModel() {
    private val _state = MutableStateFlow(ConflictHistoryUi())
    val state: StateFlow<ConflictHistoryUi> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(session.db.entryHistoryDao().observeLostConflicts(LIMIT), session.ledger.observeChanges()) { rows, _ -> rows }
                .catch { e ->
                    if (e is CancellationException) throw e
                    _state.update { it.copy(loading = false, error = LOAD_FAILED) }
                }
                .collect { history ->
                    try {
                        publish(history)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _state.update { it.copy(loading = false, error = LOAD_FAILED) }
                    }
                }
        }
    }

    private suspend fun publish(history: List<com.aditya.houseledger.data.entities.EntryHistoryEntity>) {
        val db = session.db
        val names = Names(db.categoryDao().getAll().associateBy { it.id }, db.walletDao().getAll().associateBy { it.id })
        val rows = history.mapNotNull { h ->
            val snapshot = runCatching { Json.decodeFromString(EntryEntity.serializer(), h.snapshotJson) }.getOrNull() ?: return@mapNotNull null
            val current = db.entryDao().getById(h.entryId)
            val changes = if (current == null) emptyList() else diffFields(current, snapshot, names, zone)
            val alive = current != null && current.sync.deletedAt == null
            LostChangeRow(
                historyId = h.historyId, entryId = h.entryId,
                title = entryTitleOf(current ?: snapshot, names.categoryOrNull((current ?: snapshot).categoryId)),
                reasonLabel = when (h.reason) {
                    HistoryReason.REMOTE_OVERWRITE -> "Your version was replaced by a change from another phone"
                    else -> "The old app's version, set aside because your edit was newer"
                },
                whenLabel = formatWhen(h.recordedAt, zone),
                changes = changes,
                canUse = alive && changes.isNotEmpty() && snapshot.isComplete(),
                note = when {
                    current == null -> "This entry is no longer on this phone."
                    !alive -> "This entry is deleted. Bring it back from Recently deleted first."
                    changes.isEmpty() -> "The entry already has these values."
                    !snapshot.isComplete() -> "This version has no category, so it can't be used as it is. Edit the entry instead."
                    else -> null
                },
            )
        }
        _state.update { it.copy(loading = false, rows = rows, error = null) }
    }

    /** Writes the fields of history row [historyId] onto its entry as a normal edit. A second tap while one runs is ignored. */
    fun useVersion(historyId: Long) {
        var claimed = false
        _state.update { claimed = !it.busy; if (it.busy) it else it.copy(busy = true, message = null) }
        if (!claimed) return
        viewModelScope.launch {
            val message = try {
                val row = session.db.entryHistoryDao().getById(historyId) ?: error("history row is gone")
                val snapshot = Json.decodeFromString(EntryEntity.serializer(), row.snapshotJson)
                val current = session.db.entryDao().getById(row.entryId) ?: error("entry is gone")
                check(current.sync.deletedAt == null) { "entry is deleted" }
                session.entries.update(current.withFieldsOf(snapshot))
                "Done. This entry now has that version."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't use that version. Nothing was changed."
            }
            _state.update { it.copy(busy = false, message = message) }
        }
    }

    private companion object {
        const val LOAD_FAILED = "Couldn't load these changes. Close the screen and open it again."
    }
}
