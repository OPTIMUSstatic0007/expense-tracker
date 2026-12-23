package com.aditya.houseledger.ui.health

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.csv.CsvCodec
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.legacy.ImportReport
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.BackupLog
import com.aditya.houseledger.session.WEEKLY_EXPORT_ERROR_KEY
import com.aditya.houseledger.session.csvExporter
import com.aditya.houseledger.session.legacyImportFlow
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.ui.APP_NAME
import com.aditya.houseledger.ui.detail.Names
import com.aditya.houseledger.ui.detail.entryTitleOf
import com.aditya.houseledger.ui.detail.formatWhen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** The entries in the cloud, or why that is not known. The screen never waits for this. */
sealed interface CloudCount {
    data object Loading : CloudCount
    data class Known(val count: Long) : CloudCount
    data object Unreachable : CloudCount
}

/**
 * One row that could not sync. [what] names it in words; [tableName] and [rowId] are for the buttons. [download] is true
 * for a cloud item this phone could not read: normal sync does not fetch it again, so this row is the only record of it.
 */
data class FailureRow(
    val tableName: String,
    val rowId: String,
    val what: String,
    val error: String,
    val attempts: Int,
    val nextTryLabel: String,
    val download: Boolean = false,
)

data class PointRow(val id: String, val label: String, val whenLabel: String, val healthy: Boolean)

data class DataHealthUi(
    val loading: Boolean = true,
    val verdict: HealthVerdict? = null,
    val phoneCount: Long = 0,
    val cloud: CloudCount = CloudCount.Loading,
    val lastSyncLabel: String = "Not synced yet",
    val lastBackupLabel: String = "Never",
    val unsynced: Int = 0,
    val failures: List<FailureRow> = emptyList(),
    val points: List<PointRow> = emptyList(),
    val lastImport: ImportReport? = null,
    /** True when imported entries still sit in Other under a payment method no wallet matched. */
    val hasUnmatchedPayments: Boolean = false,
    /** Versions that lost a conflict and can still be brought back. */
    val lostChanges: Int = 0,
    val csvFrom: String = "",
    val csvTo: String = "",
    val csvError: String? = null,
    /** True while a button's work runs; further taps are ignored. */
    val busy: Boolean = false,
    val message: String? = null,
    /** The screen could not load; plain words. */
    val error: String? = null,
)

internal const val CLOUD_TIMEOUT_MS = 10_000L
private const val LOST_CONFLICT_LIMIT = 500

/**
 * State holder of Data health. The database part (counts, failures, restore points, the verdict) follows the database;
 * the cloud count is fetched on the side and shows "Couldn't reach the cloud" when it fails, so the rest of the screen
 * never waits for the network. Every button's work runs once at a time: a second tap while busy is ignored.
 */
class DataHealthViewModel(
    private val session: AccountSession,
    private val files: () -> HealthFileActions = { UnboundHealthFileActions },
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val cloudTimeoutMs: Long = CLOUD_TIMEOUT_MS,
    /** Test seam: runs at the start of every load. */
    private val beforeLoad: suspend () -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(DataHealthUi())
    val state: StateFlow<DataHealthUi> = _state.asStateFlow()

    private var cloudJob: Job? = null

    init {
        val db = session.db
        viewModelScope.launch {
            val dirty = listOf(
                db.entryDao().observeDirtyCount(), db.walletDao().observeDirtyCount(), db.categoryDao().observeDirtyCount(),
                db.tagDao().observeDirtyCount(), db.budgetDao().observeDirtyCount(), db.recurringRuleDao().observeDirtyCount(),
            )
            combine(
                combine(dirty) { counts -> counts.sum() },
                db.syncFailureDao().observeAll(),
                db.syncStateDao().observeAll(),
                session.ledger.observeChanges(),
                db.entryHistoryDao().observeLostConflicts(LOST_CONFLICT_LIMIT),
            ) { unsynced, failures, _, _, lost -> Triple(unsynced, failures, lost.size) }
                .catch { e ->
                    if (e is CancellationException) throw e
                    _state.update { it.copy(loading = false, error = LOAD_FAILED) }
                }
                .collect { (unsynced, failures, lost) ->
                    try {
                        beforeLoad()
                        publish(unsynced, failures, lost)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _state.update { it.copy(loading = false, error = LOAD_FAILED) }
                    }
                }
        }
        refreshCloud()
    }

    private suspend fun publish(unsynced: Int, failures: List<com.aditya.houseledger.data.entities.SyncFailureEntity>, lost: Int) {
        val db = session.db
        val now = session.clock.nowMs()
        val names = Names(db.categoryDao().getAll().associateBy { it.id }, db.walletDao().getAll().associateBy { it.id })
        val points = session.points.list().sortedByDescending { it.createdAt }
        val lastSync = db.syncStateDao().getByKey("sync.lastSuccessAt")?.value?.toLongOrNull()
        val lastBackup = BackupLog(db).lastOffPhoneExport()
        val weeklyError = db.syncStateDao().getByKey(WEEKLY_EXPORT_ERROR_KEY)?.value?.ifEmpty { null }
        val waiting = failures.map { it.tableName }.distinct().associateWith { waitingIds(it) }
        val rows = failures.sortedWith(compareBy({ it.tableName }, { it.rowId })).map { f ->
            val download = f.rowId !in waiting.getValue(f.tableName)
            FailureRow(
                tableName = f.tableName, rowId = f.rowId, what = describe(f.tableName, f.rowId, names, download),
                error = f.error, attempts = f.attempts, download = download,
                nextTryLabel = if (download) "Tap Retry to read it again" else if (f.nextAttemptAt <= now) "Ready to try again" else "Next automatic try ${formatWhen(f.nextAttemptAt, zone)}",
            )
        }
        val ui = DataHealthUi(
            loading = false,
            verdict = verdict(HealthInputs(unsynced, failures.size, lastSync, lastBackup, points.firstOrNull()?.healthy, now, rows.count { it.download }, weeklyError)),
            phoneCount = session.ledger.liveEntryCount().toLong(),
            lastSyncLabel = lastSync?.let { formatWhen(it, zone) } ?: "Not synced yet",
            lastBackupLabel = lastBackup?.let { formatWhen(it, zone) } ?: "Never",
            unsynced = unsynced, failures = rows,
            points = points.map { PointRow(it.id, it.label, formatWhen(it.createdAt, zone), it.healthy) },
            lastImport = importFlow().lastReport(),
            hasUnmatchedPayments = db.walletDao().firstOfKind(WalletKind.OTHER)?.let { db.entryDao().paymentTextsIn(it.id).isNotEmpty() } ?: false,
            lostChanges = lost,
        )
        _state.update { old ->
            ui.copy(
                cloud = old.cloud, csvFrom = old.csvFrom, csvTo = old.csvTo, csvError = old.csvError,
                busy = old.busy, message = old.message,
            )
        }
    }

    private suspend fun waitingIds(table: String): Set<String> =
        CloudCollection.entries.firstOrNull { it.path == table }?.let { session.engine.waitingToUpload(it) }.orEmpty()

    private suspend fun describe(table: String, rowId: String, names: Names, download: Boolean): String = when (table) {
        CloudCollection.ENTRIES.path -> session.db.entryDao().getById(rowId)?.let { e ->
            "${entryTitleOf(e, names.categoryOrNull(e.categoryId))}, ${formatInr(e.amountPaise)}"
        } ?: if (download) "An entry in the cloud" else "An entry that is no longer on this phone"
        CloudCollection.WALLETS.path -> session.db.walletDao().getById(rowId)?.name?.let { "Wallet $it" } ?: "A wallet"
        CloudCollection.CATEGORIES.path -> session.db.categoryDao().getById(rowId)?.name?.let { "Category $it" } ?: "A category"
        CloudCollection.TAGS.path -> "A tag"
        CloudCollection.BUDGETS.path -> "A budget"
        CloudCollection.RECURRING.path -> "A repeating entry"
        else -> "An item"
    }

    private fun importFlow() = session.legacyImportFlow(zone)

    /** Fetches the cloud's live entry count without blocking anything; offline shows [CloudCount.Unreachable]. */
    fun refreshCloud() {
        cloudJob?.cancel()
        _state.update { it.copy(cloud = CloudCount.Loading) }
        cloudJob = viewModelScope.launch {
            val count = try {
                val hid = session.db.householdDao().firstId()
                if (hid == null) null else withTimeoutOrNull(cloudTimeoutMs) { session.cloud.countLive(hid, CloudCollection.ENTRIES) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            _state.update { it.copy(cloud = if (count == null) CloudCount.Unreachable else CloudCount.Known(count)) }
        }
    }

    // ---- buttons ------------------------------------------------------------------------------------------------

    /** Claims the single work slot; false (and nothing happens) while another button's work runs. */
    private fun claim(): Boolean {
        var claimed = false
        _state.update { claimed = !it.busy; if (it.busy) it else it.copy(busy = true, message = null) }
        return claimed
    }

    private fun work(failure: String, block: suspend () -> String?) {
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

    fun syncNow() = work("Couldn't sync. Check your connection and try again.") {
        val r = session.engine.syncOnce()
        refreshCloud()
        "Synced. Uploaded ${r.push.pushed}, received ${r.pull.applied}."
    }

    fun retry(row: FailureRow) = work("Couldn't try that again. Check your connection and try again.") {
        val collection = CloudCollection.entries.firstOrNull { it.path == row.tableName } ?: return@work "That item can't be retried."
        session.engine.retry(collection, row.rowId)
        val stillFailing = session.db.syncFailureDao().getById(row.tableName, row.rowId) != null
        when {
            !stillFailing -> "Done. That change is up to date."
            row.rowId in waitingIds(row.tableName) -> "Still couldn't upload it. The error is shown on its row."
            else -> "Still couldn't read it from the cloud. The error is shown on its row."
        }
    }

    /**
     * Removes the failure note of a change waiting to upload; the change stays queued and the next sync tries it again.
     * A download failure is refused: its note is the only sign that the phone is missing something.
     */
    fun dismiss(row: FailureRow) = work("Couldn't dismiss that. Try again.") {
        if (row.rowId !in waitingIds(row.tableName)) {
            return@work "This one can't be dismissed: the cloud has something this phone couldn't read."
        }
        session.db.syncFailureDao().delete(row.tableName, row.rowId)
        "Dismissed. A change that is still waiting will be tried again with the next sync."
    }

    fun reimport() = work("Couldn't re-import. Check your connection and try again.") {
        val report = importFlow().reimport(session.user)
        refreshCloud()
        "Re-imported: ${report.created} new, ${report.updated} updated, ${report.clashes.size} kept your newer edit."
    }

    fun setCsvFrom(text: String) = _state.update { it.copy(csvFrom = text, csvError = null) }
    fun setCsvTo(text: String) = _state.update { it.copy(csvTo = text, csvError = null) }

    /** Exports entries between the typed dates (blank means no limit) through the file seam. */
    fun exportCsv() {
        val s = _state.value
        val from = s.csvFrom.trim().ifEmpty { null }
        val to = s.csvTo.trim().ifEmpty { null }
        val bad = listOfNotNull(from, to).firstOrNull { !isIsoDate(it) }
        if (bad != null) {
            _state.update { it.copy(csvError = "Use the form 2026-04-01 for dates, or leave a date empty.") }
            return
        }
        if (from != null && to != null && from > to) {
            _state.update { it.copy(csvError = "The start date is after the end date.") }
            return
        }
        work("Couldn't export the CSV. Try again.") {
            val text = session.csvExporter(zone).export(from, to)
            val rows = CsvCodec.readRecords(text).size - 1
            val name = "$APP_NAME-entries-${com.aditya.houseledger.money.toOccurredDate(session.clock.nowMs(), zone)}.csv"
            if (files().saveCsv(name, text)) "Saved $rows ${if (rows == 1) "entry" else "entries"} to $name." else "Nothing was saved."
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    private companion object {
        const val LOAD_FAILED = "Couldn't load Data health. Close it and open it again."
    }
}

private fun isIsoDate(text: String): Boolean = Regex("""\d{4}-\d{2}-\d{2}""").matches(text) && runCatching { LocalDate.parse(text) }.isSuccess
