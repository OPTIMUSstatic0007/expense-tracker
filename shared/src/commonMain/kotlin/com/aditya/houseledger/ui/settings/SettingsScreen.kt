package com.aditya.houseledger.ui.settings

import com.aditya.houseledger.lock.LockTimeout
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.RemovalCheck
import com.aditya.houseledger.ui.APP_NAME
import com.aditya.houseledger.ui.components.ConfirmDialog

@Composable
fun SettingsRoute(vm: SettingsViewModel, onBackUp: () -> Unit, onDataHealth: () -> Unit, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    SettingsScreen(
        ui, vm::setTheme, vm::setLock, vm::setLockTimeout, vm::signOut, vm::askRemoval, vm::setTyped, vm::remove, vm::dismissRemoval,
        onBackUp = { vm.dismissRemoval(); onBackUp() },
        onDataHealth = { vm.dismissRemoval(); onDataHealth() },
        modifier = modifier,
    )
}

@Composable
fun SettingsScreen(
    ui: SettingsUi,
    onTheme: (ThemeMode) -> Unit,
    onLock: (Boolean) -> Unit,
    onLockTimeout: (LockTimeout) -> Unit,
    onSignOut: () -> Unit,
    onAskRemoval: () -> Unit,
    onTyped: (String) -> Unit,
    onRemove: () -> Unit,
    onDismissRemoval: () -> Unit,
    onBackUp: () -> Unit,
    onDataHealth: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var askSignOut by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp).testTag("settings"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Heading("Theme")
        Column(Modifier.selectableGroup()) {
            ThemeRow("Same as the phone", ThemeMode.SYSTEM, ui.theme, onTheme)
            ThemeRow("Light", ThemeMode.LIGHT, ui.theme, onTheme)
            ThemeRow("Dark", ThemeMode.DARK, ui.theme, onTheme)
        }

        Heading("App lock")
        if (ui.canLock || ui.lockEnabled) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(ui.lockEnabled, enabled = !ui.busy, role = Role.Switch, onValueChange = onLock).testTag("app-lock"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Ask for your fingerprint or screen lock", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                Switch(ui.lockEnabled, onCheckedChange = null)
            }
            if (ui.lockEnabled) {
                Column(Modifier.selectableGroup()) {
                    LockTimeout.entries.forEach { t ->
                        ChoiceRow(t.label, t == ui.lockTimeout, "lock-${t.name.lowercase()}") { onLockTimeout(t) }
                    }
                }
                Line("The widget on your home screen hides the balance while this is on.")
            }
        } else {
            Line("Set a screen lock on your phone first to use the app lock.", "app-lock-unavailable")
        }

        Heading("Account")
        Line(listOfNotNull(ui.accountName, ui.accountEmail).distinct().joinToString("\n"))
        Action("Sign out", !ui.busy, "sign-out") { askSignOut = true }
        Action("Remove this account's data from this phone", !ui.busy, "remove-data", onAskRemoval)
        when (val r = ui.removal) {
            is RemovalCheck.BlockedDirty -> {
                Line("${r.dirtyRows} ${if (r.dirtyRows == 1) "change hasn't" else "changes haven't"} uploaded yet. Sync first.", "remove-blocked")
                Action("Open Data health", !ui.busy, "remove-open-health", onDataHealth)
            }
            is RemovalCheck.NeedsRecentBackup -> {
                Line("Make an off-phone backup first. It has to be less than a day old.", "remove-needs-backup")
                Action("Back up now", !ui.busy, "remove-open-backup", onBackUp)
            }
            RemovalCheck.Ready, null -> Unit
        }
        ui.message?.let {
            Text(
                it, Modifier.testTag("settings-message").semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
            )
        }

        Heading("About")
        Line("$APP_NAME ${ui.version}", "settings-version")
    }

    if (askSignOut) {
        ConfirmDialog(
            title = "Sign out?",
            body = "Your data stays on this phone. Signing back in opens it again.",
            confirmLabel = "Sign out",
            onConfirm = { askSignOut = false; onSignOut() },
            onDismiss = { askSignOut = false },
        )
    }
    if (ui.removal == RemovalCheck.Ready) {
        AlertDialog(
            onDismissRequest = onDismissRemoval,
            title = { Text("Remove this account's data?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Your entries are deleted from this phone and you are signed out. They stay in the cloud and in your backup. The restore points on this phone are kept. The phone also forgets your recovery key, so check that you have it.")
                    OutlinedTextField(
                        ui.typed, onTyped, label = { Text("Type $REMOVE_WORD to confirm") }, singleLine = true, enabled = !ui.busy,
                        modifier = Modifier.fillMaxWidth().testTag("remove-word"),
                    )
                }
            },
            confirmButton = {
                TextButton(onRemove, Modifier.heightIn(min = 48.dp).testTag("remove-confirm"), enabled = ui.canRemove && !ui.busy) { Text("Remove") }
            },
            dismissButton = { TextButton(onDismissRemoval, Modifier.heightIn(min = 48.dp).testTag("remove-cancel"), enabled = !ui.busy) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Heading(text: String) = Text(
    text, Modifier.padding(top = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground,
)

@Composable
private fun Line(text: String, tag: String = "") =
    Text(text, Modifier.testTag(tag), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)

@Composable
private fun Action(label: String, enabled: Boolean, tag: String, onClick: () -> Unit) =
    OutlinedButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag), enabled = enabled) { Text(label) }

@Composable
private fun ThemeRow(label: String, mode: ThemeMode, selected: ThemeMode, onTheme: (ThemeMode) -> Unit) =
    ChoiceRow(label, mode == selected, "theme-${mode.name.lowercase()}") { onTheme(mode) }

@Composable
private fun ChoiceRow(label: String, selected: Boolean, tag: String, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onPick).testTag(tag),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
    }
}
