package com.aditya.houseledger.ui.switching

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.ui.components.ConfirmDialog
import com.aditya.houseledger.ui.health.ActionButton
import com.aditya.houseledger.ui.health.HealthFileAction
import com.aditya.houseledger.ui.health.HealthFileActions

@Composable
fun SwitchingRoute(vm: CompareViewModel, files: HealthFileActions, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    SwitchingScreen(
        ui, files, onStep = vm::setStepDone, onActual = vm::setActual, onReview = vm::review,
        onConfirm = vm::confirmAdjust, onCancel = vm::cancelPending, onImportCsv = vm::importOldCsv, modifier = modifier,
    )
}

/** The cutover checklist, the Compare card, the old-CSV import and the "what is really in each wallet" step. */
@Composable
fun SwitchingScreen(
    ui: SwitchingUi,
    files: HealthFileActions,
    onStep: (Int, Boolean) -> Unit,
    onActual: (walletId: String, text: String) -> Unit,
    onReview: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onImportCsv: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (ui.loading && ui.error == null) { Column(modifier.fillMaxSize()) {}; return }
    Column(modifier.fillMaxSize()) {
    // Pinned above the list, so the result of a button far down the page is always in view.
    ui.error?.let { Text(it, Modifier.padding(20.dp).testTag("switching-error"), color = MaterialTheme.colorScheme.error) }
    ui.message?.let { Text(it, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("switching-message"), color = MaterialTheme.colorScheme.onBackground) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("switching-list"), contentPadding = PaddingValues(bottom = 32.dp)) {

        item { Heading("Checklist") }
        items(ui.steps, key = { "step-${it.number}" }) { s -> StepItem(s, onStep) }

        item { Heading("Compare") }
        item { ui.compare?.let { CompareCard(it) } }

        item { Heading("Import the old app's CSV") }
        item {
            Text(
                "Entries already in this app are skipped, so it is safe to import the same file twice.",
                Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item { ActionButton("Import old CSV", enabled = !ui.busy, reason = files.unavailableReason(HealthFileAction.IMPORT_CSV), tag = "switching-import-csv", onClick = onImportCsv) }

        item { Heading("Set what's actually in each wallet today") }
        item {
            Text(
                "Check Compare first: this adds balance adjustments, which change the balance. Leave a wallet empty to leave it alone. A wallet can be negative: type -300.",
                Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(ui.wallets, key = { "wallet-${it.walletId}" }) { w ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp).testTag("wallet-${w.walletId}")) {
                Text("${w.name}: now ${formatInr(w.balancePaise)}", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                OutlinedTextField(
                    value = w.text, onValueChange = { onActual(w.walletId, it) }, singleLine = true,
                    label = { Text("Actual amount in ${w.name}") }, isError = w.error != null,
                    supportingText = w.error?.let { e -> { Text(e, Modifier.testTag("wallet-error-${w.walletId}")) } },
                    modifier = Modifier.fillMaxWidth().testTag("actual-${w.walletId}"),
                )
            }
        }
        item { ActionButton("Review the changes", enabled = !ui.busy && ui.wallets.isNotEmpty(), reason = null, tag = "switching-review", onClick = onReview) }
    }
    }

    ui.pending?.let { diffs ->
        ConfirmDialog(
            title = "Add ${diffs.size} balance ${if (diffs.size == 1) "adjustment" else "adjustments"}?",
            body = diffs.joinToString("\n") { "${it.name}: ${formatInr(it.currentPaise)} to ${formatInr(it.actualPaise)} (${formatInr(it.differencePaise, showPlus = true)})" } +
                "\n\nEach one shows up in your entries. To change a balance again, enter its new amount here.",
            confirmLabel = "Add",
            onConfirm = onConfirm, onDismiss = onCancel,
        )
    }
}

@Composable
private fun StepItem(s: StepRow, onStep: (Int, Boolean) -> Unit) {
    if (s.warning) {
        // Bold, boxed and labelled "Warning", so it stands out without relying on colour.
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("step-warning"),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(2.dp, MaterialTheme.colorScheme.onBackground),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(Modifier.toggleable(value = s.done, role = Role.Checkbox, onValueChange = { onStep(s.number, it) }).padding(8.dp).heightIn(min = 48.dp).testTag("step-${s.number}"), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(s.done, onCheckedChange = null)
                Column(Modifier.padding(start = 8.dp)) {
                    Text("Warning, step ${s.number}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
                    Text(s.text, Modifier.testTag("step-warning-text"), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
                }
            }
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 4.dp).testTag("step-${s.number}")
            .toggleable(value = s.done, role = Role.Checkbox, onValueChange = { onStep(s.number, it) }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(s.done, onCheckedChange = null)
        Text("${s.number}. ${s.text}", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
    }
}

@Composable
private fun CompareCard(c: CompareNumbers) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("compare-card"),
        shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Figure("Entries (income and expenses)", "${c.entryCount}", "compare-count")
            Figure("Total added", formatInr(c.addedPaise), "compare-added")
            Figure("Total spent", formatInr(c.spentPaise), "compare-spent")
            Figure("Balance, all wallets", formatInr(c.balancePaise), "compare-balance")
            Text(
                "Transfers and balance adjustments are not in added or spent.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Figure(label: String, value: String, tag: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).testTag(tag).semantics(mergeDescendants = true) { contentDescription = "$label, $value" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text, Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground,
    )
}
