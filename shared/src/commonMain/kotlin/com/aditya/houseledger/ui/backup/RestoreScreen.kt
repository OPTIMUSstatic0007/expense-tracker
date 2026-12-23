package com.aditya.houseledger.ui.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.backup.restore.RestoreMode
import com.aditya.houseledger.backup.restore.RestorePreview
import com.aditya.houseledger.backup.restore.RestoreResult
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.ui.components.ConfirmDialog

@Composable
fun RestoreRoute(vm: RestoreViewModel, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    RestoreScreen(ui, vm::pickFile, vm::setSecret, vm::openFile, vm::setMode, vm::restore, modifier)
}

@Composable
fun RestoreScreen(
    ui: RestoreUi,
    onPick: () -> Unit,
    onSecret: (String) -> Unit,
    onOpen: () -> Unit,
    onMode: (RestoreMode) -> Unit,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp).testTag("restore"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (ui.sourceName.isNotEmpty() && ui.stage != RestoreStage.DONE) Body(ui.sourceName)
        when (ui.stage) {
            RestoreStage.LOADING -> Unit
            RestoreStage.PICK_FILE -> {
                Body("Pick a backup file. You will see what is in it before anything changes.")
                Primary("Choose a backup file", !ui.busy, "restore-pick", onPick)
            }
            RestoreStage.SECRET -> {
                SecretField(ui.secret, onSecret, "Password or recovery key", null, "restore-secret", enabled = !ui.busy)
                Primary("Open", !ui.busy, "restore-open", onOpen)
                Quiet("Choose another file", !ui.busy, "restore-pick", onPick)
            }
            RestoreStage.PREVIEW -> ui.preview?.let { p ->
                Facts(p)
                Column(Modifier.selectableGroup()) {
                    ModeRow(
                        "Merge", "Adds what is missing here and takes the backup's copy where it is newer. Nothing is removed.",
                        ui.previews[RestoreMode.MERGE], ui.mode == RestoreMode.MERGE, "restore-mode-merge",
                    ) { onMode(RestoreMode.MERGE) }
                    ModeRow(
                        "Replace", "Does the same, brings back everything in the backup, and moves entries that aren't in it to Recently deleted.",
                        ui.previews[RestoreMode.REPLACE], ui.mode == RestoreMode.REPLACE, "restore-mode-replace",
                    ) { onMode(RestoreMode.REPLACE) }
                }
                Primary("Restore", !ui.busy, "restore-apply") { if (ui.mode == RestoreMode.REPLACE) confirming = true else onRestore() }
            }
            RestoreStage.DONE -> ui.result?.let { Result(it) }
        }
        if (ui.busy) Body("Working…")
        ui.error?.let { Notice(it, "restore-error") }
    }
    if (confirming) {
        ConfirmDialog(
            title = "Replace with this backup?",
            body = "Entries that aren't in the backup move to Recently deleted. A safety copy is taken first.",
            confirmLabel = "Replace",
            onConfirm = { confirming = false; onRestore() },
            onDismiss = { confirming = false },
        )
    }
}

@Composable
private fun Facts(p: RestorePreview) {
    val dates = if (p.firstDate != null) "${p.firstDate} to ${p.lastDate}" else "No dates"
    Column(Modifier.testTag("restore-preview"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(plural(p.entryCount, "entry", "entries"), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
        Body(dates)
        Body("Balance ${formatInr(p.totalBalancePaise)}")
    }
}

@Composable
private fun ModeRow(title: String, what: String, preview: RestorePreview?, selected: Boolean, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
            Text(what, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val n = preview?.entriesToRevive ?: 0
            if (n > 0) Text("${plural(n, "deleted entry", "deleted entries")} will come back", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onBackground)
        }
    }
}

@Composable
private fun Result(r: RestoreResult) {
    Column(Modifier.testTag("restore-done"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Restored", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
        Body("${r.added} added")
        Body("${r.revived} brought back")
        Body("${r.replaced} replaced with the backup's copy")
        Body("${r.unchanged} left as they were")
        if (r.softDeleted > 0) Body("${r.softDeleted} moved to Recently deleted")
        if (!r.beforeRestorePointHealthy) Notice("The safety copy taken before this restore failed its check", "restore-unhealthy")
    }
}

private fun plural(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
