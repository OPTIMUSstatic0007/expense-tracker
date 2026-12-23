package com.aditya.houseledger.ui.health

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.ui.theme.LocalHlColors
import com.aditya.houseledger.ui.theme.LocalMotion

/** Data health: [DataHealthScreen] fed by a [DataHealthViewModel], with the file actions bound by the host. */
@Composable
fun DataHealthRoute(
    vm: DataHealthViewModel,
    files: HealthFileActions,
    onOpenImportReport: () -> Unit,
    onOpenConflicts: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ui by vm.state.collectAsState()
    DataHealthScreen(
        ui, files,
        onSyncNow = vm::syncNow, onRetry = vm::retry, onDismiss = vm::dismiss, onCheckCloud = vm::refreshCloud,
        onReimport = vm::reimport, onCsvFrom = vm::setCsvFrom, onCsvTo = vm::setCsvTo, onExportCsv = vm::exportCsv,
        onOpenImportReport = onOpenImportReport, onOpenConflicts = onOpenConflicts, modifier = modifier,
    )
}

/** The whole screen, stateless. Buttons that need the file picker are disabled with their reason when [files] can't do them. */
@Composable
fun DataHealthScreen(
    ui: DataHealthUi,
    files: HealthFileActions,
    onSyncNow: () -> Unit,
    onRetry: (FailureRow) -> Unit,
    onDismiss: (FailureRow) -> Unit,
    onCheckCloud: () -> Unit,
    onReimport: () -> Unit,
    onCsvFrom: (String) -> Unit,
    onCsvTo: (String) -> Unit,
    onExportCsv: () -> Unit,
    onOpenImportReport: () -> Unit,
    onOpenConflicts: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (ui.loading && ui.error == null) {
        Column(modifier.fillMaxSize()) {}
        return
    }
    Column(modifier.fillMaxSize()) {
    // Pinned above the list, so the result of a button far down the page is always in view.
    ui.error?.let { Notice(it, "health-error", isError = true) }
    ui.message?.let { Notice(it, "health-message") }
    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("health-list"), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp)) {
        ui.verdict?.let { item { VerdictCard(it) } }

        item { SectionTitle("Entries") }
        item { Fact("On this phone", "${ui.phoneCount}", "health-phone-count") }
        item {
            when (val c = ui.cloud) {
                CloudCount.Loading -> Fact("In the cloud", "Checking…", "health-cloud-count")
                is CloudCount.Known -> Fact("In the cloud", "${c.count}", "health-cloud-count")
                CloudCount.Unreachable -> Column {
                    Fact("In the cloud", "Couldn't reach the cloud", "health-cloud-count")
                    TextButton(onCheckCloud, Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp).testTag("health-check-cloud")) { Text("Check again") }
                }
            }
        }
        item { Fact("Last synced", ui.lastSyncLabel, "health-last-sync") }
        item { Fact("Waiting to upload", "${ui.unsynced}", "health-unsynced") }
        item { Fact("Last backup saved off this phone", ui.lastBackupLabel, "health-last-backup") }
        item {
            ActionButton("Sync now", enabled = !ui.busy, reason = null, tag = "health-sync-now", onClick = onSyncNow)
        }

        if (ui.failures.isNotEmpty()) {
            item { SectionTitle("Changes that couldn't sync") }
            items(ui.failures, key = { "${it.tableName}/${it.rowId}" }) { f ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("failure-${f.tableName}-${f.rowId}")) {
                    Text(f.what, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                    Text(
                        if (f.download) "Couldn't be read from the cloud" else "Couldn't be uploaded",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(f.error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    Text(
                        "Tried ${f.attempts} ${if (f.attempts == 1) "time" else "times"}. ${f.nextTryLabel}.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onRetry(f) }, enabled = !ui.busy,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("retry-${f.tableName}-${f.rowId}")
                                .semantics { contentDescription = "Retry ${f.what}" },
                        ) { Text("Retry") }
                        if (!f.download) TextButton(
                            onClick = { onDismiss(f) }, enabled = !ui.busy,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("dismiss-${f.tableName}-${f.rowId}")
                                .semantics { contentDescription = "Dismiss ${f.what}" },
                        ) { Text("Dismiss") }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }

        item { SectionTitle("Backup") }
        item {
            ActionButton("Export backup", enabled = true, reason = files.unavailableReason(HealthFileAction.EXPORT_BACKUP), tag = "health-export-backup", onClick = files::exportBackup)
        }
        item {
            ActionButton("Restore from file", enabled = true, reason = files.unavailableReason(HealthFileAction.RESTORE_FROM_FILE), tag = "health-restore-file", onClick = files::restoreFromFile)
        }

        item { SectionTitle("Export entries as CSV") }
        item {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Leave a date empty to include everything on that side.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        ui.csvFrom, onCsvFrom, label = { Text("From (2026-04-01)") }, singleLine = true,
                        isError = ui.csvError != null, keyboardOptions = KeyboardOptions.Default,
                        modifier = Modifier.weight(1f).testTag("csv-from"),
                    )
                    OutlinedTextField(
                        ui.csvTo, onCsvTo, label = { Text("To (2026-04-30)") }, singleLine = true,
                        isError = ui.csvError != null, modifier = Modifier.weight(1f).testTag("csv-to"),
                    )
                }
                ui.csvError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("csv-error")) }
            }
        }
        item {
            ActionButton("Export CSV", enabled = !ui.busy, reason = files.unavailableReason(HealthFileAction.EXPORT_CSV), tag = "health-export-csv", onClick = onExportCsv)
        }

        item { SectionTitle("Restore points on this phone") }
        if (ui.points.isEmpty()) {
            item { Text("No restore points yet.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(ui.points, key = { "point-${it.id}" }) { p ->
            val reason = files.unavailableReason(HealthFileAction.RESTORE_POINT)
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("point-${p.id}")) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(p.label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                        Text(
                            if (p.healthy) p.whenLabel else "${p.whenLabel}. Failed its check, don't rely on it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (p.healthy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                    }
                    OutlinedButton(
                        onClick = { files.restorePoint(p.id) }, enabled = reason == null && p.healthy,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("restore-point-${p.id}")
                            .semantics { contentDescription = "Restore ${p.label}, ${p.whenLabel}" },
                    ) { Text("Restore") }
                }
                if (reason != null) Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        item { SectionTitle("Old app") }
        item {
            ui.lastImport?.let { r ->
                Text(
                    "Last import: ${r.created} new, ${r.updated} updated, ${r.unchanged} unchanged, ${r.rejected} not imported.",
                    Modifier.padding(horizontal = 20.dp, vertical = 4.dp).testTag("health-last-import"),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground,
                )
            } ?: Text(
                "Nothing has been imported from the old app yet.",
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp).testTag("health-last-import"),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item { ActionButton("Re-import from old app", enabled = !ui.busy, reason = null, tag = "health-reimport", onClick = onReimport) }
        if (ui.lastImport != null || ui.hasUnmatchedPayments) {
            item { LinkRow("Open the import report", "open-import-report", onOpenImportReport) }
        }
        item { LinkRow("Changes that lost a conflict (${ui.lostChanges})", "open-conflicts", onOpenConflicts) }
    }
    }
}

@Composable
private fun VerdictCard(v: HealthVerdict) {
    val colours = LocalHlColors.current
    // The words carry the verdict; the ring's colour only repeats it.
    val (colour, title) = when (v.level) {
        HealthLevel.SAFE -> colours.syncOk to "Your data is safe"
        HealthLevel.ATTENTION -> colours.syncPending to "Needs a look"
        HealthLevel.AT_RISK -> colours.syncFailed to "Your data is at risk"
    }
    val motion = LocalMotion.current
    // The ring breathes only while everything is fine, and holds still under reduced motion.
    val pulse = if (v.level == HealthLevel.SAFE && !motion.reduced) {
        val t = rememberInfiniteTransition(label = "ring")
        t.animateFloat(0.55f, 1f, infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "ring-alpha").value
    } else 1f
    Row(
        Modifier.fillMaxWidth().padding(20.dp).testTag("health-verdict").semantics(mergeDescendants = true) {
            contentDescription = (listOf(title) + v.reasons).joinToString(". ")
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.size(72.dp).testTag("health-ring"), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Canvas(Modifier.size(72.dp)) {
                val stroke = 8.dp.toPx()
                drawArc(
                    colour.copy(alpha = pulse), 0f, 360f, useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke), style = Stroke(stroke),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
            v.reasons.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text, Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground,
    )
}

@Composable
private fun Fact(label: String, value: String, tag: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 20.dp).testTag(tag).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
    }
}

@Composable
private fun Notice(text: String, tag: String, isError: Boolean = false) {
    Text(
        text, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag(tag),
        style = MaterialTheme.typography.bodyMedium, color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground,
    )
}

@Composable
private fun LinkRow(label: String, tag: String, onClick: () -> Unit) {
    TextButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp).testTag(tag)) {
        Text(label, Modifier.fillMaxWidth())
    }
}

/** A full-width button. A non-null [reason] disables it and says why underneath, so it never looks live and does nothing. */
@Composable
internal fun ActionButton(label: String, enabled: Boolean, reason: String?, tag: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        OutlinedButton(onClick, enabled = enabled && reason == null, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)) { Text(label) }
        if (reason != null) {
            Text(reason, Modifier.padding(top = 4.dp).testTag("$tag-reason"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
