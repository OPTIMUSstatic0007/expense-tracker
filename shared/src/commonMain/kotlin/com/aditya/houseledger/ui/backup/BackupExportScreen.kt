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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.ui.APP_NAME

@Composable
fun BackupExportRoute(vm: BackupExportViewModel, onRestore: () -> Unit, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    BackupExportScreen(ui, vm::setPassword, vm::setConfirm, vm::submit, vm::recoveryKeyStored, vm::changePassword, onRestore, modifier,
        onWeekly = vm::setWeekly, onWeeklyPassword = vm::setWeeklyPassword, onWeeklyConfirm = vm::confirmWeekly, onWeeklyCancel = vm::cancelWeeklySetup)
}

@Composable
fun BackupExportScreen(
    ui: BackupExportUi,
    onPassword: (String) -> Unit,
    onConfirm: (String) -> Unit,
    onSubmit: () -> Unit,
    onKeyStored: () -> Unit,
    onChangePassword: () -> Unit,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
    onWeekly: (Boolean) -> Unit = {},
    onWeeklyPassword: (String) -> Unit = {},
    onWeeklyConfirm: () -> Unit = {},
    onWeeklyCancel: () -> Unit = {},
) {
    Column(
        modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp).testTag("backup-export"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (ui.stage) {
            ExportStage.LOADING -> Unit
            ExportStage.SETUP -> {
                Body("Everything in $APP_NAME goes into one encrypted file. Save it somewhere off this phone, like Google Drive or a pendrive.")
                Body("Choose a password for your backups. Older backups keep the password they were made with.")
                SecretField(ui.password, onPassword, "Password", ui.passwordError, "backup-password", enabled = !ui.busy)
                SecretField(ui.confirm, onConfirm, "Type it again", ui.confirmError, "backup-confirm", enabled = !ui.busy)
                Primary("Continue", !ui.busy, "backup-submit", onSubmit)
            }
            ExportStage.PASSWORD -> {
                Body("Last backup saved off this phone: ${ui.lastBackupLabel}")
                SecretField(ui.password, onPassword, "Backup password", ui.passwordError, "backup-password", enabled = !ui.busy)
                Primary("Save a backup", !ui.busy, "backup-submit", onSubmit)
                Quiet("Set a new password", !ui.busy, "backup-change-password", onChangePassword)
            }
            ExportStage.RECOVERY_KEY -> {
                Text("Your recovery key", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
                if (ui.replacesOldKey) Body("This phone no longer has your earlier key, so this is a new one. Older backups still open with the old key.")
                SelectionContainer {
                    Text(
                        ui.recoveryKey.orEmpty(), Modifier.fillMaxWidth().testTag("recovery-key"),
                        style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Body("It opens your backups if you forget the password. Write it down or save it off this phone, next to the signing keystore. It is shown only this once.")
                Primary("I've stored it with the signing keystore", !ui.busy, "recovery-key-stored", onKeyStored)
            }
            ExportStage.DONE -> {
                Text("Backup saved", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.testTag("backup-done"))
                Body(ui.savedAs.orEmpty())
            }
        }
        if (ui.stage == ExportStage.PASSWORD || ui.stage == ExportStage.DONE) Weekly(ui, onWeekly, onWeeklyPassword, onWeeklyConfirm, onWeeklyCancel)
        if (ui.busy && ui.stage != ExportStage.LOADING) Body("Working…")
        ui.message?.let { Notice(it, "backup-message") }
        if (ui.stage != ExportStage.RECOVERY_KEY && ui.stage != ExportStage.LOADING) Quiet("Restore from a backup", !ui.busy, "backup-open-restore", onRestore)
    }
}

@Composable
private fun Weekly(ui: BackupExportUi, onWeekly: (Boolean) -> Unit, onPassword: (String) -> Unit, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val setup = ui.weeklySetup
    val on = ui.weeklyFolder != null || setup != null
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, enabled = !ui.busy, role = Role.Switch, onValueChange = { if (setup != null) onCancel() else onWeekly(it) }).testTag("weekly-switch"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("Automatic weekly backup", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
            Text(
                ui.weeklyFolder?.let { "Saved in $it. Old files are never deleted." } ?: "Saves a new file in a folder you choose",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(on, onCheckedChange = null, enabled = !ui.busy)
    }
    if (on) Body("A folder on this phone is lost if the phone is. Pick one that copies itself elsewhere, or a memory card, and copy a file off the phone now and then.")
    ui.weeklyError?.let { Notice(it, "weekly-error") }
    if (setup != null) {
        Body("Folder: ${setup.folder.displayName}")
        SecretField(setup.password, onPassword, "Your backup password", setup.error, "weekly-password", enabled = !ui.busy)
        Primary("Turn on", !ui.busy && setup.password.isNotEmpty(), "weekly-confirm", onConfirm)
        Quiet("Cancel", !ui.busy, "weekly-cancel", onCancel)
    }
}

@Composable
internal fun SecretField(value: String, onValue: (String) -> Unit, label: String, error: String?, tag: String, enabled: Boolean) {
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(
        value, onValue, label = { Text(label) }, singleLine = true, enabled = enabled, isError = error != null,
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        supportingText = error?.let { e -> { Text(e, Modifier.testTag("$tag-error")) } },
        trailingIcon = { TextButton({ shown = !shown }, Modifier.heightIn(min = 48.dp)) { Text(if (shown) "Hide" else "Show") } },
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

@Composable
internal fun Body(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)

/** A result or a problem; announced by TalkBack when it appears. */
@Composable
internal fun Notice(text: String, tag: String) = Text(
    text, Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite },
    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
)

@Composable
internal fun Primary(label: String, enabled: Boolean, tag: String, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag), enabled = enabled) { Text(label) }

@Composable
internal fun Quiet(label: String, enabled: Boolean, tag: String, onClick: () -> Unit) =
    TextButton(onClick, Modifier.heightIn(min = 48.dp).testTag(tag), enabled = enabled) { Text(label) }
