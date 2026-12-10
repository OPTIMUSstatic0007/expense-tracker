package com.aditya.houseledger.android.debug

import android.app.Activity
import com.aditya.houseledger.android.auth.GoogleAuthGateway
import com.aditya.houseledger.android.di.SessionServices
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.entities.SyncFailureEntity
import com.aditya.houseledger.data.entities.WalletEntity
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.legacy.ImportReport
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SessionStarter
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.CloudStore
import com.aditya.houseledger.sync.SyncStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Everything the temporary debug screen shows. Plan 3 replaces the screen and this holder. */
data class DebugUiState(
    val account: SignedInUser? = null,
    val sessionOpen: Boolean = false,
    val householdName: String? = null,
    val householdId: String? = null,
    val status: SyncStatus? = null,
    val phoneCount: Int? = null,
    /** Cloud live-entry count, or "—" when unknown or the call failed. */
    val cloudCount: String = "—",
    val lastSyncAt: Long? = null,
    val failures: List<SyncFailureEntity> = emptyList(),
    val wallets: List<WalletEntity> = emptyList(),
    val report: ImportReport? = null,
    val startError: String? = null,
    val busy: Boolean = false,
    val message: String? = null,
)

private data class Extras(
    val cloudCount: String = "—",
    val report: ImportReport? = null,
    val remapped: Set<String> = emptySet(),
    val busy: Boolean = false,
    val message: String? = null,
)

private data class DbPart(
    val status: SyncStatus?, val failures: List<SyncFailureEntity>, val lastSyncAt: Long?,
    val householdName: String?, val householdId: String?, val wallets: List<WalletEntity>, val phoneCount: Int,
)

/** Process-lifetime state holder for [DebugScreen]: collects the open session's data and runs the button actions. */
@OptIn(ExperimentalCoroutinesApi::class)
class DebugController(
    private val sessions: SessionManager,
    private val auth: GoogleAuthGateway,
    private val starter: SessionStarter,
    private val cloud: CloudStore,
    private val services: SessionServices,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val extras = MutableStateFlow(Extras())

    val state: StateFlow<DebugUiState> = combine(
        auth.user, starter.lastError, extras, sessions.current.flatMapLatest { s -> if (s == null) flowOf(null) else dbPart(s) },
    ) { user, startError, ex, db ->
        DebugUiState(
            account = user,
            sessionOpen = db != null,
            householdName = db?.householdName,
            householdId = db?.householdId,
            status = db?.status,
            phoneCount = db?.phoneCount,
            cloudCount = ex.cloudCount,
            lastSyncAt = db?.lastSyncAt,
            failures = db?.failures ?: emptyList(),
            wallets = db?.wallets ?: emptyList(),
            report = ex.report?.let { r -> r.copy(unmatchedPaymentTexts = r.unmatchedPaymentTexts.filterKeys { it !in ex.remapped }) },
            startError = startError,
            busy = ex.busy,
            message = ex.message,
        )
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), DebugUiState())

    init {
        scope.launch {
            sessions.current.collectLatest { session ->
                extras.value = Extras()
                if (session != null) {
                    extras.value = extras.value.copy(report = safe { session.reportFlow().lastReport() })
                    refreshCloud(session)
                }
            }
        }
    }

    private fun AccountSession.reportFlow() = services.importFlow(this)

    private fun dbPart(s: AccountSession) = combine(
        combine(s.syncStatus, s.db.syncFailureDao().observeAll(), s.db.syncStateDao().observeAll()) { st, f, state ->
            Triple(st, f, state.firstOrNull { it.key == "sync.lastSuccessAt" }?.value?.toLongOrNull())
        },
        combine(s.db.householdDao().observeAll(), s.db.walletDao().observeAll(), s.db.entryDao().observeAll()) { h, w, e ->
            Triple(h.minWithOrNull(compareBy({ it.createdAt }, { it.id })), w.filter { it.sync.deletedAt == null && !it.archived }, e.count { it.sync.deletedAt == null })
        },
    ) { a, b ->
        DbPart(a.first, a.second, a.third, b.first?.name, b.first?.id, b.second, b.third)
    }

    private suspend fun <T> safe(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun refreshCloud(session: AccountSession) {
        val count = safe {
            val hid = session.db.householdDao().firstId() ?: return@safe null
            cloud.countLive(hid, CloudCollection.ENTRIES).toString()
        }
        extras.value = extras.value.copy(cloudCount = count ?: "—")
    }

    /** Runs [block] as a user action: shows busy, reports any failure as a message, never crashes. */
    private fun action(label: String, block: suspend (AccountSession) -> String?) {
        scope.launch {
            val session = sessions.current.value
            if (session == null) {
                extras.value = extras.value.copy(message = "$label: no open session")
                return@launch
            }
            extras.value = extras.value.copy(busy = true, message = null)
            val msg = try {
                block(session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "$label failed: ${e::class.simpleName}: ${e.message ?: "no message"}"
            }
            extras.value = extras.value.copy(busy = false, message = msg)
        }
    }

    fun refreshCloudCount() { scope.launch { sessions.current.value?.let { refreshCloud(it) } } }

    fun signIn(activity: Activity) {
        scope.launch {
            extras.value = extras.value.copy(message = null)
            auth.signIn(activity).onFailure { extras.value = extras.value.copy(message = "Sign-in failed: ${it::class.simpleName}: ${it.message}") }
        }
    }

    fun signOut() {
        scope.launch {
            try {
                auth.signOut()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                extras.value = extras.value.copy(message = "Sign-out failed: ${e.message}")
            }
        }
    }

    fun retrySetup() {
        scope.launch {
            extras.value = extras.value.copy(busy = true, message = null)
            try {
                starter.retry()
                sessions.current.value?.let {
                    extras.value = extras.value.copy(report = safe { it.reportFlow().lastReport() })
                    refreshCloud(it)
                }
                extras.value = extras.value.copy(busy = false, message = "Setup retried")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                extras.value = extras.value.copy(busy = false, message = "Retry setup failed: ${e.message}")
            }
        }
    }

    fun syncNow() = action("Sync") { s ->
        val r = s.engine.syncOnce()
        refreshCloud(s)
        "Synced: pushed ${r.push.pushed}, failed ${r.push.failed}, pulled ${r.pull.applied}"
    }

    fun retryFailure(f: SyncFailureEntity) = action("Retry") { s ->
        val collection = CloudCollection.entries.firstOrNull { it.path == f.tableName } ?: return@action "Unknown collection ${f.tableName}"
        s.engine.retry(collection, f.rowId)
        s.engine.syncOnce()
        refreshCloud(s)
        "Retried ${f.tableName}/${f.rowId}"
    }

    fun importOrReimport() = action("Import") { s ->
        val flow = services.importFlow(s)
        val first = extras.value.report == null
        val report = if (first) flow.runIfFirstTime(s.user) else flow.reimport(s.user)
        if (report == null) {
            "Nothing to import (already imported once, or no old-app data for this account)"
        } else {
            extras.value = extras.value.copy(report = report, remapped = emptySet())
            "Imported: ${report.created} created, ${report.updated} updated"
        }
    }

    fun remap(text: String, walletId: String) = action("Remap") { s ->
        val hid = s.db.householdDao().firstId() ?: return@action "No household yet"
        val n = services.importer(s, hid).remapPaymentText(text, walletId)
        extras.value = extras.value.copy(remapped = extras.value.remapped + text)
        "Remapped $n entries for \"$text\""
    }

    /** Temporary debug aid: one small expense with the first wallet and expense category, to verify a push. */
    fun addTestEntry() = action("Add test entry") { s ->
        val wallet = s.db.walletDao().getAll().filter { it.sync.deletedAt == null && !it.archived }.minWithOrNull(compareBy({ it.sortOrder }, { it.id }))
            ?: return@action "No wallet yet"
        val category = s.db.categoryDao().getAll()
            .filter { it.sync.deletedAt == null && !it.archived && it.kind != CategoryKind.INCOME }
            .minWithOrNull(compareBy({ it.sortOrder }, { it.id }))
            ?: return@action "No category yet"
        val id = s.entries.add(
            EntryDraft(
                kind = EntryKind.EXPENSE, amountPaise = 100, walletId = wallet.id, categoryId = category.id,
                payee = "DEBUG", note = "debug test entry", occurredAt = s.clock.nowMs(),
            ),
        )
        "Added debug entry $id (Rs 1.00)"
    }
}
