package com.aditya.houseledger.ui.switching

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.csv.UnrecognisedCsvFormat
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.csvImporter
import com.aditya.houseledger.ui.health.HealthFileActions
import com.aditya.houseledger.ui.health.UnboundHealthFileActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone

/** The cutover checklist (spec 9.3). Step 3 is the one that loses data if ignored. */
internal val SWITCHING_STEPS: List<String> = listOf(
    "In the old app, open Database Center and tap Sync Now. Check that nothing is pending.",
    "In the old app, export a CSV and save it off the phone.",
    "Do not sign out of the old app: it deletes its data on sign-out",
    "Install this app, sign in, and let it import.",
    "Check the Compare card below: this app's entry count, total added, total spent and balance should match the old app's numbers.",
    "If anything is missing, import the old CSV. Entries already here are skipped.",
    "After a period you choose, uninstall the old app. This app never removes the old app's data from the cloud.",
)

/** The step that must stand out. */
internal const val WARNING_STEP = 3

data class StepRow(val number: Int, val text: String, val done: Boolean, val warning: Boolean)

/** Figures over every live entry, by SQL. Transfers and adjustments are in neither [addedPaise] nor [spentPaise]. */
data class CompareNumbers(val entryCount: Int, val addedPaise: Long, val spentPaise: Long, val balancePaise: Long)

data class WalletInput(val walletId: String, val name: String, val balancePaise: Long, val text: String = "", val error: String? = null)

data class SwitchingUi(
    val loading: Boolean = true,
    val steps: List<StepRow> = emptyList(),
    val compare: CompareNumbers? = null,
    val wallets: List<WalletInput> = emptyList(),
    /** Set when the owner has reviewed the typed balances: what will be added, waiting for a confirm. */
    val pending: List<WalletDifference>? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

private fun stepKey(n: Int) = "switching.step.$n"

/**
 * State holder of "Switching from the old app": the ticked checklist, the Compare figures (SQL over all entries), the
 * old-CSV import through the file seam, and the "what is really in each wallet" step. Typing balances only fills fields;
 * nothing is written until the owner confirms the listed differences, and then [WalletAdjuster] adds each difference
 * once.
 */
class CompareViewModel(
    private val session: AccountSession,
    private val files: () -> HealthFileActions = { UnboundHealthFileActions },
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) : ViewModel() {
    private val _state = MutableStateFlow(SwitchingUi())
    val state: StateFlow<SwitchingUi> = _state.asStateFlow()
    private val adjuster = WalletAdjuster(session)

    init {
        viewModelScope.launch {
            combine(session.ledger.observeChanges(), session.db.syncStateDao().observeAll()) { _, state -> state }
                .catch { e ->
                    if (e is CancellationException) throw e
                    _state.update { it.copy(loading = false, error = LOAD_FAILED) }
                }
                .collect { syncState ->
                    try {
                        publish(syncState.filter { it.value == "true" }.map { it.key }.toSet())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _state.update { it.copy(loading = false, error = LOAD_FAILED) }
                    }
                }
        }
    }

    private suspend fun publish(ticked: Set<String>) {
        val ledger = session.ledger
        val all = ledger.allTimeSummary()
        val compare = CompareNumbers(ledger.incomeExpenseCount(), all.addedPaise, all.spentPaise, ledger.totalBalance())
        val balances = ledger.walletBalances()
        _state.update { old ->
            old.copy(
                loading = false,
                steps = SWITCHING_STEPS.mapIndexed { i, text -> StepRow(i + 1, text, stepKey(i + 1) in ticked, i + 1 == WARNING_STEP) },
                compare = compare,
                wallets = balances.map { b ->
                    val typed = old.wallets.firstOrNull { it.walletId == b.walletId }
                    WalletInput(b.walletId, b.name, b.balancePaise, typed?.text.orEmpty(), typed?.error)
                },
                error = null,
            )
        }
    }

    fun setStepDone(number: Int, done: Boolean) {
        if (number !in 1..SWITCHING_STEPS.size) return
        viewModelScope.launch {
            try {
                session.db.syncStateDao().upsert(SyncStateEntity(stepKey(number), done.toString()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = "Couldn't save that tick. Try again.") }
            }
        }
    }

    fun setActual(walletId: String, text: String) = _state.update { s ->
        s.copy(wallets = s.wallets.map { if (it.walletId == walletId) it.copy(text = text, error = null) else it })
    }

    /** Checks what was typed and lists what would change. Writes nothing. */
    fun review() {
        val typed = _state.value.wallets.map { it to parseTypedAmount(it.text) }
        if (typed.any { it.second == TypedAmount.Invalid }) {
            _state.update { s ->
                s.copy(wallets = s.wallets.map { w ->
                    if (parseTypedAmount(w.text) == TypedAmount.Invalid) w.copy(error = "Type an amount like 1,250 or -300") else w
                })
            }
            return
        }
        val actual = actualMap(typed)
        if (actual.isEmpty()) {
            _state.update { it.copy(message = "Type at least one amount first. An empty wallet is left alone.") }
            return
        }
        viewModelScope.launch {
            try {
                val differences = adjuster.differences(actual)
                _state.update {
                    if (differences.isEmpty()) it.copy(message = "Nothing to change: those balances already match.", pending = null)
                    else it.copy(pending = differences, message = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = "Couldn't check the balances. Try again.") }
            }
        }
    }

    fun cancelPending() = _state.update { it.copy(pending = null) }

    /** Adds the reviewed adjustments. A second tap while it runs is ignored, and a repeat finds nothing left to add. */
    fun confirmAdjust() {
        var claimed = false
        _state.update { claimed = !it.busy; if (it.busy) it else it.copy(busy = true, pending = null, message = null) }
        if (!claimed) return
        val actual = actualMap(_state.value.wallets.map { it to parseTypedAmount(it.text) })
        viewModelScope.launch {
            val message = try {
                val n = adjuster.adjust(actual)
                _state.update { s -> s.copy(wallets = s.wallets.map { it.copy(text = "", error = null) }) }
                if (n == 0) "Nothing to change: those balances already match." else "Added $n balance ${if (n == 1) "adjustment" else "adjustments"}."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't set the balances. Check the balances shown and try again; nothing is added twice."
            }
            _state.update { it.copy(busy = false, message = message) }
        }
    }

    private fun actualMap(typed: List<Pair<WalletInput, TypedAmount>>): Map<String, Long> =
        typed.mapNotNull { (w, t) -> (t as? TypedAmount.Valid)?.let { w.walletId to it.paise } }.toMap()

    /** Imports a CSV the owner picks (this app's format or the old app's). Entries that are already here are skipped. */
    fun importOldCsv() {
        var claimed = false
        _state.update { claimed = !it.busy; if (it.busy) it else it.copy(busy = true, message = null) }
        if (!claimed) return
        viewModelScope.launch {
            val message = try {
                val text = files().pickCsv()
                if (text == null) "No file was chosen." else {
                    val r = session.csvImporter(zone).import(text)
                    buildString {
                        append("Imported ${r.imported}, skipped ${r.duplicatesSkipped} already here.")
                        if (r.rowsRejected.isNotEmpty()) append(" ${r.rowsRejected.size} rows couldn't be read (lines ${r.rowsRejected.take(10).joinToString(", ")}${if (r.rowsRejected.size > 10) ", and more" else ""}).")
                        if (r.unmatchedPaymentTexts.isNotEmpty()) append(" Some payment methods went to Other; the import report lets you move them.")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnrecognisedCsvFormat) {
                "This file isn't a ${com.aditya.houseledger.ui.APP_NAME} or old-app CSV export. Nothing was imported."
            } catch (e: Exception) {
                "Couldn't import that file. Nothing was imported."
            }
            _state.update { it.copy(busy = false, message = message) }
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    private companion object {
        const val LOAD_FAILED = "Couldn't load this screen. Close it and open it again."
    }
}
