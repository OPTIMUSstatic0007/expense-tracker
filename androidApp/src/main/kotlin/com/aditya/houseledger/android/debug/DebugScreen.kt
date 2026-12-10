package com.aditya.houseledger.android.debug

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.data.entities.SyncFailureEntity
import com.aditya.houseledger.legacy.ImportReport
import com.aditya.houseledger.sync.SyncStatus

/** Dot colour: SYNCED green, PENDING amber (rows waiting to be sent), FAILED red (any sync_failures row), no session grey. */
fun statusColor(status: SyncStatus?): Color = when (status) {
    SyncStatus.SYNCED -> Color(0xFF2E7D32)
    SyncStatus.PENDING -> Color(0xFFF9A825)
    SyncStatus.FAILED -> Color(0xFFC62828)
    null -> Color(0xFF9E9E9E)
}

/** The one temporary screen of Plan 2: sign in, import, watch sync. Plan 3 replaces it. */
@Composable
fun DebugScreen(state: DebugUiState, actions: DebugActions) {
    Column(
        Modifier.statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("HouseLedger debug", style = MaterialTheme.typography.headlineSmall)
        if (state.busy) Text("Working...", color = MaterialTheme.colorScheme.primary)
        state.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

        val account = state.account
        if (account == null) {
            Text("Signed out")
            Button(onClick = actions.signIn) { Text("Sign in with Google") }
        } else {
            Text("Account: ${account.displayName}" + (account.email?.let { " ($it)" } ?: ""))
            Text("uid: ${account.uid}", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = actions.signOut) { Text("Sign out") }
        }

        HorizontalDivider()
        Text("Household: ${state.householdName ?: "none yet"}")
        Text("id: ${state.householdId ?: "-"}", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.size(14.dp).clip(CircleShape).background(statusColor(state.status)))
            Spacer(Modifier.size(8.dp))
            Text("Sync: ${state.status?.name ?: "no session"}")
        }
        Text("Entries on phone: ${state.phoneCount ?: "-"}   in cloud: ${state.cloudCount}")
        Text("Last sync: ${state.lastSyncAt?.let { formatTime(it) } ?: "never"}")
        state.startError?.let { Text("Start error: $it", color = MaterialTheme.colorScheme.error) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = actions.syncNow, enabled = state.sessionOpen && !state.busy) { Text("Sync now") }
            OutlinedButton(onClick = actions.retrySetup, enabled = account != null && !state.busy) { Text("Retry setup") }
        }
        OutlinedButton(onClick = actions.addTestEntry, enabled = state.sessionOpen && !state.busy) { Text("DEBUG: Add test entry") }

        HorizontalDivider()
        Text("Failures (${state.failures.size})", style = MaterialTheme.typography.titleMedium)
        state.failures.forEach { FailureRow(it, onRetry = { actions.retryFailure(it) }, enabled = !state.busy) }

        HorizontalDivider()
        Text("Old app import", style = MaterialTheme.typography.titleMedium)
        Button(onClick = actions.importOrReimport, enabled = state.sessionOpen && !state.busy) {
            Text(if (state.report == null) "Import from old app" else "Re-import")
        }
        state.report?.let { ReportView(it, state, actions) }
    }
}

@Composable
private fun FailureRow(f: SyncFailureEntity, onRetry: () -> Unit, enabled: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        Text("${f.tableName}/${f.rowId}  attempts ${f.attempts}", style = MaterialTheme.typography.bodyMedium)
        Text(f.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        Text("next try ${formatTime(f.nextAttemptAt)}", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = onRetry, enabled = enabled) { Text("Retry") }
    }
}

@Composable
private fun ReportView(r: ImportReport, state: DebugUiState, actions: DebugActions) {
    Text("created ${r.created}, updated ${r.updated}, unchanged ${r.unchanged}, tombstoned ${r.tombstoned}, rejected ${r.rejected}")
    Text("income defaulted to bank ${r.incomeDefaultedToBank}, expense defaulted to cash ${r.expenseDefaultedToCash}")
    Text("restore point before import: ${r.beforeImportPointId}", style = MaterialTheme.typography.bodySmall)
    Text("Clashes (${r.clashes.size})", style = MaterialTheme.typography.titleSmall)
    r.clashes.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    Text("Unmatched payment texts (${r.unmatchedPaymentTexts.size})", style = MaterialTheme.typography.titleSmall)
    r.unmatchedPaymentTexts.forEach { (text, count) ->
        var open by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("\"$text\" x$count", Modifier.weight(1f))
            OutlinedButton(onClick = { open = true }, enabled = state.wallets.isNotEmpty() && !state.busy) { Text("Wallet...") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                state.wallets.forEach { w ->
                    DropdownMenuItem(text = { Text(w.name) }, onClick = { open = false; actions.remap(text, w.id) })
                }
            }
        }
    }
}

private fun formatTime(ms: Long): String =
    DateFormat.format("dd MMM yyyy HH:mm:ss", ms).toString()

class DebugActions(
    val signIn: () -> Unit,
    val signOut: () -> Unit,
    val syncNow: () -> Unit,
    val retrySetup: () -> Unit,
    val addTestEntry: () -> Unit,
    val retryFailure: (SyncFailureEntity) -> Unit,
    val importOrReimport: () -> Unit,
    val remap: (text: String, walletId: String) -> Unit,
)
