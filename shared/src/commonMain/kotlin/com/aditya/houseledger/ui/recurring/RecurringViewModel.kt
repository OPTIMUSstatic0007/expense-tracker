package com.aditya.houseledger.ui.recurring

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.RecurringFrequency
import com.aditya.houseledger.data.RecurringMode
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.RecurringRuleEntity
import com.aditya.houseledger.data.entities.WalletEntity
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.platform.Notifier
import com.aditya.houseledger.recurring.RecurringDraft
import com.aditya.houseledger.recurring.RecurringMaterializer
import com.aditya.houseledger.recurring.RecurringRepository
import com.aditya.houseledger.recurring.RecurringSchedule
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.manage.manageWrite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** A rule that asks first and is waiting for an answer about [period]. */
data class DueItem(val ruleId: String, val period: String, val title: String, val amountPaise: Long, val date: String)

data class RuleRow(val rule: RecurringRuleEntity, val title: String)

data class RecurringUi(
    val loading: Boolean = true,
    val due: List<DueItem> = emptyList(),
    val rules: List<RuleRow> = emptyList(),
    val wallets: List<WalletEntity> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val error: String? = null,
)

class RecurringViewModel(
    private val session: AccountSession,
    private val notifier: Notifier,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) : ViewModel() {
    private val repository = RecurringRepository(session)
    private val materializer = RecurringMaterializer(session, notifier, zone)
    private val _state = MutableStateFlow(RecurringUi())
    val state: StateFlow<RecurringUi> = _state.asStateFlow()

    private fun today() = LocalDate.parse(toOccurredDate(session.clock.nowMs(), zone))

    init {
        viewModelScope.launch {
            try {
                val db = session.db
                combine(db.recurringRuleDao().observeAll(), db.walletDao().observeAll(), db.categoryDao().observeAll()) { rules, wallets, categories ->
                    val names = categories.associate { it.id to it.name }
                    val live = rules.filter { it.sync.deletedAt == null }
                    val now = today().toString()
                    _state.value.copy(
                        loading = false,
                        due = live.filter { it.active && it.mode == RecurringMode.ASK && it.nextDueDate <= now }.sortedBy { it.nextDueDate }.map {
                            DueItem(it.id, RecurringSchedule.periodOf(it, LocalDate.parse(it.nextDueDate)), titleOf(it, names), it.amountPaise, it.nextDueDate)
                        },
                        rules = live.sortedWith(compareBy({ !it.active }, { it.nextDueDate }, { it.id })).map { RuleRow(it, titleOf(it, names)) },
                        wallets = wallets.filter { it.sync.deletedAt == null }.sortedWith(compareBy({ it.sortOrder }, { it.name })),
                        categories = categories.filter { it.sync.deletedAt == null }.sortedWith(compareBy({ it.sortOrder }, { it.name })),
                    )
                }.collect { next -> _state.update { next.copy(error = it.error) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = "Couldn't load your recurring entries. Go back and open this screen again.") }
            }
        }
    }

    /** Adds or changes a rule, and adds its entry at once when it is due today. */
    suspend fun save(id: String?, draft: RecurringDraft): String? = viewModelScope.async {
        manageWrite(FAILED) {
            if (id == null) repository.add(draft, today()) else repository.update(id, draft, today())
        } ?: run {
            notifier.askPermission()
            // The rule is saved either way; if this fails, the daily run adds the entry.
            manageWrite("") { materializer.run(today()) }
            null
        }
    }.await()

    fun setPaused(id: String, paused: Boolean) = write { if (paused) repository.pause(id) else { repository.resume(id, today()); materializer.run(today()) } }
    fun remove(id: String) = write { repository.remove(id) }
    fun confirm(item: DueItem) = write { materializer.confirm(item.ruleId, item.period) }
    fun skip(item: DueItem) = write { materializer.skip(item.ruleId, item.period) }

    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch {
            val error = manageWrite(FAILED, block)
            _state.update { it.copy(error = error) }
        }
    }

    private fun titleOf(rule: RecurringRuleEntity, names: Map<String, String>): String =
        rule.payee.ifBlank { rule.categoryId?.let { names[it] } ?: "" }.ifBlank { rule.note }.ifBlank {
            if (rule.kind == EntryKind.TRANSFER) "Transfer" else "Recurring entry"
        }

    private companion object {
        const val FAILED = "Couldn't save the recurring entry. Try again."
    }
}

internal val WEEK_DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

internal fun scheduleLabel(rule: RecurringRuleEntity): String = when (rule.frequency) {
    RecurringFrequency.MONTHLY -> "Every month on day ${rule.dayOfMonth ?: 1}"
    RecurringFrequency.WEEKLY -> "Every ${WEEK_DAYS[(rule.dayOfWeek ?: 1).coerceIn(1, 7) - 1]}"
}
