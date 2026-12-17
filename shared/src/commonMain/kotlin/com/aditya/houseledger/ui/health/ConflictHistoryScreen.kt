package com.aditya.houseledger.ui.health

import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.ui.components.EmptyState

@Composable
fun ConflictHistoryRoute(vm: ConflictHistoryViewModel, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    ConflictHistoryScreen(ui, vm::useVersion, modifier)
}

/** Versions of entries that lost a conflict, each with what taking it back would change and a "Use this version" button. */
@Composable
fun ConflictHistoryScreen(ui: ConflictHistoryUi, onUse: (Long) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize()) {
        ui.error?.let { Text(it, Modifier.padding(20.dp).testTag("conflict-error"), color = MaterialTheme.colorScheme.error) }
        ui.message?.let { Text(it, Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("conflict-message"), color = MaterialTheme.colorScheme.onBackground) }
        when {
            ui.loading -> Unit
            ui.rows.isEmpty() -> EmptyState("Nothing lost a conflict", "When an edit from another phone replaces yours, or a re-import meets a newer edit, the older version is kept here.")
            else -> LazyColumn(Modifier.fillMaxSize().testTag("conflict-list")) {
                items(ui.rows, key = { it.historyId }) { r ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp).testTag("conflict-${r.historyId}")) {
                        Text(r.title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                        Text("${r.reasonLabel}. ${r.whenLabel}.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        r.changes.forEach {
                            Text("${it.label}: ${it.from} to ${it.to}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
                        }
                        r.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        OutlinedButton(
                            onClick = { onUse(r.historyId) }, enabled = r.canUse && !ui.busy,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("use-${r.historyId}")
                                .semantics { contentDescription = "Use this version of ${r.title}" },
                        ) { Text("Use this version") }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}
