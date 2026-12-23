package com.aditya.houseledger.ui.recurring

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.RecurringFrequency
import com.aditya.houseledger.data.RecurringMode
import com.aditya.houseledger.data.entities.RecurringRuleEntity
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.money.parseRupeesToPaise
import com.aditya.houseledger.recurring.RecurringDraft
import com.aditya.houseledger.ui.manage.ManageError
import com.aditya.houseledger.ui.search.MONTH_LABELS
import kotlinx.coroutines.launch

/** Editor value for "a new rule", next to the ids of existing ones. */
private const val NEW = ""

/** "5 January 2027" for "2027-01-05". */
internal fun plainDate(iso: String): String = "${iso.substring(8, 10).toInt()} ${MONTH_LABELS[iso.substring(5, 7).toInt() - 1]} ${iso.take(4)}"

/** Bills, rent and salary that repeat: what is waiting for an answer, then every rule. */
@Composable
fun RecurringRoute(vm: RecurringViewModel, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }

    LazyColumn(modifier.fillMaxSize().testTag("recurring"), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
        item("add") {
            Button({ editing = NEW }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("recurring-add"), enabled = !ui.loading) { Text("Add a recurring entry") }
        }
        ui.error?.let { message -> item("error") { ManageError(message, "recurring-error") } }
        if (ui.rules.isEmpty() && !ui.loading) {
            item("empty") {
                Text(
                    "Nothing repeats yet. Add things like rent, bills or salary, and they're entered for you on the day.",
                    Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (ui.due.isNotEmpty()) {
            item("due") { Heading("Waiting for you") }
            items(ui.due, key = { "due-${it.ruleId}" }) { d ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                        Detail("${formatInr(d.amountPaise)}, due ${plainDate(d.date)}")
                    }
                    TextButton({ vm.skip(d) }, Modifier.heightIn(min = 48.dp).testTag("due-skip-${d.title}").semantics { contentDescription = "Skip ${d.title}" }) { Text("Skip") }
                    Button({ vm.confirm(d) }, Modifier.heightIn(min = 48.dp).testTag("due-add-${d.title}").semantics { contentDescription = "Add ${d.title}" }) { Text("Add") }
                }
            }
        }
        if (ui.rules.isNotEmpty()) {
            item("rules") { Heading("All recurring entries") }
            items(ui.rules, key = { it.rule.id }) { row -> RuleItem(row, { editing = row.rule.id }) { vm.setPaused(row.rule.id, row.rule.active) } }
        }
    }

    val target = ui.rules.firstOrNull { it.rule.id == editing }?.rule
    if (editing == NEW || target != null) {
        RecurringEditor(
            target, ui,
            onSave = { draft -> vm.save(target?.id, draft).also { if (it == null) editing = null } },
            onRemove = { target?.let { vm.remove(it.id) }; editing = null },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun Heading(text: String) = Text(
    text, Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() },
    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground,
)

@Composable
private fun Detail(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun RuleItem(row: RuleRow, onEdit: () -> Unit, onPause: () -> Unit) {
    val r = row.rule
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f).heightIn(min = 56.dp).clickable(onClickLabel = "Change", role = Role.Button, onClick = onEdit)
                .padding(vertical = 6.dp).testTag("rule-${row.title}"),
        ) {
            Text("${row.title}, ${formatInr(r.amountPaise)}", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
            Detail(scheduleLabel(r) + if (r.mode == RecurringMode.ASK) ", asks first" else "")
            Detail(if (r.active) "Next: ${plainDate(r.nextDueDate)}" else "Paused")
        }
        val action = if (r.active) "Pause" else "Resume"
        TextButton(onPause, Modifier.heightIn(min = 48.dp).testTag("rule-${action.lowercase()}-${row.title}").semantics { contentDescription = "$action ${row.title}" }) { Text(action) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Chips(label: String, options: List<Triple<String, String, Boolean>>, tag: String, onPick: (String) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (id, text, selected) -> FilterChip(selected, { onPick(id) }, { Text(text) }, Modifier.testTag("$tag-$text")) }
        }
    }
}

/** The form for a new rule ([target] null) or for changing one. [onSave] returns null when it worked, or the sentence to show. */
@Composable
private fun RecurringEditor(target: RecurringRuleEntity?, ui: RecurringUi, onSave: suspend (RecurringDraft) -> String?, onRemove: () -> Unit, onDismiss: () -> Unit) {
    var kind by rememberSaveable { mutableStateOf((target?.kind ?: EntryKind.EXPENSE).name) }
    var amount by rememberSaveable { mutableStateOf(target?.let { formatInr(it.amountPaise).replace("₹", "") }.orEmpty()) }
    var payee by rememberSaveable { mutableStateOf(target?.payee.orEmpty()) }
    var note by rememberSaveable { mutableStateOf(target?.note.orEmpty()) }
    var category by rememberSaveable { mutableStateOf(target?.categoryId) }
    var wallet by rememberSaveable { mutableStateOf(target?.walletId ?: ui.wallets.firstOrNull { !it.archived }?.id.orEmpty()) }
    var toWallet by rememberSaveable { mutableStateOf(target?.toWalletId) }
    var frequency by rememberSaveable { mutableStateOf((target?.frequency ?: RecurringFrequency.MONTHLY).name) }
    var monthDay by rememberSaveable { mutableStateOf((target?.dayOfMonth ?: 1).toString()) }
    var weekDay by rememberSaveable { mutableStateOf(target?.dayOfWeek ?: 1) }
    var mode by rememberSaveable { mutableStateOf((target?.mode ?: RecurringMode.AUTO).name) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val transfer = kind == EntryKind.TRANSFER.name
    val monthly = frequency == RecurringFrequency.MONTHLY.name

    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text("Stop this recurring entry?") },
            text = { Text("It won't be added any more. Entries it already added stay.") },
            confirmButton = { TextButton(onRemove, Modifier.heightIn(min = 48.dp).testTag("recurring-remove-yes")) { Text("Stop it") } },
            dismissButton = { TextButton({ removing = false }, Modifier.heightIn(min = 48.dp)) { Text("Keep it") } },
        )
        return
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (target == null) "New recurring entry" else "Change recurring entry") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Chips("Type", listOf(EntryKind.EXPENSE to "Expense", EntryKind.INCOME to "Income", EntryKind.TRANSFER to "Transfer").map { (k, t) -> Triple(k.name, t, k.name == kind) }, "rk") {
                    if (it != kind) { kind = it; category = null }
                    error = null
                }
                OutlinedTextField(amount, { amount = it; error = null }, Modifier.fillMaxWidth().testTag("recurring-amount"), label = { Text("Amount (₹)") }, singleLine = true)
                OutlinedTextField(payee, { payee = it }, Modifier.fillMaxWidth().testTag("recurring-payee"), label = { Text("Name, like Rent or Netflix") }, singleLine = true)
                if (!transfer) {
                    val fitting = ui.categories.filter {
                        (it.kind == CategoryKind.BOTH || it.kind.name == kind) && !it.archived || it.id == target?.categoryId && target.kind.name == kind
                    }
                    Chips("Category", fitting.map { Triple(it.id, "${it.emoji} ${it.name}".trim(), it.id == category) }, "rc") { category = it; error = null }
                }
                val wallets = ui.wallets.filter { !it.archived || it.id == target?.walletId || it.id == target?.toWalletId }
                Chips(if (transfer) "From" else "Wallet", wallets.map { Triple(it.id, it.name, it.id == wallet) }, "rw") { wallet = it; error = null }
                if (transfer) Chips("To", wallets.filter { it.id != wallet }.map { Triple(it.id, it.name, it.id == toWallet) }, "rt") { toWallet = it; error = null }
                Chips("Repeats", listOf(RecurringFrequency.MONTHLY to "Every month", RecurringFrequency.WEEKLY to "Every week").map { (f, t) -> Triple(f.name, t, f.name == frequency) }, "rf") { frequency = it }
                if (monthly) {
                    OutlinedTextField(
                        monthDay, { monthDay = it; error = null }, Modifier.fillMaxWidth().testTag("recurring-day"), label = { Text("Day of the month") }, singleLine = true,
                        supportingText = { Text("In a shorter month, 31 means its last day") },
                    )
                } else {
                    Chips("On", WEEK_DAYS.mapIndexed { i, d -> Triple("${i + 1}", d, weekDay == i + 1) }, "rd") { weekDay = it.toInt() }
                }
                Chips("When it's due", listOf(RecurringMode.AUTO to "Add it for me", RecurringMode.ASK to "Ask me first").map { (m, t) -> Triple(m.name, t, m.name == mode) }, "rm") { mode = it }
                OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth().testTag("recurring-note"), label = { Text("Note") }, singleLine = true)
                error?.let { ManageError(it, "recurring-form-error") }
                if (target != null) TextButton({ removing = true }, Modifier.heightIn(min = 48.dp).testTag("recurring-remove")) { Text("Stop this recurring entry") }
            }
        },
        confirmButton = {
            TextButton(
                {
                    saving = true
                    scope.launch {
                        try {
                            error = onSave(
                                RecurringDraft(
                                    EntryKind.valueOf(kind), parseRupeesToPaise(amount) ?: 0, wallet, toWallet, category, payee, note, RecurringFrequency.valueOf(frequency),
                                    if (monthly) monthDay.trim().toIntOrNull() ?: 0 else weekDay, RecurringMode.valueOf(mode),
                                ),
                            )
                        } finally {
                            saving = false
                        }
                    }
                },
                Modifier.heightIn(min = 48.dp).testTag("recurring-save"), enabled = !saving,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss, Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("recurring-cancel"), enabled = !saving) { Text("Cancel") } },
    )
}
