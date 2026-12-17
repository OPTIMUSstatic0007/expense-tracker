package com.aditya.houseledger.ui.insights

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aditya.houseledger.session.AccountSession

/** What the Insights tab shows: [InsightsScreen] fed by an [InsightsViewModel] held by the session's store. */
@Composable
fun InsightsTab(session: AccountSession, modifier: Modifier = Modifier) {
    // Keyed by account so a switch of signed-in user never reuses another account's state holder.
    val vm = viewModel(key = "insights-${session.user.uid}") { InsightsViewModel(session) }
    val state by vm.state.collectAsState()
    InsightsScreen(state = state, onSelectMonth = vm::select, onRetry = vm::retry, modifier = modifier)
}
