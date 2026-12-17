package com.aditya.houseledger.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aditya.houseledger.session.AccountSession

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
    modifier: Modifier = Modifier,
) {
    // Keyed by account so a switch of signed-in user never reuses another account's state holder.
    val vm = viewModel(key = "home-${session.user.uid}") { HomeViewModel(session) }
    val state by vm.state.collectAsState()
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
    )
}
