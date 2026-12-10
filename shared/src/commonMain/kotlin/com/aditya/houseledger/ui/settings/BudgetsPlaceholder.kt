package com.aditya.houseledger.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.aditya.houseledger.ui.components.EmptyState

/** Budgets stay empty in this plan; the budget screens arrive in the next one. */
@Composable
fun BudgetsPlaceholder(modifier: Modifier = Modifier) {
    EmptyState(
        title = "No budgets yet",
        body = "Monthly budgets per category will live here.",
        modifier = modifier,
    )
}
