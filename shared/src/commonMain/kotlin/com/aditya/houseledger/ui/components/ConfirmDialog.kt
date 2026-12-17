package com.aditya.houseledger.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** A question with a confirm and a cancel button; [onDismiss] runs for cancel, Back and a tap outside. */
@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    cancelLabel: String = "Cancel",
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm, Modifier.heightIn(min = 48.dp).testTag("confirm-yes")) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, Modifier.heightIn(min = 48.dp).testTag("confirm-no")) { Text(cancelLabel) }
        },
    )
}

/** One choice of a [ChoiceDialog]: [key] comes back through the callback, [label] is what the user reads. */
data class Choice(val key: String, val label: String)

/** Picks one of [choices] (for example a wallet). Each row is a 48 dp button tagged `choice-<key>`. */
@Composable
fun ChoiceDialog(title: String, choices: List<Choice>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                choices.forEach { c ->
                    TextButton(onClick = { onPick(c.key) }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("choice-${c.key}")) { Text(c.label) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss, Modifier.heightIn(min = 48.dp)) { Text("Cancel") } },
    )
}
