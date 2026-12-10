package com.aditya.houseledger.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import com.aditya.houseledger.ui.components.Glyphs
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.components.EmptyState
import com.aditya.houseledger.ui.home.HomeTab
import com.aditya.houseledger.ui.components.ScreenTitle
import com.aditya.houseledger.ui.settings.BudgetsPlaceholder
import com.aditya.houseledger.ui.settings.MoreScreen

/**
 * The signed-in app: four tabs behind a bottom bar, screens pushed over them, and the add-entry sheet over the
 * current tab. Back closes the sheet first, then a pushed screen, then returns to Home from any other tab.
 *
 * [debugContent] hosts the Plan 2 debug screen (reachable from More) until Data health replaces it.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun AppNav(session: AccountSession, modifier: Modifier = Modifier, debugContent: (@Composable () -> Unit)? = null) {
    // Screen state holders live exactly as long as this signed-in session: signing out disposes AppNav, which clears
    // them before the account's database closes.
    val storeOwner = remember(session) { SessionStoreOwner() }
    DisposableEffect(storeOwner) { onDispose { storeOwner.viewModelStore.clear() } }

    var tabIndex by rememberSaveable { mutableStateOf(0) }
    val tab = Tab.entries[tabIndex]
    val pushed = remember { mutableStateListOf<Route>() }
    var debugOpen by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<Route.AddEntry?>(null) }

    val overlayOpen = pushed.isNotEmpty() || debugOpen
    BackHandler(enabled = sheet != null) { sheet = null }
    BackHandler(enabled = sheet == null && debugOpen) { debugOpen = false }
    BackHandler(enabled = sheet == null && !debugOpen && pushed.isNotEmpty()) { pushed.removeAt(pushed.lastIndex) }
    BackHandler(enabled = sheet == null && !overlayOpen && tab != Tab.Home) { tabIndex = Tab.Home.ordinal }

    CompositionLocalProvider(LocalViewModelStoreOwner provides storeOwner) {
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (!overlayOpen) BottomBar(selected = tab, onSelect = { tabIndex = it.ordinal }, onAdd = { sheet = Route.AddEntry() })
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                debugOpen -> SubScreen("Debug", onBack = { debugOpen = false }) { debugContent?.invoke() }
                pushed.isNotEmpty() -> {
                    val route = pushed.last()
                    SubScreen(titleOf(route), onBack = { pushed.removeAt(pushed.lastIndex) }) {
                        EmptyState("Not built yet", "This screen arrives in a later step.")
                    }
                }
                else -> TabContent(
                    tab,
                    session = session,
                    onOpen = { pushed.add(it) },
                    onEdit = { sheet = Route.AddEntry(it) },
                    onAdd = { sheet = Route.AddEntry() },
                    onDebug = if (debugContent != null) ({ debugOpen = true }) else null,
                )
            }
        }
    }
    }

    sheet?.let { add ->
        ModalBottomSheet(
            onDismissRequest = { sheet = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            // The add form (Task 3) replaces this placeholder.
            Box(Modifier.testTag("add-sheet").padding(horizontal = 20.dp, vertical = 24.dp)) {
                Text(
                    if (add.editId == null) "Add entry" else "Edit entry",
                    style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

private class SessionStoreOwner : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

@Composable
private fun TabContent(
    tab: Tab,
    session: AccountSession,
    onOpen: (Route) -> Unit,
    onEdit: (String) -> Unit,
    onAdd: () -> Unit,
    onDebug: (() -> Unit)?,
) {
    if (tab == Tab.Home) {
        // Home draws its own greeting, tagged title-home.
        HomeTab(
            session,
            onOpenEntry = { onOpen(Route.EntryDetail(it)) },
            onEditEntry = onEdit,
            onOpenDataHealth = { onOpen(Route.DataHealth) },
            onBackUpNow = { onOpen(Route.BackupExport) },
            onAddEntry = onAdd,
        )
        return
    }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle(tab.label, "title-${tab.name.lowercase()}")
        Box(Modifier.weight(1f)) {
            when (tab) {
                Tab.Home -> Unit
                Tab.Insights -> EmptyState("Nothing to show yet", "Charts for your spending will show up here.")
                Tab.Budgets -> BudgetsPlaceholder()
                Tab.More -> MoreScreen(onOpen = onOpen, onDebug = onDebug)
            }
        }
    }
}

/** A pushed screen: a back button and a title above [content]. */
@Composable
private fun SubScreen(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)) {
                Icon(Glyphs.Back, contentDescription = "Back")
            }
            Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
        }
        Box(Modifier.weight(1f)) { content() }
    }
}

private fun titleOf(route: Route): String = when (route) {
    Route.DataHealth -> "Data health"
    Route.BackupExport -> "Backup"
    Route.Switching -> "Switching from the old app"
    Route.Settings -> "Settings"
    Route.RecentlyDeleted -> "Recently deleted"
    Route.Search -> "Search"
    Route.ImportReport -> "Import report"
    Route.ConflictHistory -> "Conflict history"
    is Route.Restore -> "Restore"
    is Route.EntryDetail -> "Entry"
    else -> ""
}
