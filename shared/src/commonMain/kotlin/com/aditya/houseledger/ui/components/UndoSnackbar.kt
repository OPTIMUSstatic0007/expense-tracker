package com.aditya.houseledger.ui.components

import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.withTimeoutOrNull

/** How long an undo stays on offer. */
const val UNDO_WINDOW_MS = 5_000L

/** Shows [message] with an Undo action for [UNDO_WINDOW_MS]. Returns true when Undo was pressed. */
suspend fun SnackbarHostState.showUndo(message: String, windowMs: Long = UNDO_WINDOW_MS): Boolean {
    val result = withTimeoutOrNull(windowMs) {
        showSnackbar(message = message, actionLabel = "Undo", withDismissAction = false, duration = SnackbarDuration.Indefinite)
    }
    return result == SnackbarResult.ActionPerformed
}

@Composable
fun UndoSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier.testTag("undo-snackbar")) { data -> Snackbar(data) }
}
