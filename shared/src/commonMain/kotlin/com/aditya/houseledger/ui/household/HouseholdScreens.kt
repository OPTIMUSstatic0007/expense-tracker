@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.aditya.houseledger.ui.household

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.data.entities.MemberEntity
import com.aditya.houseledger.household.MAX_HOUSEHOLD_NAME
import com.aditya.houseledger.platform.LocalTextSharer
import com.aditya.houseledger.sync.Invite
import com.aditya.houseledger.ui.APP_NAME
import com.aditya.houseledger.ui.components.ConfirmDialog
import com.aditya.houseledger.ui.components.MemberAvatar
import com.aditya.houseledger.ui.manage.ManageError
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

internal fun inviteEnds(ms: Long, zone: TimeZone = TimeZone.currentSystemDefault()): String {
    val t = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone)
    val hour = (t.hour % 12).let { if (it == 0) 12 else it }
    return "${t.dayOfMonth} ${MONTHS[t.monthNumber - 1]}, $hour:${t.minute.toString().padStart(2, '0')} ${if (t.hour < 12) "am" else "pm"}"
}

internal fun inviteText(code: String) = "Join my $APP_NAME household with code $code (valid for 48 hours)"

@Composable
fun HouseholdRoute(vm: HouseholdViewModel, onJoin: () -> Unit, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    var renaming by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!ui.loaded) return@Column
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                ui.name, Modifier.weight(1f).semantics { heading() }.testTag("household-name"),
                style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground,
            )
            if (ui.isOwner) TextButton({ renaming = true }, Modifier.heightIn(min = 48.dp).testTag("household-rename")) { Text("Rename") }
        }
        ui.error?.let { ManageError(it, "household-error") }
        ui.members.forEach { m -> MemberRow(m, m.uid == ui.myUid, canRemove = ui.isOwner && m.uid != ui.myUid && !ui.busy) { removing = m.uid } }
        if (ui.isOwner) {
            Text(
                "Everyone in the household sees and adds the same entries.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(vm::invite, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("household-invite"), enabled = !ui.busy) { Text("Invite someone") }
        }
        OutlinedButton(onJoin, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("household-join")) { Text("Join another household") }
    }

    ui.invite?.let { InviteDialog(it, vm::closeInvite) }
    if (renaming) RenameDialog(ui.name, onSave = { name -> vm.rename(name).also { if (it == null) renaming = false } }, onDismiss = { renaming = false })
    ui.members.firstOrNull { it.uid == removing }?.let { m ->
        ConfirmDialog(
            title = "Remove ${m.displayName}?",
            body = "They won't see new entries or add any. What they added so far stays here, and they keep a copy on their phone.",
            confirmLabel = "Remove",
            onConfirm = { vm.remove(m.uid); removing = null },
            onDismiss = { removing = null },
        )
    }
}

@Composable
private fun MemberRow(m: MemberEntity, me: Boolean, canRemove: Boolean, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("member-${m.displayName}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MemberAvatar(m.displayName, m.colour)
        Column(Modifier.weight(1f)) {
            Text(if (me) "${m.displayName} (you)" else m.displayName, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
            Text(if (m.role == MemberRole.OWNER) "Owner" else "Member", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (canRemove) {
            TextButton(onRemove, Modifier.heightIn(min = 48.dp).testTag("remove-${m.displayName}").semantics { contentDescription = "Remove ${m.displayName}" }) { Text("Remove") }
        }
    }
}

@Composable
private fun InviteDialog(invite: Invite, onClose: () -> Unit) {
    val sharer = LocalTextSharer.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Invite code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectionContainer {
                    Text(
                        invite.code, Modifier.testTag("invite-code").semantics { contentDescription = invite.code.toList().joinToString(" ") },
                        style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold, letterSpacing = 4.sp,
                    )
                }
                Text("It works until ${inviteEnds(invite.expiresAt)}.")
                Text("They open $APP_NAME, sign in, and go to More, Household, Join another household. Only give it to people you trust with your entries.")
            }
        },
        confirmButton = {
            if (sharer != null) TextButton({ sharer.share(inviteText(invite.code)) }, Modifier.heightIn(min = 48.dp).testTag("invite-share")) { Text("Share") }
        },
        dismissButton = { TextButton(onClose, Modifier.heightIn(min = 48.dp).testTag("invite-close")) { Text("Close") } },
    )
}

@Composable
private fun RenameDialog(current: String, onSave: suspend (String) -> String?, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(current) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Household name") },
        text = {
            Column {
                OutlinedTextField(
                    name, { name = it.take(MAX_HOUSEHOLD_NAME); error = null }, label = { Text("Name") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("rename-field"),
                )
                error?.let { ManageError(it, "rename-error") }
            }
        },
        confirmButton = {
            TextButton({
                saving = true
                scope.launch { try { error = onSave(name) } finally { saving = false } }
            }, Modifier.heightIn(min = 48.dp).testTag("rename-save"), enabled = !saving) { Text("Save") }
        },
        dismissButton = {
            TextButton(onDismiss, Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("rename-cancel"), enabled = !saving) { Text("Cancel") }
        },
    )
}

@Composable
fun JoinRoute(vm: JoinViewModel, onBackUp: () -> Unit, onJoined: () -> Unit, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    LaunchedEffect(ui.joined) { if (ui.joined) onJoined() }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val preview = ui.preview
        OutlinedTextField(
            ui.typed, vm::type, label = { Text("Invite code") }, singleLine = true, enabled = !ui.busy,
            supportingText = { Text("6 letters and numbers, from the owner of the household") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (preview == null) vm.check() }),
            modifier = Modifier.fillMaxWidth().testTag("join-code"),
        )
        ui.error?.let { ManageError(it, "join-error") }
        if (preview == null) {
            Button(vm::check, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("join-check"), enabled = !ui.busy) { Text(if (ui.busy) "Checking" else "Continue") }
            return@Column
        }
        val name = preview.householdName
        Text(name, Modifier.testTag("join-name").semantics { heading() }, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
        Line("Owner: ${preview.ownerName}")
        if (preview.bringsData) {
            val count = when (preview.myLiveEntries) {
                0 -> "You have recurring entries or budgets"
                1 -> "You have 1 entry"
                else -> "You have ${preview.myLiveEntries} entries"
            }
            Line("$count. They will be added to $name, and everyone in it will see them.", "join-count")
            OutlinedButton(onBackUp, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("join-backup"), enabled = !ui.busy) { Text("Export a backup first") }
        } else {
            Line("Everyone in it will see the entries you add.")
        }
        Button(vm::join, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("join-confirm"), enabled = !ui.busy) {
            Text(if (ui.busy) "Joining" else if (preview.bringsData) "Merge them into $name" else "Join $name")
        }
        TextButton(vm::cancel, Modifier.heightIn(min = 48.dp).testTag("join-cancel"), enabled = !ui.busy) { Text("Cancel") }
    }
}

/** Shown instead of the app once the cloud says the user was removed. */
@Composable
fun RemovedFromHouseholdScreen(vm: RemovedViewModel, onBackUp: () -> Unit, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp).testTag("removed-screen"),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(
            "You're no longer a member of ${ui.householdName.ifEmpty { "this household" }}.", Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground,
        )
        Line("Your entries are still on this phone.")
        ui.error?.let { ManageError(it, "removed-error") }
        Button(vm::startOwn, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("removed-start-own"), enabled = !ui.busy) {
            Text(if (ui.busy) "Setting it up" else "Start my own household")
        }
        OutlinedButton(onBackUp, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("removed-backup"), enabled = !ui.busy) { Text("Export a backup") }
    }
}

@Composable
private fun Line(text: String, tag: String = "") {
    Text(text, Modifier.testTag(tag), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
