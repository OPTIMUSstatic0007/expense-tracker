package com.aditya.houseledger.ui.manage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.data.entities.WalletEntity
import com.aditya.houseledger.manage.MAX_WALLET_NAME
import com.aditya.houseledger.manage.WalletDraft
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.ui.switching.TypedAmount
import com.aditya.houseledger.ui.switching.parseTypedAmount
import kotlinx.coroutines.launch

/** Editor value for "a new wallet", next to the ids of existing ones. */
private const val NEW = ""

internal fun walletKindLabel(kind: WalletKind) = when (kind) {
    WalletKind.CASH -> "Cash"
    WalletKind.BANK -> "Bank account"
    WalletKind.UPI -> "UPI"
    WalletKind.CARD -> "Card"
    WalletKind.OTHER -> "Something else"
}

/** The wallets with their balances: add one, tap one to change it, hide the ones that aren't used, change the order. */
@Composable
fun WalletsRoute(vm: WalletsViewModel, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var ordering by rememberSaveable { mutableStateOf(false) }

    LazyColumn(modifier.fillMaxSize().testTag("wallets"), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
        item("add") {
            Column {
                Button({ editing = NEW }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("wallet-add")) { Text("Add a wallet") }
                if (ui.shown.size > 1) {
                    TextButton({ ordering = !ordering }, Modifier.heightIn(min = 48.dp).testTag("wallet-order")) { Text(if (ordering) "Done" else "Change order") }
                }
            }
        }
        ui.error?.let { message -> item("error") { ManageError(message, "wallets-error") } }
        itemsIndexed(ui.shown, key = { _, w -> w.id }) { i, w ->
            WalletRow(w, ui.balances[w.id], { editing = w.id }) {
                if (ordering) MoveButtons(w.name, i == 0, i == ui.shown.lastIndex) { up -> vm.move(w.id, up) }
                else HideButton("Hide", w.name) { vm.setHidden(w.id, true) }
            }
        }
        if (ui.hidden.isNotEmpty()) {
            item("hidden") {
                Column(Modifier.padding(top = 16.dp)) {
                    Text("Hidden", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
                    Text(
                        "Not offered for new entries. Their money still counts in your total balance.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(ui.hidden, key = { it.id }) { w ->
                WalletRow(w, ui.balances[w.id], { editing = w.id }) { HideButton("Show", w.name) { vm.setHidden(w.id, false) } }
            }
        }
    }

    val id = editing
    val target = (ui.shown + ui.hidden).firstOrNull { it.id == id }
    if (id == NEW || target != null) {
        WalletEditorDialog(target, onSave = { draft -> vm.save(target?.id, draft).also { if (it == null) editing = null } }, onDismiss = { editing = null })
    }
}

@Composable
private fun HideButton(action: String, name: String, onClick: () -> Unit) {
    TextButton(
        onClick, Modifier.heightIn(min = 48.dp).testTag("wallet-${action.lowercase()}-$name").semantics { contentDescription = "$action $name" },
    ) { Text(action) }
}

@Composable
private fun WalletRow(w: WalletEntity, balance: Long?, onEdit: () -> Unit, actions: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f).heightIn(min = 56.dp).clickable(onClickLabel = "Change", role = Role.Button, onClick = onEdit)
                .padding(vertical = 6.dp).testTag("wallet-row-${w.name}"),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(w.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
            Text(
                listOfNotNull(walletKindLabel(w.kind), balance?.let(::formatInr)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        actions()
    }
}

/** The form for a new wallet ([target] null) or for changing one. [onSave] returns null when it worked, or the sentence to show. */
@Composable
private fun WalletEditorDialog(target: WalletEntity?, onSave: suspend (WalletDraft) -> String?, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(target?.name.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf((target?.kind ?: WalletKind.BANK).name) }
    var opening by rememberSaveable { mutableStateOf(target?.openingBalancePaise?.takeIf { it != 0L }?.let { formatInr(it).replace("₹", "") }.orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun save() {
        val paise = when (val typed = parseTypedAmount(opening)) {
            TypedAmount.NotEntered -> 0L
            TypedAmount.Invalid -> { error = "Type the starting balance as a number, like 1500 or 1500.50."; return }
            is TypedAmount.Valid -> typed.paise
        }
        saving = true
        scope.launch {
            try {
                error = onSave(WalletDraft(name, WalletKind.valueOf(kind), paise))
            } finally {
                saving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (target == null) "New wallet" else "Change wallet") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    name, { name = it.take(MAX_WALLET_NAME); error = null }, label = { Text("Name") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("wallet-name"),
                )
                OutlinedTextField(
                    opening, { opening = it; error = null }, label = { Text("Starting balance (₹)") }, singleLine = true,
                    supportingText = { Text("What was in it before its first entry here") },
                    modifier = Modifier.fillMaxWidth().testTag("wallet-opening"),
                )
                if (target == null) {
                    Column(Modifier.selectableGroup()) {
                        WalletKind.entries.forEach { k ->
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(kind == k.name, role = Role.RadioButton) { kind = k.name }
                                    .testTag("wallet-kind-${k.name.lowercase()}"),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                RadioButton(kind == k.name, onClick = null)
                                Text(walletKindLabel(k), style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
                error?.let { ManageError(it, "wallet-error") }
            }
        },
        confirmButton = { TextButton(::save, Modifier.heightIn(min = 48.dp).testTag("wallet-save"), enabled = !saving) { Text("Save") } },
        dismissButton = {
            TextButton(onDismiss, Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("wallet-cancel"), enabled = !saving) { Text("Cancel") }
        },
    )
}
