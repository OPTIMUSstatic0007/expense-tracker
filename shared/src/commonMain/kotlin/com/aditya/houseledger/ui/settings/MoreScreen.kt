package com.aditya.houseledger.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import com.aditya.houseledger.ui.nav.Route

/** The More tab. */
@Composable
fun MoreScreen(onOpen: (Route) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Item("Household") { onOpen(Route.Household) }
        Item("Recurring entries") { onOpen(Route.Recurring) }
        Item("Wallets") { onOpen(Route.Wallets) }
        Item("Categories") { onOpen(Route.Categories) }
        Item("Tags") { onOpen(Route.Tags) }
        Item("Data health") { onOpen(Route.DataHealth) }
        Item("Recently deleted") { onOpen(Route.RecentlyDeleted) }
        Item("Backup") { onOpen(Route.BackupExport) }
        Item("Switching from the old app") { onOpen(Route.Switching) }
        Item("Settings") { onOpen(Route.Settings) }
        Item("About") { onOpen(Route.About) }
    }
}

@Composable
private fun Item(label: String, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}
