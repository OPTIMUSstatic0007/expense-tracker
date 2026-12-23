package com.aditya.houseledger.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.data.entities.WalletEntity
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.home.DAY_NAMES
import com.aditya.houseledger.ui.home.MONTH_NAMES
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** One field that differs between two versions of an entry, as text ready to show. */
data class FieldChange(val label: String, val from: String, val to: String)

/**
 * One row of the entry's history. [snapshot] is the entry as it was before the change [reason] (null when the stored
 * copy cannot be read). [changes] lists what that change altered, field by field.
 */
data class HistoryItem(
    val historyId: Long,
    val reason: HistoryReason,
    val recordedAt: Long,
    val whenLabel: String,
    val snapshot: EntryEntity?,
    val changes: List<FieldChange>,
    /** True when "Use this version" would change something and the entry is not deleted. */
    val canUse: Boolean,
)

data class EntryDetailUi(
    val loading: Boolean = true,
    /** The entry does not exist (any more) in this account. */
    val missing: Boolean = false,
    val entry: EntryEntity? = null,
    val title: String = "",
    val categoryName: String? = null,
    val walletName: String = "",
    val toWalletName: String? = null,
    val tagNames: List<String> = emptyList(),
    val dateLabel: String = "",
    val creatorName: String = "",
    val creatorColour: Long = 0,
    /** "Edited by <name>, <time>". */
    val editedLabel: String = "",
    /** Newest change first. */
    val history: List<HistoryItem> = emptyList(),
    val canEdit: Boolean = false,
    /** True while "Use this version" is being written; a second tap is ignored. */
    val busy: Boolean = false,
    val error: String? = null,
)

/**
 * State holder of the entry detail screen. Reloads whenever entries, wallets, categories, tags or members change, so an
 * edit made from the add sheet shows up at once. A failed load or write becomes [EntryDetailUi.error]; it never ends the
 * change collector.
 */
class EntryDetailViewModel(
    private val session: AccountSession,
    private val entryId: String,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    /** Test seam: runs at the start of every load. */
    private val beforeLoad: suspend () -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(EntryDetailUi())
    val state: StateFlow<EntryDetailUi> = _state.asStateFlow()

    init {
        val db = session.db
        viewModelScope.launch {
            combine(
                session.ledger.observeChanges(), db.categoryDao().observeAll(), db.tagDao().observeAll(), db.memberDao().observeAll(),
            ) { _, _, _, _ -> }
                .catch { e ->
                    if (e is CancellationException) throw e
                    _state.update { it.copy(loading = false, error = LOAD_FAILED) }
                }
                .collect { guarded(LOAD_FAILED) { load() } }
        }
    }

    /**
     * Writes the fields of history row [historyId] back as a normal edit: the current state goes to history first, so
     * nothing is lost and the move can itself be undone the same way.
     */
    fun useVersion(historyId: Long) {
        var claimed = false
        _state.update { claimed = !it.busy; if (it.busy) it else it.copy(busy = true, error = null) }
        if (!claimed) return
        viewModelScope.launch {
            try {
                guarded(USE_FAILED) {
                    val row = session.entries.historyOf(entryId).firstOrNull { it.historyId == historyId }
                        ?: error("History row $historyId is gone")
                    val snapshot = Json.decodeFromString(EntryEntity.serializer(), row.snapshotJson)
                    val current = session.db.entryDao().getById(entryId) ?: error("Entry $entryId is gone")
                    check(current.sync.deletedAt == null) { "Entry $entryId is deleted" }
                    session.entries.update(current.withFieldsOf(snapshot))
                }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private suspend fun guarded(message: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = message) }
        }
    }

    private suspend fun load() {
        beforeLoad()
        val db = session.db
        val entry = db.entryDao().getById(entryId)
        if (entry == null) {
            _state.update { it.copy(loading = false, missing = true, entry = null, history = emptyList(), error = null) }
            return
        }
        val names = Names(
            categories = db.categoryDao().getAll().associateBy { it.id },
            wallets = db.walletDao().getAll().associateBy { it.id },
        )
        val members = db.memberDao().getAll().associateBy { it.uid }
        val tags = db.tagDao().getAll().associateBy { it.id }
        val tagNames = db.entryTagDao().getByEntry(entryId).mapNotNull { tags[it.tagId] }
            .filter { it.sync.deletedAt == null }.map { it.name }.sorted()

        val rows = session.entries.historyOf(entryId)
        val snapshots = rows.map { r -> runCatching { Json.decodeFromString(EntryEntity.serializer(), r.snapshotJson) }.getOrNull() }
        val alive = entry.sync.deletedAt == null
        // Row i recorded the state before change i, so that change is the difference to the next row's state (or today's).
        val history = rows.indices.map { i ->
            val snap = snapshots[i]
            val after = if (i + 1 < rows.size) snapshots[i + 1] else entry
            HistoryItem(
                historyId = rows[i].historyId,
                reason = rows[i].reason,
                recordedAt = rows[i].recordedAt,
                whenLabel = formatWhen(rows[i].recordedAt, zone),
                snapshot = snap,
                changes = if (snap != null && after != null) diffFields(snap, after, names, zone) else emptyList(),
                canUse = alive && snap != null && snap.isComplete() && diffFields(snap, entry, names, zone).isNotEmpty(),
            )
        }.asReversed()

        val creator = members[entry.createdBy]
        val editor = members[entry.sync.editedBy]
        _state.update {
            it.copy(
                loading = false, missing = false, entry = entry,
                title = entryTitleOf(entry, names.categoryOrNull(entry.categoryId)),
                categoryName = names.categoryOrNull(entry.categoryId),
                walletName = names.wallet(entry.walletId),
                toWalletName = entry.toWalletId?.let { id -> names.wallet(id) },
                tagNames = tagNames,
                dateLabel = formatDate(entry.occurredAt, zone),
                creatorName = creator?.displayName ?: UNKNOWN_MEMBER,
                creatorColour = creator?.colour ?: UNKNOWN_COLOUR,
                editedLabel = "Edited by ${editor?.displayName ?: UNKNOWN_MEMBER}, ${formatWhen(entry.sync.editedAt, zone)}",
                history = history,
                canEdit = alive && entry.kind != EntryKind.ADJUSTMENT,
                error = null,
            )
        }
    }

    private companion object {
        const val LOAD_FAILED = "Couldn't load this entry."
        const val USE_FAILED = "Couldn't use that version. Try again."
        const val UNKNOWN_MEMBER = "Unknown member"
        const val UNKNOWN_COLOUR = 0xFF9E9E9EL
    }
}

/** False for an old copy without the category its type needs (an import clash can have one): it could not be saved. */
internal fun EntryEntity.isComplete() = categoryId != null || (kind != EntryKind.EXPENSE && kind != EntryKind.INCOME)

/** The fields "Use this version" brings back. Sync bookkeeping, tags and the id stay as they are now. */
internal fun EntryEntity.withFieldsOf(old: EntryEntity) = copy(
    kind = old.kind, amountPaise = old.amountPaise, walletId = old.walletId, toWalletId = old.toWalletId,
    categoryId = old.categoryId, payee = old.payee, note = old.note, occurredAt = old.occurredAt,
)

/** Names for ids. A removed row still has its name (shown with "(removed)"); an id with no row never shows itself. */
internal class Names(private val categories: Map<String, CategoryEntity>, private val wallets: Map<String, WalletEntity>) {
    fun categoryOrNull(id: String?): String? = id?.let { c ->
        categories[c]?.let { cat -> cat.name.withRemoved(cat.sync.deletedAt) } ?: "Unknown category"
    }

    fun wallet(id: String): String =
        wallets[id]?.let { w -> w.name.withRemoved(w.sync.deletedAt) } ?: "Unknown wallet"

    private fun String.withRemoved(deletedAt: Long?) = if (deletedAt != null) "$this (removed)" else this
}

internal fun entryTitleOf(entry: EntryEntity, categoryName: String?): String =
    entry.payee.ifBlank { categoryName ?: "" }.ifBlank { entry.note }.ifBlank {
        when (entry.kind) {
            EntryKind.EXPENSE -> "Expense"
            EntryKind.INCOME -> "Income"
            EntryKind.TRANSFER -> "Transfer"
            EntryKind.ADJUSTMENT -> "Balance adjustment"
        }
    }

internal fun kindLabel(kind: EntryKind): String = when (kind) {
    EntryKind.EXPENSE -> "Expense"
    EntryKind.INCOME -> "Income"
    EntryKind.TRANSFER -> "Transfer"
    EntryKind.ADJUSTMENT -> "Balance adjustment"
}

/** What differs between [from] and [to], field by field, in the order the screen reads them. */
internal fun diffFields(from: EntryEntity, to: EntryEntity, names: Names, zone: TimeZone): List<FieldChange> = buildList {
    fun text(s: String) = s.ifBlank { "empty" }
    if (from.kind != to.kind) add(FieldChange("Type", kindLabel(from.kind), kindLabel(to.kind)))
    if (from.amountPaise != to.amountPaise) add(FieldChange("Amount", formatInr(from.amountPaise), formatInr(to.amountPaise)))
    if (from.categoryId != to.categoryId) {
        add(FieldChange("Category", names.categoryOrNull(from.categoryId) ?: "none", names.categoryOrNull(to.categoryId) ?: "none"))
    }
    if (from.walletId != to.walletId) add(FieldChange("Wallet", names.wallet(from.walletId), names.wallet(to.walletId)))
    if (from.toWalletId != to.toWalletId) {
        add(FieldChange("To wallet", from.toWalletId?.let(names::wallet) ?: "none", to.toWalletId?.let(names::wallet) ?: "none"))
    }
    if (from.payee != to.payee) add(FieldChange("Payee", text(from.payee), text(to.payee)))
    if (from.note != to.note) add(FieldChange("Note", text(from.note), text(to.note)))
    if (from.occurredAt != to.occurredAt) add(FieldChange("Date", formatDate(from.occurredAt, zone), formatDate(to.occurredAt, zone)))
}

@OptIn(ExperimentalTime::class)
internal fun formatDate(epochMs: Long, zone: TimeZone): String {
    val d = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(zone).date
    return "${DAY_NAMES.getValue(d.dayOfWeek)}, ${d.day} ${MONTH_NAMES.getValue(d.month)} ${d.year}"
}

/** "10 Dec 2026, 12:05 pm". */
@OptIn(ExperimentalTime::class)
internal fun formatWhen(epochMs: Long, zone: TimeZone): String {
    val t = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(zone)
    val hour12 = if (t.hour % 12 == 0) 12 else t.hour % 12
    val minute = t.minute.toString().padStart(2, '0')
    return "${t.day} ${MONTH_NAMES.getValue(t.month)} ${t.year}, $hour12:$minute ${if (t.hour < 12) "am" else "pm"}"
}
