package com.aditya.houseledger.ui.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.ui.components.Choice
import com.aditya.houseledger.ui.components.ChoiceDialog
import com.aditya.houseledger.ui.components.ConfirmDialog
import com.aditya.houseledger.ui.components.EmptyState

/** The import report: [ImportReportScreen] fed by an [ImportReportViewModel]. */
@Composable
fun ImportReportRoute(vm: ImportReportViewModel, onOpenConflicts: () -> Unit, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    ImportReportScreen(ui, vm::remap, vm::moveDefaulted, onOpenConflicts, modifier)
}

/** What the last import from the old app did, and the one-tap fixes for what it could not place. Stateless apart from its dialogs. */
@Composable
fun ImportReportScreen(
    ui: ImportReportUi,
    onRemap: (text: String, walletId: String) -> Unit,
    onMoveDefaulted: (kind: EntryKind, walletId: String) -> Unit,
    onOpenConflicts: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The text being remapped, then the kind being moved and the wallet picked for it.
    var remapText by rememberSaveable { mutableStateOf<String?>(null) }
    var moveKind by rememberSaveable { mutableStateOf<String?>(null) }
    var moveTo by rememberSaveable { mutableStateOf<String?>(null) }

    val report = ui.report
    if (ui.loading && ui.error == null) { Column(modifier.fillMaxSize()) {}; return }
    // Without a report there can still be CSV entries to place, or the result of placing the last of them.
    if (report == null && ui.unmatched.isEmpty() && ui.message == null && ui.error == null) {
        EmptyState("Nothing imported yet", "Once your old app's entries are imported, a summary shows here.", modifier)
        return
    }
    LazyColumn(modifier.fillMaxSize().testTag("report-list"), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp)) {
        ui.error?.let { item { Text(it, Modifier.padding(20.dp).testTag("report-error"), color = MaterialTheme.colorScheme.error) } }
        ui.message?.let { item { Text(it, Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("report-message"), color = MaterialTheme.colorScheme.onBackground) } }

        if (report != null) {
            item { Heading("What was imported") }
            item {
                Column(Modifier.padding(horizontal = 20.dp).testTag("report-counts")) {
                    Count("New entries", report.created)
                    Count("Updated", report.updated)
                    Count("Already the same", report.unchanged)
                    Count("Deleted in the old app", report.tombstoned)
                    Count("Couldn't be imported", report.rejected)
                }
            }

            item { Heading("Your newer edits that were kept (${ui.clashes.size})") }
            if (ui.clashes.isEmpty()) {
                item { Quiet("Nothing clashed.", "report-no-clashes") }
            } else {
                items(ui.clashes, key = { "clash-${it.entryId}" }) { c ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 4.dp).testTag("clash-${c.entryId}"), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(c.title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                            Text(c.dateLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(c.amountLabel, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                    }
                }
            }
            item { TextButton(onOpenConflicts, Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp).testTag("report-open-conflicts")) { Text("See the old versions") } }
        }

        item { Heading("Payment methods it couldn't match") }
        if (ui.unmatched.isEmpty()) {
            item { Quiet("Every payment method was matched to a wallet.", "report-no-unmatched") }
        } else {
            items(ui.unmatched, key = { "unmatched-${it.text}" }) { u ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 4.dp).testTag("unmatched-${u.text}"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("\"${u.text}\"", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                        Text("${u.count} ${if (u.count == 1) "entry" else "entries"} in Other", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(
                        onClick = { remapText = u.text }, enabled = !ui.busy,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("remap-${u.text}").semantics { contentDescription = "Move entries for ${u.text} to a wallet" },
                    ) { Text("Move to…") }
                }
            }
        }

        if (report != null) {
            item { Heading("Entries the import put in a default wallet") }
            item { DefaultedBlock(ui.incomeDefaulted, "Income", "income", ui.busy, "move-income") { moveKind = EntryKind.INCOME.name } }
            item { DefaultedBlock(ui.expenseDefaulted, "Expenses", "expenses", ui.busy, "move-expense") { moveKind = EntryKind.EXPENSE.name } }
        }
    }

    remapText?.let { text ->
        ChoiceDialog(
            "Move \"$text\" to which wallet?",
            ui.wallets.filter { !it.name.equals("Other", ignoreCase = true) }.map { Choice(it.id, it.name) },
            onPick = { onRemap(text, it); remapText = null }, onDismiss = { remapText = null },
        )
    }
    val kind = moveKind?.let { EntryKind.valueOf(it) }
    val row = when (kind) { EntryKind.INCOME -> ui.incomeDefaulted; EntryKind.EXPENSE -> ui.expenseDefaulted; else -> null }
    if (kind != null && row != null && moveTo == null) {
        ChoiceDialog(
            "Move all ${if (kind == EntryKind.INCOME) "income" else "expenses"} to which wallet?",
            ui.wallets.filter { it.id != row.fromWalletId }.map { Choice(it.id, it.name) },
            onPick = { moveTo = it }, onDismiss = { moveKind = null },
        )
    }
    val to = moveTo
    if (kind != null && row != null && to != null) {
        val toName = ui.wallets.firstOrNull { it.id == to }?.name ?: "that wallet"
        ConfirmDialog(
            title = "Move ${row.count} ${if (kind == EntryKind.INCOME) "income" else "expense"} ${if (row.count == 1) "entry" else "entries"}?",
            body = "From ${row.fromWalletName} to $toName. Each entry keeps its history, so you can change one back from its own screen.",
            confirmLabel = "Move ${row.count}",
            onConfirm = { onMoveDefaulted(kind, to); moveKind = null; moveTo = null },
            onDismiss = { moveKind = null; moveTo = null },
        )
    }
}

@Composable
private fun DefaultedBlock(row: DefaultedRow?, noun: String, lower: String, busy: Boolean, tag: String, onClick: () -> Unit) {
    if (row == null) {
        Quiet("No $lower are waiting in a default wallet.", "$tag-none")
        return
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Text("${row.count} ${noun.lowercase()} with no payment method went to ${row.fromWalletName}.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.testTag("$tag-count"))
        OutlinedButton(onClick, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)) {
            Text("Move all $lower defaulted to ${row.fromWalletName}")
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
}

@Composable
private fun Count(label: String, n: Int) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
        Text("$n", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
    }
}

@Composable
private fun Quiet(text: String, tag: String) {
    Text(text, Modifier.padding(horizontal = 20.dp, vertical = 6.dp).testTag(tag), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
