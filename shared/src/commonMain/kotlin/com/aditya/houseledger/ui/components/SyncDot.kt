package com.aditya.houseledger.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.sync.SyncStatus
import com.aditya.houseledger.ui.theme.LocalHlColors

/** The words a screen reader says for each sync state. */
fun syncLabel(status: SyncStatus): String = when (status) {
    SyncStatus.SYNCED -> "Synced"
    SyncStatus.PENDING -> "Changes waiting to upload"
    SyncStatus.FAILED -> "Sync failed, open Data health"
}

/** Green when synced, amber while changes wait, red when a sync failed. A 48 dp target around a 12 dp dot. */
@Composable
fun SyncDot(status: SyncStatus, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colours = LocalHlColors.current
    val colour = when (status) {
        SyncStatus.SYNCED -> colours.syncOk
        SyncStatus.PENDING -> colours.syncPending
        SyncStatus.FAILED -> colours.syncFailed
    }
    val label = syncLabel(status)
    Box(
        modifier.size(48.dp).testTag("sync-dot").semantics { contentDescription = label; role = Role.Button }.clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(12.dp).background(colour, CircleShape))
    }
}
