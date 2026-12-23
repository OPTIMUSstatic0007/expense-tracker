package com.aditya.houseledger.ui.health

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.legacy.ImportReport
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.legacyImportFlow
import com.aditya.houseledger.session.legacyImporter
import com.aditya.houseledger.ui.detail.Names
import com.aditya.houseledger.ui.detail.entryTitleOf
import com.aditya.houseledger.ui.detail.formatDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone

/** A payment text an import could not match to a wallet, with how many entries still sit in Other because of it. */
data class UnmatchedRow(val text: String, val count: Int)

/** A kind of entry the import put in a default wallet, [count] of which are still there. */
data class DefaultedRow(val kind: EntryKind, val fromWalletId: String, val fromWalletName: String, val count: Int)

data class ClashRow(val entryId: String, val title: String, val dateLabel: String, val amountLabel: String)

data class WalletOption(val id: String, val name: String)

data class ImportReportUi(
    val loading: Boolean = true,
    /** Null when nothing has been imported from the old app's cloud yet; a CSV import has no report. */
    val report: ImportReport? = null,
    val clashes: List<ClashRow> = emptyList(),
    val unmatched: List<UnmatchedRow> = emptyList(),
    val incomeDefaulted: DefaultedRow? = null,
    val expenseDefaulted: DefaultedRow? = null,
    val wallets: List<WalletOption> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

/**
 * State holder of the import report. What is left to fix (unmatched payment texts, entries still in a default wallet)
 * is counted from the database each time, so a fix shows at once and survives closing the screen. Every move goes
 * through [com.aditya.houseledger.entries.EntryRepository], so each entry keeps its history; the work runs one job at
 * a time, and running a move again only picks up what is still in the default wallet.
 */
class ImportReportViewModel(
    private val session: AccountSession,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) : ViewModel() {
    private val _state = MutableStateFlow(ImportReportUi())
    val state: StateFlow<ImportReportUi> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            session.ledger.observeChanges()
                .catch { e ->
                    if (e is CancellationException) throw e
                    _state.update { it.copy(loading = false, error = LOAD_FAILED) }
                }
                .collect {
                    try {
                        load()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _state.update { it.copy(loading = false, error = LOAD_FAILED) }
                    }
                }
        }
    }

    private suspend fun load() {
        val db = session.db
        val report = session.legacyImportFlow(zone).lastReport()
        val wallets = db.walletDao().getAll().filter { it.sync.deletedAt == null && !it.archived }.sortedWith(compareBy({ it.sortOrder }, { it.id }))
        val other = db.walletDao().firstOfKind(WalletKind.OTHER)
        val names = Names(db.categoryDao().getAll().associateBy { it.id }, db.walletDao().getAll().associateBy { it.id })
        val clashes = report?.clashes.orEmpty().mapNotNull { id ->
            db.entryDao().getById(id)?.let { e ->
                ClashRow(e.id, entryTitleOf(e, names.categoryOrNull(e.categoryId)), formatDate(e.occurredAt, zone), formatInr(e.amountPaise))
            }
        }
        // From the entries, not from the last report: a re-import that changed nothing reports no texts, and a CSV import
        // saves no report, but their entries can still be waiting in Other.
        val unmatched = if (other == null) emptyList() else db.entryDao().paymentTextsIn(other.id).map { UnmatchedRow(it.text, it.count) }
        suspend fun defaulted(kind: EntryKind, walletKind: WalletKind): DefaultedRow? {
            val from = db.walletDao().firstOfKind(walletKind) ?: return null
            val n = db.entryDao().defaultedLegacyIds(kind, from.id).size
            return if (n > 0) DefaultedRow(kind, from.id, from.name, n) else null
        }
        val income = if (report == null) null else defaulted(EntryKind.INCOME, WalletKind.BANK)
        val expense = if (report == null) null else defaulted(EntryKind.EXPENSE, WalletKind.CASH)
        _state.update {
            it.copy(
                loading = false, report = report, clashes = clashes, unmatched = unmatched, incomeDefaulted = income,
                expenseDefaulted = expense, wallets = wallets.map { w -> WalletOption(w.id, w.name) }, error = null,
            )
        }
    }

    private fun claim(): Boolean {
        var claimed = false
        _state.update { claimed = !it.busy; if (it.busy) it else it.copy(busy = true, message = null) }
        return claimed
    }

    private fun work(failure: String, block: suspend () -> String) {
        if (!claim()) return
        viewModelScope.launch {
            val message = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure
            }
            _state.update { it.copy(busy = false, message = message) }
        }
    }

    /** Moves every entry with this payment text out of Other into [walletId], in one all-or-nothing step. */
    fun remap(text: String, walletId: String) = work("Couldn't move those entries. Nothing was changed. Try again.") {
        val n = session.legacyImporter(zone).remapPaymentText(text, walletId)
        "Moved $n ${if (n == 1) "entry" else "entries"} for \"$text\"."
    }

    /**
     * Moves what the import put in the default wallet (income in Bank, expenses in Cash) to [toWalletId]. Each entry is
     * re-read just before its change and skipped if it no longer qualifies. If anything stops the run part way, the
     * entries already moved stay moved and running it again moves the rest.
     */
    fun moveDefaulted(kind: EntryKind, toWalletId: String) = work("Couldn't move those entries. Run it again to move the rest.") {
        val db = session.db
        val from = db.walletDao().firstOfKind(if (kind == EntryKind.INCOME) WalletKind.BANK else WalletKind.CASH)
            ?: return@work "There is nothing to move."
        if (from.id == toWalletId) return@work "Pick a different wallet."
        val ids = db.entryDao().defaultedLegacyIds(kind, from.id)
        var moved = 0
        var skipped = 0
        for (id in ids) {
            val current = db.entryDao().getById(id) ?: continue
            if (current.sync.deletedAt != null || current.walletId != from.id || current.legacyPaymentText != null) continue
            try {
                session.entries.update(current.copy(walletId = toWalletId))
                moved++
            } catch (e: InvalidEntry) {
                skipped++
            }
        }
        val to = db.walletDao().getById(toWalletId)?.name ?: "the new wallet"
        buildString {
            append("Moved $moved ${if (moved == 1) "entry" else "entries"} to $to.")
            if (skipped > 0) append(" $skipped couldn't be moved because they are missing details.")
        }
    }

    /** The wallet name the entries sit in now, for the confirm text. */
    fun walletName(id: String): String = _state.value.wallets.firstOrNull { it.id == id }?.name ?: "that wallet"

    fun clearMessage() = _state.update { it.copy(message = null) }

    private companion object {
        const val LOAD_FAILED = "Couldn't load the import report. Close it and open it again."
    }
}
