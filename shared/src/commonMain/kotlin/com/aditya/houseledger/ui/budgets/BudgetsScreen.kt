package com.aditya.houseledger.ui.budgets

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.budgets.BudgetProgress
import com.aditya.houseledger.budgets.BudgetRepository
import com.aditya.houseledger.budgets.BudgetThresholds
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.money.parseRupeesToPaise
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.platform.Notifier
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.components.EmptyState
import com.aditya.houseledger.ui.todayFlow
import com.aditya.houseledger.ui.manage.ManageError
import com.aditya.houseledger.ui.manage.manageWrite
import com.aditya.houseledger.ui.recurring.Chips
import com.aditya.houseledger.ui.theme.LocalHlColors
import com.aditya.houseledger.ui.theme.LocalMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone

data class BudgetsUi(
    val loading: Boolean = true,
    val budgets: List<BudgetProgress> = emptyList(),
    /** Categories that can still get a budget. */
    val free: List<CategoryEntity> = emptyList(),
    val error: String? = null,
)

class BudgetsViewModel(
    private val session: AccountSession,
    private val notifier: Notifier,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) : ViewModel() {
    private val repository = BudgetRepository(session)
    private val _state = MutableStateFlow(BudgetsUi())
    val state: StateFlow<BudgetsUi> = _state.asStateFlow()

    private fun month() = toOccurredDate(session.clock.nowMs(), zone).take(7)

    init {
        viewModelScope.launch {
            try {
                combine(repository.observeChanges(), todayFlow(session.clock, zone)) { _, _ -> }.collect {
                    val budgets = repository.progress(month())
                    val taken = budgets.map { it.categoryId }.toSet()
                    val free = session.db.categoryDao().getAll()
                        .filter { it.sync.deletedAt == null && !it.archived && it.kind != CategoryKind.INCOME && it.id !in taken }
                        .sortedWith(compareBy({ it.sortOrder }, { it.name }))
                    _state.update { it.copy(loading = false, budgets = budgets, free = free) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = "Couldn't load your budgets. Close the app and open it again.") }
            }
        }
    }

    suspend fun save(categoryId: String, limitPaise: Long): String? = viewModelScope.async {
        manageWrite("Couldn't save the budget. Try again.") { repository.set(categoryId, limitPaise, month()) }.also { if (it == null) notifier.askPermission() }
    }.await()

    fun remove(id: String) {
        viewModelScope.launch {
            val error = manageWrite("Couldn't remove the budget. Try again.") { repository.remove(id) }
            _state.update { it.copy(error = error) }
        }
    }
}

/** Editor value for "a new budget", next to the ids of existing ones. */
private const val NEW = ""

@Composable
fun BudgetsRoute(vm: BudgetsViewModel, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }

    if (ui.budgets.isEmpty() && !ui.loading && ui.error == null) {
        EmptyState(
            "No budgets yet", "Set a monthly limit for a category and see how much is left as you spend.", modifier.testTag("budgets-empty"),
            actionLabel = "Set a budget", onAction = { editing = NEW },
        )
    } else {
        LazyColumn(modifier.fillMaxSize().testTag("budgets"), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
            ui.error?.let { message -> item("error") { ManageError(message, "budgets-error") } }
            items(ui.budgets, key = { it.budgetId }) { b ->
                BudgetBar(b, Modifier.clickable(onClickLabel = "Change", role = Role.Button) { editing = b.budgetId }.padding(vertical = 10.dp).testTag("budget-${b.categoryName}"))
            }
            if (ui.free.isNotEmpty()) {
                item("add") { Button({ editing = NEW }, Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp).testTag("budget-add")) { Text("Set another budget") } }
            }
        }
    }

    val target = ui.budgets.firstOrNull { it.budgetId == editing }
    if (editing == NEW || target != null) {
        BudgetEditor(
            target, ui.free,
            onSave = { category, limit -> vm.save(category, limit).also { if (it == null) editing = null } },
            onRemove = { target?.let { vm.remove(it.budgetId) }; editing = null },
            onDismiss = { editing = null },
        )
    }
}

/** What is left, or how far over, in words: the colour of the bar only repeats it. */
internal fun budgetLeft(b: BudgetProgress): String = when {
    b.spentPaise > b.limitPaise -> "${formatInr(b.spentPaise - b.limitPaise)} over"
    b.spentPaise == b.limitPaise -> "Nothing left"
    else -> "${formatInr(b.limitPaise - b.spentPaise)} left"
}

/** One budget: name, amounts and a bar that fills when it appears. Used on Home too. */
@Composable
fun BudgetBar(budget: BudgetProgress, modifier: Modifier = Modifier) {
    val colours = LocalHlColors.current
    val target = if (budget.limitPaise <= 0) 0f else (budget.spentPaise.toFloat() / budget.limitPaise.toFloat()).coerceIn(0f, 1f)
    val motion = LocalMotion.current
    val fill = remember { Animatable(if (motion.reduced) target else 0f) }
    LaunchedEffect(target, motion.reduced) {
        if (motion.reduced) fill.snapTo(target) else fill.animateTo(target, tween(600, easing = FastOutSlowInEasing))
    }
    val colour = when {
        budget.percent >= BudgetThresholds.FULL -> colours.expense
        budget.percent >= BudgetThresholds.NEARLY -> colours.budgetFill
        else -> MaterialTheme.colorScheme.primary
    }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${budget.emoji} ${budget.categoryName}".trim(), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground)
            Text(budgetLeft(budget), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground)
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(colours.budgetTrack)) {
            Box(Modifier.fillMaxWidth(fill.value).height(8.dp).background(colour))
        }
        Text(
            "${formatInr(budget.spentPaise)} of ${formatInr(budget.limitPaise)} this month", Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BudgetEditor(
    target: BudgetProgress?, free: List<CategoryEntity>, onSave: suspend (String, Long) -> String?, onRemove: () -> Unit, onDismiss: () -> Unit,
) {
    var category by rememberSaveable { mutableStateOf(target?.categoryId.orEmpty()) }
    var amount by rememberSaveable { mutableStateOf(target?.let { formatInr(it.limitPaise).replace("₹", "") }.orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(target?.let { "Budget for ${it.categoryName}" } ?: "New budget") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(amount, { amount = it; error = null }, Modifier.fillMaxWidth().testTag("budget-amount"), label = { Text("Limit each month (₹)") }, singleLine = true)
                if (target == null) Chips("Category", free.map { Triple(it.id, "${it.emoji} ${it.name}".trim(), it.id == category) }, "bc") { category = it; error = null }
                error?.let { ManageError(it, "budget-form-error") }
                if (target != null) TextButton(onRemove, Modifier.heightIn(min = 48.dp).testTag("budget-remove"), enabled = !saving) { Text("Remove this budget") }
            }
        },
        confirmButton = {
            TextButton(
                {
                    saving = true
                    scope.launch {
                        try {
                            error = onSave(category, parseRupeesToPaise(amount) ?: 0)
                        } finally {
                            saving = false
                        }
                    }
                },
                Modifier.heightIn(min = 48.dp).testTag("budget-save"), enabled = !saving,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss, Modifier.heightIn(min = 48.dp).testTag("budget-cancel"), enabled = !saving) { Text("Cancel") } },
    )
}
