package com.aditya.houseledger.ui.signin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.backup.points.RestorePoint
import com.aditya.houseledger.session.isSafeUid
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Shown when the account's database could not be opened. It lists the restore points kept for [uid] (read without
 * opening any database) and can export one. It never offers to start over with an empty ledger: the data on this
 * phone is left exactly as it is.
 */
@Composable
fun RecoveryScreen(
    uid: String,
    message: String,
    listRestorePoints: suspend (String) -> List<RestorePoint>,
    onExport: (RestorePoint) -> Unit,
    onTryAgain: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var points by remember { mutableStateOf<List<RestorePoint>?>(null) }
    LaunchedEffect(uid) {
        points = if (!isSafeUid(uid)) {
            emptyList()
        } else {
            try {
                listRestorePoints(uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
        }
    }
    Column(modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Your ledger could not be opened", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
        Text(
            "Nothing was changed or removed. Try again, or export a restore point to keep a safe copy of your data.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        Button(onClick = onTryAgain, modifier = Modifier.heightIn(min = 48.dp)) { Text("Try again") }
        Text("Restore points on this phone", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        val shown = points
        when {
            shown == null -> Text("Looking for restore points", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            shown.isEmpty() -> Text("No restore points were found for this account.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown, key = { it.id }) { p ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(pointTime(p.createdAt), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                            Text(
                                "${p.label}, ${p.sizeBytes / 1024} KB" + if (p.healthy) "" else ", failed its check",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(onClick = { onExport(p) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Export restore point") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTime::class)
private fun pointTime(ms: Long): String {
    val t = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.currentSystemDefault())
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${t.year}-${two(t.month.ordinal + 1)}-${two(t.day)} ${two(t.hour)}:${two(t.minute)}"
}
