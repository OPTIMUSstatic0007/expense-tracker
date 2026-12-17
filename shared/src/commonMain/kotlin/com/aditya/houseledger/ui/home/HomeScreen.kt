@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)

package com.aditya.houseledger.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.ledger.DayTotal
import com.aditya.houseledger.ledger.WalletBalance
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.platform.LocalHaptics
import com.aditya.houseledger.ui.components.AnimatedBalance
import com.aditya.houseledger.ui.components.Glyphs
import com.aditya.houseledger.ui.components.MemberAvatar
import com.aditya.houseledger.ui.components.MoneyText
import com.aditya.houseledger.ui.components.MoneyTone
import com.aditya.houseledger.ui.components.SyncDot
import com.aditya.houseledger.ui.components.UndoSnackbarHost
import com.aditya.houseledger.ui.components.WalletChip
import com.aditya.houseledger.ui.components.entrySharedBounds
import com.aditya.houseledger.ui.components.showUndo
import com.aditya.houseledger.ui.theme.LocalHlColors
import com.aditya.houseledger.ui.theme.LocalMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Home: greeting with household avatars and the sync dot, the balance card, wallet chips, the budget bar slot, the
 * backup reminder and the day-grouped list. Stateless: [HomeTab] feeds it from [HomeViewModel].
 *
 * [monthLabel] is set while the list is narrowed to one month; an empty list then reads "Nothing in <month>".
 */
@Composable
fun HomeScreen(
    state: HomeUiState,
    onLoadMore: () -> Unit,
    onOpenEntry: (String) -> Unit,
    onEditEntry: (String) -> Unit,
    onDelete: (String) -> Unit,
    onUndoDelete: (String) -> Unit,
    onOpenDataHealth: () -> Unit,
    onBackUpNow: () -> Unit,
    onAddEntry: () -> Unit,
    modifier: Modifier = Modifier,
    monthLabel: String? = null,
    onOpenSearch: () -> Unit = {},
) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val motion = LocalMotion.current

    // Rows slide in only while the first page appears; rows scrolled into view later do not.
    var introDone by remember { mutableStateOf(false) }
    LaunchedEffect(state.loading) {
        if (!state.loading) {
            delay(900)
            introDone = true
        }
    }

    LaunchedEffect(listState, state.canLoadMore) {
        if (!state.canLoadMore) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 6
        }.collect { nearEnd -> if (nearEnd) onLoadMore() }
    }

    val rowOrder = remember(state.sections) {
        state.sections.flatMap { it.entries }.mapIndexed { i, e -> e.id to i }.toMap()
    }

    val haptics = LocalHaptics.current
    val deleteWithUndo: (String) -> Unit = { id ->
        haptics.confirm()
        onDelete(id)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showUndo("Entry deleted")) onUndoDelete(id)
        }
    }

    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().testTag("entry-list"), state = listState, contentPadding = PaddingValues(bottom = 96.dp)) {
            item(key = "header") { HomeHeader(state, onOpenDataHealth, onOpenSearch) }
            item(key = "balance") { BalanceCard(state) }
            if (state.wallets.isNotEmpty()) item(key = "wallets") { WalletRow(state.wallets) }
            state.topBudget?.let { budget -> item(key = "budget") { BudgetBar(budget) } }
            if (state.showBackupReminder) item(key = "reminder") { BackupBanner(state.backupAgeDays, onBackUpNow) }
            state.error?.let { message -> item(key = "error") { InlineError(message) } }

            if (state.sections.isEmpty() && !state.loading) {
                item(key = "empty") {
                    if (monthLabel != null) {
                        EmptyBlock("Nothing in $monthLabel", "No entries in this month yet.")
                    } else {
                        EmptyBlock("Add your first entry", "Expenses and income you add show up here, newest first.", "Add entry", onAddEntry)
                    }
                }
            }

            state.sections.forEach { section ->
                stickyHeader(key = "day-${section.date}") { DayHeader(section) }
                items(section.entries, key = { it.id }) { entry ->
                    val index = rowOrder[entry.id] ?: 0
                    EntryRow(
                        entry = entry,
                        state = state,
                        slideInDelayMs = if (introDone || motion.reduced) null else (index.coerceAtMost(10) * 40L),
                        onOpen = { onOpenEntry(entry.id) },
                        onEdit = { onEditEntry(entry.id) },
                        onDelete = { deleteWithUndo(entry.id) },
                    )
                }
            }
        }
        UndoSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
    }
}

@Composable
private fun HomeHeader(state: HomeUiState, onOpenDataHealth: () -> Unit, onOpenSearch: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (state.greetingName.isBlank()) "Hi" else "Hi, ${state.greetingName}",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f).testTag("title-home").semantics { heading() },
        )
        IconButton(onClick = onOpenSearch, Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("open-search")) {
            Icon(Glyphs.Search, contentDescription = "Search entries", tint = MaterialTheme.colorScheme.onBackground)
        }
        Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
            state.members.forEach { MemberAvatar(it.displayName, it.colour) }
        }
        SyncDot(state.syncStatus, onClick = onOpenDataHealth)
    }
}

@Composable
private fun BalanceCard(state: HomeUiState) {
    val colours = LocalHlColors.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(listOf(colours.balanceGradientStart, colours.balanceGradientEnd)))
            .padding(20.dp),
    ) {
        Text("Total balance", style = MaterialTheme.typography.labelLarge, color = CARD_TEXT_SOFT)
        AnimatedBalance(state.balancePaise, Modifier.padding(vertical = 4.dp).testTag("balance"), color = CARD_TEXT)
        Text(
            "This month: ${formatInr(state.monthSpentPaise)} spent, ${formatInr(state.monthAddedPaise)} added",
            style = MaterialTheme.typography.bodyMedium, color = CARD_TEXT_SOFT,
        )
    }
}

private val CARD_TEXT = androidx.compose.ui.graphics.Color.White
private val CARD_TEXT_SOFT = androidx.compose.ui.graphics.Color(0xFFE6E8F5)

@Composable
private fun WalletRow(wallets: List<WalletBalance>) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(wallets, key = { it.walletId }) { WalletChip(it.name, it.balancePaise) }
    }
}

@Composable
private fun BudgetBar(budget: BudgetProgress) {
    val colours = LocalHlColors.current
    val over = budget.limitPaise in 1..budget.spentPaise
    val target = if (budget.limitPaise <= 0) 0f else (budget.spentPaise.toFloat() / budget.limitPaise.toFloat()).coerceIn(0f, 1f)
    val motion = LocalMotion.current
    val fill = remember { Animatable(if (motion.reduced) target else 0f) }
    LaunchedEffect(target, motion.reduced) {
        if (motion.reduced) fill.snapTo(target) else fill.animateTo(target, tween(600, easing = FastOutSlowInEasing))
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("budget-bar")) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(budget.name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground)
            Text(
                "${formatInr(budget.spentPaise)} of ${formatInr(budget.limitPaise)}",
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(colours.budgetTrack)) {
            Box(Modifier.fillMaxWidth(fill.value).height(8.dp).background(if (over) colours.expense else colours.budgetFill))
        }
    }
}

@Composable
private fun BackupBanner(ageDays: Long?, onBackUpNow: () -> Unit) {
    val text = when {
        ageDays == null -> "You haven't backed up off this phone yet"
        ageDays == 1L -> "Your last off-phone backup was 1 day ago"
        else -> "Your last off-phone backup was $ageDays days ago"
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp).testTag("backup-banner"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        TextButton(onClick = onBackUpNow, Modifier.heightIn(min = 48.dp)) { Text("Back up now") }
    }
}

@Composable
private fun InlineError(message: String) {
    Text(
        message, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("home-error"),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun EmptyBlock(title: String, body: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) Button(onClick = onAction, Modifier.heightIn(min = 48.dp)) { Text(actionLabel) }
    }
}

@Composable
internal fun DayHeader(section: DaySection) {
    val total = section.total
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            section.label, Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            dayTotalText(total), Modifier.testTag("day-total-${section.date}"),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun dayTotalText(total: DayTotal): String = buildString {
    append(formatInr(total.spentPaise)).append(" spent")
    if (total.addedPaise != 0L) append(", ").append(formatInr(total.addedPaise)).append(" added")
}

@Composable
private fun EntryRow(
    entry: EntryEntity,
    state: HomeUiState,
    slideInDelayMs: Long?,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colours = LocalHlColors.current
    // The swipe can report its end twice; the delete (and its buzz and snackbar) must happen once.
    var deleted by remember { mutableStateOf(false) }
    val dismiss = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.EndToStart -> { if (!deleted) { deleted = true; onDelete() }; true }
                SwipeToDismissBoxValue.StartToEnd -> { onEdit(); false }
                SwipeToDismissBoxValue.Settled -> false
            }
        },
    )
    // Played once when the row first composes during the intro window; null means no animation.
    val intro = remember { Animatable(if (slideInDelayMs == null) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (slideInDelayMs != null) {
            delay(slideInDelayMs)
            intro.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
        }
    }

    val title = entryTitle(entry, state)
    val subtitle = entrySubtitle(entry, state)
    SwipeToDismissBox(
        state = dismiss,
        modifier = Modifier.graphicsLayer {
            alpha = intro.value
            translationY = (1f - intro.value) * 48.dp.toPx()
        },
        backgroundContent = {
            val toEdit = dismiss.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            Box(
                Modifier.fillMaxSize().background(if (toEdit) colours.accent else colours.expense).padding(horizontal = 24.dp),
                contentAlignment = if (toEdit) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Text(
                    if (toEdit) "Edit" else "Delete", fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.background,
                )
            }
        },
    ) {
        Row(
            Modifier.fillMaxWidth().entrySharedBounds(entry.id).background(MaterialTheme.colorScheme.background)
                .testTag("entry-${entry.id}")
                .semantics(mergeDescendants = true) {
                    customActions = listOf(
                        CustomAccessibilityAction("Edit entry") { onEdit(); true },
                        CustomAccessibilityAction("Delete entry") { onDelete(); true },
                    )
                }
                .clickable(onClickLabel = "Open entry", onClick = onOpen)
                .heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.size(12.dp))
            EntryAmount(entry)
        }
    }
}

/** The signed, coloured amount of an entry row. */
@Composable
internal fun EntryAmount(entry: EntryEntity) {
    when (entry.kind) {
        EntryKind.EXPENSE -> MoneyText(-entry.amountPaise, tone = MoneyTone.Expense)
        EntryKind.INCOME -> MoneyText(entry.amountPaise, tone = MoneyTone.Income, showPlus = true)
        EntryKind.TRANSFER -> MoneyText(entry.amountPaise)
        EntryKind.ADJUSTMENT -> MoneyText(entry.amountPaise, showPlus = true)
    }
}

private fun entryTitle(entry: EntryEntity, state: HomeUiState): String = entryTitleOf(entry, state.categoryNames)

internal fun entryTitleOf(entry: EntryEntity, categoryNames: Map<String, String>): String {
    val category = entry.categoryId?.let { categoryNames[it] }
    return entry.payee.ifBlank { category ?: "" }.ifBlank { entry.note }.ifBlank {
        when (entry.kind) {
            EntryKind.EXPENSE -> "Expense"
            EntryKind.INCOME -> "Income"
            EntryKind.TRANSFER -> "Transfer"
            EntryKind.ADJUSTMENT -> "Balance adjustment"
        }
    }
}

private fun entrySubtitle(entry: EntryEntity, state: HomeUiState): String =
    entrySubtitleOf(entry, state.categoryNames, state.wallets.associate { it.walletId to it.name })

internal fun entrySubtitleOf(entry: EntryEntity, categoryNames: Map<String, String>, walletNames: Map<String, String>): String {
    val category = entry.categoryId?.let { categoryNames[it] }
    val wallet = walletNames[entry.walletId]
    val to = entry.toWalletId?.let { id -> walletNames[id] }
    val where = if (to != null && wallet != null) "$wallet to $to" else wallet
    return listOfNotNull(category.takeIf { entry.payee.isNotBlank() }, where, entry.note.takeIf { it.isNotBlank() && entry.payee.isNotBlank() })
        .joinToString(" · ")
}
