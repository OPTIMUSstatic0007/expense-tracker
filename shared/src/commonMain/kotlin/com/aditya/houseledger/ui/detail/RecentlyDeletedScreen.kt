package com.aditya.houseledger.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.platform.LocalHaptics
import com.aditya.houseledger.ui.components.EmptyState
import com.aditya.houseledger.ui.components.MoneyText

/** Recently deleted: [RecentlyDeletedScreen] fed by a [RecentlyDeletedViewModel]. */
@Composable
fun RecentlyDeletedRoute(vm: RecentlyDeletedViewModel, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    RecentlyDeletedScreen(ui, onRestore = vm::restore, modifier = modifier)
}

/** Entries deleted in the last 30 days, newest first, each with a Restore button. Stateless. */
@Composable
fun RecentlyDeletedScreen(ui: RecentlyDeletedUi, onRestore: (String) -> Unit, modifier: Modifier = Modifier) {
    val haptics = LocalHaptics.current
    Column(modifier.fillMaxSize()) {
        ui.error?.let {
            Text(
                it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("deleted-error"),
            )
        }
        when {
            ui.loading -> Spacer(Modifier.fillMaxSize())
            ui.rows.isEmpty() -> EmptyState("Nothing deleted lately", "Entries you delete stay here for 30 days, so you can bring them back.")
            else -> LazyColumn(Modifier.fillMaxSize().testTag("deleted-list")) {
                items(ui.rows, key = { it.entry.id }) { row ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 8.dp).testTag("deleted-${row.entry.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                            Text(row.title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (row.subtitle.isNotBlank()) {
                                Text(row.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(row.deletedLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        MoneyText(row.entry.amountPaise)
                        OutlinedButton(
                            onClick = { haptics.confirm(); onRestore(row.entry.id) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("restore-${row.entry.id}")
                                .semantics { contentDescription = "Restore ${row.title}" },
                        ) { Text("Restore") }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}
