package com.aditya.houseledger.ui.insights

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.ui.components.EmptyState
import com.aditya.houseledger.ui.components.Glyphs
import com.aditya.houseledger.ui.search.MONTH_LABELS
import com.aditya.houseledger.ui.theme.LocalHlColors
import com.aditya.houseledger.ui.theme.LocalMotion

/**
 * Insights: a month header you can swipe, step with the arrows or pick from, then that month's totals, six-month bars,
 * category ring, plain-language changes and (for the month in progress) the pace line. Stateless; see [InsightsTab].
 */
@Composable
fun InsightsScreen(
    state: InsightsUiState,
    onSelectMonth: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        MonthHeader(state, onSelectMonth)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val data = state.shown
            when {
                state.error != null -> EmptyState("Couldn't load insights", state.error, actionLabel = "Try again", onAction = onRetry)
                data == null -> CircularProgressIndicator(
                    Modifier.align(Alignment.Center).semantics { contentDescription = "Loading insights" }.testTag("insights-loading"),
                )
                data.isEmpty && data.bars.all { it.spentPaise == 0L && it.addedPaise == 0L } ->
                    EmptyState("Nothing in ${InsightsCalculator.monthName(data.month)}", "No entries in ${InsightsCalculator.monthTitle(data.month)} yet.", Modifier.testTag("insights-empty"))
                else -> InsightsContent(data)
            }
        }
    }
}

@Composable
private fun InsightsContent(data: InsightsData) {
    val colors = LocalHlColors.current
    val title = InsightsCalculator.monthTitle(data.month)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp).testTag("insights-content"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Section("Totals for $title") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("Spent", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(formatInr(data.spentPaise), Modifier.testTag("insights-spent"), style = MaterialTheme.typography.titleLarge, color = colors.expense)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("Added", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(formatInr(data.addedPaise), Modifier.testTag("insights-added"), style = MaterialTheme.typography.titleLarge, color = colors.income)
                }
            }
            data.forecastLine?.let {
                Text(it, Modifier.testTag("insights-forecast"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
            }
        }
        Section("Spent in the last six months") {
            SpendBars(data.bars, data.month, Modifier.testTag("insights-bars"))
        }
        Section("Where $title went") {
            if (data.slices.isEmpty()) {
                Text("No spending in $title.", Modifier.testTag("insights-no-spending"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    SpendDonut(data.slices, formatInr(data.spentPaise), Modifier.testTag("insights-donut"))
                }
                DonutLegend(data.slices)
            }
        }
        if (data.spentPaise > 0) {
            Section("Compared with ${data.previousMonthName}") {
                if (data.changes.isEmpty()) {
                    Text("Nothing changed much.", Modifier.testTag("insights-no-changes"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    data.changes.forEachIndexed { i, line ->
                        Text(line, Modifier.testTag("insights-change-$i"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onBackground)
            content()
        }
    }
}

/** Newest first; index 0 is January of [firstYear]. */
private fun monthIndex(month: String, firstYear: Int) = (month.take(4).toInt() - firstYear) * 12 + month.substring(5, 7).toInt() - 1

private fun monthAt(index: Int, firstYear: Int): String {
    val year = firstYear + index / 12
    return "$year-${(index % 12 + 1).toString().padStart(2, '0')}"
}

@Composable
private fun MonthHeader(state: InsightsUiState, onSelect: (String) -> Unit) {
    val firstYear = minOf(state.years.minOrNull() ?: state.currentMonth.take(4).toInt(), state.month.take(4).toInt())
    var picking by rememberSaveable { mutableStateOf(false) }
    val last = monthIndex(state.currentMonth, firstYear)
    val here = monthIndex(state.month, firstYear)
    val prev = if (here > 0) monthAt(here - 1, firstYear) else null
    val next = if (here < last) monthAt(here + 1, firstYear) else null
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = { prev?.let(onSelect) }, enabled = prev != null,
            modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("month-prev"),
        ) { Icon(Glyphs.ChevronLeft, contentDescription = "Previous month") }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            // A new first year shifts every page number, so the pager starts over then.
            key(firstYear) { MonthPager(state, firstYear, onSelect, onPick = { picking = true }) }
        }
        IconButton(
            onClick = { next?.let(onSelect) }, enabled = next != null,
            modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("month-next"),
        ) { Icon(Glyphs.ChevronRight, contentDescription = "Next month") }
    }
    if (picking) MonthPicker(state, firstYear, onPick = { onSelect(it); picking = false }, onDismiss = { picking = false })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MonthPager(state: InsightsUiState, firstYear: Int, onSelect: (String) -> Unit, onPick: () -> Unit) {
    val motion = LocalMotion.current
    val count = monthIndex(state.currentMonth, firstYear) + 1
    val pager = rememberPagerState(initialPage = monthIndex(state.month, firstYear).coerceIn(0, count - 1)) { count }
    val pick by rememberUpdatedState(onSelect)
    // A swipe settles on a month: show it.
    LaunchedEffect(pager, firstYear) {
        snapshotFlow { pager.settledPage }.collect { pick(monthAt(it, firstYear)) }
    }
    // The month changed some other way (arrows, picker): bring the pager along.
    LaunchedEffect(state.month) {
        val target = monthIndex(state.month, firstYear).coerceIn(0, count - 1)
        if (pager.currentPage != target) {
            if (motion.reduced) pager.scrollToPage(target) else pager.animateScrollToPage(target)
        }
    }
    HorizontalPager(pager, Modifier.fillMaxWidth().testTag("month-pager")) { page ->
        val month = monthAt(page, firstYear)
        TextButton(
            onClick = onPick,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("month-title-$month").semantics {
                contentDescription = "${InsightsCalculator.monthTitle(month)}. Choose another month"
            },
        ) {
            Text(
                InsightsCalculator.monthTitle(month), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center,
            )
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MonthPicker(state: InsightsUiState, firstYear: Int, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var year by remember { mutableStateOf(state.month.take(4).toInt()) }
    val currentYear = state.currentMonth.take(4).toInt()
    val currentMonthNumber = state.currentMonth.substring(5, 7).toInt()
    val years = (firstYear..currentYear).toList().reversed()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose a month") },
        text = {
            Column(Modifier.testTag("month-picker"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    years.forEach { y ->
                        FilterChip(
                            selected = y == year, onClick = { year = y }, label = { Text(y.toString()) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("pick-year-$y"),
                        )
                    }
                }
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MONTH_LABELS.forEachIndexed { i, name ->
                        val number = i + 1
                        val future = year == currentYear && number > currentMonthNumber
                        val chosen = "$year-${number.toString().padStart(2, '0')}" == state.month
                        FilterChip(
                            selected = chosen, enabled = !future,
                            onClick = { onPick("$year-${number.toString().padStart(2, '0')}") },
                            label = { Text(name.take(3)) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("pick-month-$number").semantics { contentDescription = "$name $year" },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss, Modifier.heightIn(min = 48.dp)) { Text("Cancel") } },
    )
}
