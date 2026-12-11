package com.aditya.houseledger.ui.add

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.data.entities.TagEntity
import com.aditya.houseledger.data.entities.WalletEntity
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.session.AccountSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus

const val LAST_WALLET_KEY = "ui.lastWalletId"
const val CATEGORY_USAGE_DAYS = 90

data class AddEntryUi(
    val loading: Boolean = true,
    val form: AddEntryState = AddEntryState(),
    /** Live categories for the current type, most used (last 90 days) first, then by sort order. */
    val categories: List<CategoryEntity> = emptyList(),
    val wallets: List<WalletEntity> = emptyList(),
    val saving: Boolean = false,
    /** Latched once the entry is written; the sheet is on its way out and nothing may be saved again. */
    val saved: Boolean = false,
    /** Plain-language message when loading or saving failed. */
    val error: String? = null,
    /** True when the entry being edited cannot be edited on this sheet (a balance adjustment, or it no longer exists). */
    val cannotEdit: Boolean = false,
)

/**
 * State holder of the add/edit sheet. Defaults (last used wallet, most used categories) come from the database;
 * [save] writes through [com.aditya.houseledger.entries.EntryRepository], which records history before an overwrite.
 */
class AddEntryViewModel(
    private val session: AccountSession,
    private val editId: String?,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    /** Remembers the wallet for next time. Best effort: a failure here never turns a saved entry into an error. */
    private val rememberWallet: suspend (String) -> Unit = { id ->
        session.db.syncStateDao().upsert(SyncStateEntity(LAST_WALLET_KEY, id))
    },
) : ViewModel() {
    private val _ui = MutableStateFlow(AddEntryUi())

    val zoneId: TimeZone get() = zone

    /** The current time, for the sheet's "Today" and "Yesterday" labels. */
    fun nowMs(): Long = session.clock.nowMs()
    val ui: StateFlow<AddEntryUi> = _ui.asStateFlow()

    private var allCategories: List<CategoryEntity> = emptyList()
    private var initial: AddEntryState? = null

    /** True once anything was entered or changed; the sheet confirms before discarding. */
    val isDirty: Boolean
        get() {
            val start = initial ?: return false
            return _ui.value.form.copy(errors = emptyMap()) != start
        }

    init {
        viewModelScope.launch {
            try {
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(loading = false, error = "Couldn't open the sheet. Close it and try again.") }
            }
        }
    }

    private suspend fun load() {
        val db = session.db
        val now = session.clock.nowMs()
        val since = LocalDate.parse(toOccurredDate(now, zone)).minus(DatePeriod(days = CATEGORY_USAGE_DAYS)).toString()
        val uses = session.db.ledgerDao().categoryUsage(since).associate { it.categoryId to it.uses }
        allCategories = db.categoryDao().getAll()
            .filter { !it.archived && it.sync.deletedAt == null }
            .sortedWith(compareByDescending<CategoryEntity> { uses[it.id] ?: 0 }.thenBy { it.sortOrder }.thenBy { it.id })
        val wallets = db.walletDao().getAll()
            .filter { !it.archived && it.sync.deletedAt == null }
            .sortedWith(compareBy<WalletEntity> { it.sortOrder }.thenBy { it.id })

        val form: AddEntryState
        if (editId != null) {
            val e = db.entryDao().getById(editId)
            if (e == null || e.sync.deletedAt != null || e.kind == EntryKind.ADJUSTMENT || e.amountPaise < 0) {
                _ui.update { it.copy(loading = false, cannotEdit = true, wallets = wallets) }
                return
            }
            val tagNames = db.entryTagDao().getByEntry(editId).mapNotNull { db.tagDao().getById(it.tagId)?.name }
            form = AddEntryState(
                kind = e.kind, amount = AmountInput.ofPaise(e.amountPaise), categoryId = e.categoryId,
                walletId = e.walletId, toWalletId = e.toWalletId, note = e.note, occurredAt = e.occurredAt,
                payee = e.payee, tagNames = tagNames, editingId = e.id,
            )
        } else {
            val last = db.syncStateDao().getByKey(LAST_WALLET_KEY)?.value
            val walletId = wallets.firstOrNull { it.id == last }?.id ?: wallets.firstOrNull()?.id.orEmpty()
            form = AddEntryState(walletId = walletId, occurredAt = now)
        }
        initial = form
        _ui.update { it.copy(loading = false, form = form, wallets = wallets, categories = categoriesFor(form.kind)) }
    }

    private fun categoriesFor(kind: EntryKind): List<CategoryEntity> = when (kind) {
        EntryKind.EXPENSE -> allCategories.filter { it.kind == CategoryKind.EXPENSE || it.kind == CategoryKind.BOTH }
        EntryKind.INCOME -> allCategories.filter { it.kind == CategoryKind.INCOME || it.kind == CategoryKind.BOTH }
        else -> emptyList()
    }

    private fun edit(f: (AddEntryState) -> AddEntryState) = _ui.update { it.copy(form = f(it.form)) }

    /** For callers that rewrite several fields at once, such as a quick-add parser. */
    fun update(change: (AddEntryState) -> AddEntryState) = edit(change)

    fun press(key: PadKey) = edit { it.press(key) }

    fun setKind(kind: EntryKind) = _ui.update { it.copy(form = it.form.withKind(kind), categories = categoriesFor(kind)) }
    fun setCategory(id: String?) = edit { it.withCategory(id) }
    fun setWallet(id: String) = edit { it.withWallet(id) }
    fun setToWallet(id: String?) = edit { it.withToWallet(id) }
    fun setNote(text: String) = edit { it.withNote(text) }
    fun setPayee(text: String) = edit { it.withPayee(text) }
    fun setDate(epochMs: Long) = edit { it.withDate(epochMs) }
    fun addTag(name: String) = edit { it.addTag(name) }
    fun removeTag(name: String) = edit { it.removeTag(name) }

    /**
     * Validates, then adds or updates the entry. Returns false (with inline errors in [ui], or a message in
     * [AddEntryUi.error]) when nothing was saved. Remembers the wallet for next time.
     */
    suspend fun save(): Boolean {
        val form = _ui.value.form
        if (_ui.value.saved || _ui.value.saving || _ui.value.loading || _ui.value.cannotEdit) return false
        val errors = form.validate()
        if (errors.isNotEmpty()) {
            edit { it.withErrors(errors) }
            return false
        }
        _ui.update { it.copy(saving = true, error = null) }
        // The write runs in viewModelScope, so a caller that leaves the composition (rotation) cannot interrupt it
        // halfway and leave the user free to save the same entry again.
        return viewModelScope.async { persist(form) }.await()
    }

    private suspend fun persist(form: AddEntryState): Boolean {
        try {
            write(form)
        } catch (e: CancellationException) {
            _ui.update { it.copy(saving = false) }
            throw e
        } catch (e: Exception) {
            _ui.update { it.copy(saving = false, error = "Couldn't save this entry. Try again.") }
            return false
        }
        // The entry exists now: latch, so no further save can write it again, whatever happens next.
        _ui.update { it.copy(saved = true) }
        try {
            rememberWallet(form.walletId)
        } catch (e: CancellationException) {
            // Only the next default wallet is lost; the save itself succeeded.
        } catch (e: Exception) {
            // Only the next default wallet is lost.
        }
        _ui.update { it.copy(saving = false) }
        return true
    }

    private suspend fun write(form: AddEntryState) {
        val tagIds = resolveTags(form.tagNames)
        val transfer = form.kind == EntryKind.TRANSFER
        val categoryId = if (transfer) null else form.categoryId
        val toWalletId = if (transfer) form.toWalletId else null
        if (form.editingId == null) {
            session.entries.add(
                EntryDraft(
                    kind = form.kind, amountPaise = form.amount.paise, walletId = form.walletId, toWalletId = toWalletId,
                    categoryId = categoryId, payee = form.payee.trim(), note = form.note.trim(),
                    occurredAt = form.occurredAt, tagIds = tagIds,
                ),
            )
        } else {
            val existing = session.db.entryDao().getById(form.editingId) ?: error("Entry no longer exists")
            session.entries.update(
                existing.copy(
                    kind = form.kind, amountPaise = form.amount.paise, walletId = form.walletId, toWalletId = toWalletId,
                    categoryId = categoryId, payee = form.payee.trim(), note = form.note.trim(), occurredAt = form.occurredAt,
                ),
                tagIds,
            )
        }
    }

    /** Ids for [names]: a live tag with the same name (any case) is reused, otherwise one is created. */
    private suspend fun resolveTags(names: List<String>): List<String> {
        if (names.isEmpty()) return emptyList()
        val tags = session.db.tagDao()
        val live = tags.getAll().filter { it.sync.deletedAt == null }.toMutableList()
        val household = session.db.householdDao().firstId() ?: error("No household yet")
        return names.map { name ->
            live.firstOrNull { it.name.equals(name, ignoreCase = true) }?.id ?: run {
                val tag = TagEntity(
                    session.ids.newId(), household, name,
                    SyncMeta(editedAt = session.clock.nowMs(), editedBy = session.user.uid, dirty = true),
                )
                tags.insert(tag)
                live += tag
                tag.id
            }
        }
    }
}
