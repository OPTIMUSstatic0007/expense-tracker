package com.aditya.houseledger.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.platform.LocalHaptics
import com.aditya.houseledger.ui.components.EmptyState
import com.aditya.houseledger.ui.components.MemberAvatar
import com.aditya.houseledger.ui.components.MoneyText
import com.aditya.houseledger.ui.components.MoneyTone
import com.aditya.houseledger.ui.components.entrySharedBounds

/** The pushed entry detail: [EntryDetailScreen] fed by a [EntryDetailViewModel]. */
@Composable
fun EntryDetailRoute(vm: EntryDetailViewModel, onEdit: (String) -> Unit, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    EntryDetailScreen(ui, onEdit = onEdit, onUseVersion = vm::useVersion, modifier = modifier)
}

/**
 * One entry in full, with who added and last edited it, and its history. Stateless: everything comes from [ui].
 * [onEdit] opens the edit sheet; [onUseVersion] writes an older version back as a normal edit.
 */
@Composable
fun EntryDetailScreen(
    ui: EntryDetailUi,
    onEdit: (String) -> Unit,
    onUseVersion: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entry = ui.entry
    when {
        ui.loading && entry == null -> Spacer(modifier.fillMaxSize())
        entry == null -> EmptyState(
            "Entry not found", if (ui.error != null) ui.error else "It may have been removed from this account.", modifier,
        )
        else -> {
            val haptics = LocalHaptics.current
            Column(
                modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(Modifier.fillMaxWidth().entrySharedBounds(entry.id).testTag("detail-header"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(kindLabel(entry.kind), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(ui.title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
                    val amount = Modifier.testTag("detail-amount")
                    val big = MaterialTheme.typography.headlineMedium
                    when (entry.kind) {
                        EntryKind.EXPENSE -> MoneyText(-entry.amountPaise, amount, MoneyTone.Expense, style = big)
                        EntryKind.INCOME -> MoneyText(entry.amountPaise, amount, MoneyTone.Income, showPlus = true, style = big)
                        EntryKind.TRANSFER -> MoneyText(entry.amountPaise, amount, style = big)
                        EntryKind.ADJUSTMENT -> MoneyText(entry.amountPaise, amount, showPlus = true, style = big)
                    }
                }

                ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("detail-error")) }

                if (ui.canEdit) {
                    OutlinedButton(onClick = { onEdit(entry.id) }, Modifier.heightIn(min = 48.dp).testTag("detail-edit")) { Text("Edit") }
                }

                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (entry.kind != EntryKind.TRANSFER && entry.kind != EntryKind.ADJUSTMENT) Field("Category", ui.categoryName)
                    if (entry.kind == EntryKind.TRANSFER) {
                        Field("From wallet", ui.walletName)
                        Field("To wallet", ui.toWalletName)
                    } else {
                        Field("Wallet", ui.walletName)
                    }
                    Field("Payee", entry.payee)
                    Field("Note", entry.note)
                    Field("Date", ui.dateLabel)
                    Field("Tags", ui.tagNames.joinToString(", "))
                }

                Row(
                    Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "Added by ${ui.creatorName}. ${ui.editedLabel}" },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MemberAvatar(ui.creatorName, ui.creatorColour, size = 40.dp)
                    Column {
                        Text(ui.creatorName, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                        Text(ui.editedLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("detail-edited"))
                    }
                }

                Text(
                    "History", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.semantics { heading() },
                )
                if (ui.history.isEmpty()) {
                    Text("No earlier versions.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ui.history.forEach { item ->
                    HistoryRow(item, busy = ui.busy) {
                        haptics.confirm()
                        onUseVersion(item.historyId)
                    }
                }
                Spacer(Modifier.size(16.dp))
            }
        }
    }
}

/** A labelled value; hidden when there is nothing to show. */
@Composable
private fun Field(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
    }
}

@Composable
private fun HistoryRow(item: HistoryItem, busy: Boolean, onUse: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(16.dp).testTag("history-${item.historyId}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(reasonLabel(item.reason), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(item.whenLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (item.snapshot == null) {
            Text("This older copy can't be read.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item.changes.forEach { c ->
            Text("${c.label}: ${c.from} to ${c.to}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (item.canUse) {
            Button(onClick = onUse, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp).testTag("use-version-${item.historyId}")) {
                Text("Use this version")
            }
        }
    }
}

private fun reasonLabel(reason: HistoryReason): String = when (reason) {
    HistoryReason.EDIT -> "Edited"
    HistoryReason.DELETE -> "Deleted"
    HistoryReason.UNDELETE -> "Brought back"
    HistoryReason.REMOTE_OVERWRITE -> "Replaced by a change from another phone"
    HistoryReason.RESTORE -> "Changed by a restore"
    HistoryReason.LEGACY_IMPORT -> "Replaced by the old app's import"
    HistoryReason.IMPORT_CLASH -> "Import clash"
}
