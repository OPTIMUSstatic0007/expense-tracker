package com.aditya.houseledger.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.settings.tryOpen
import com.aditya.houseledger.update.LocalUpdateCheck
import kotlinx.coroutines.launch

/** What the Home tab shows: [HomeScreen] fed by a [HomeViewModel] that lives as long as the tab's back stack entry. */
@Composable
fun HomeTab(
    session: AccountSession,
    onOpenEntry: (String) -> Unit,
    onEditEntry: (String) -> Unit,
    onOpenDataHealth: () -> Unit,
    onBackUpNow: () -> Unit,
    onAddEntry: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenAbout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Keyed by account so a switch of signed-in user never reuses another account's state holder.
    val vm = viewModel(key = "home-${session.user.uid}") { HomeViewModel(session) }
    val state by vm.state.collectAsState()
    val updates = LocalUpdateCheck.current
    val update = updates?.banner?.collectAsState()?.value
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    // Also here, for phones that hold back work in the background; it asks GitHub at most once a day.
    LaunchedEffect(updates) { updates?.check(force = false) }
    HomeScreen(
        state = state,
        onLoadMore = vm::loadMore,
        onOpenEntry = onOpenEntry,
        onEditEntry = onEditEntry,
        onDelete = vm::delete,
        onUndoDelete = vm::undoDelete,
        onOpenDataHealth = onOpenDataHealth,
        onBackUpNow = onBackUpNow,
        onAddEntry = onAddEntry,
        onOpenSearch = onOpenSearch,
        modifier = modifier,
        update = update,
        // The About screen says what to do when nothing can open the address.
        onDownloadUpdate = { if (update != null && !uri.tryOpen(update.apkUrl)) onOpenAbout() },
        onDismissUpdate = { scope.launch { updates?.dismiss() } },
    )
}
