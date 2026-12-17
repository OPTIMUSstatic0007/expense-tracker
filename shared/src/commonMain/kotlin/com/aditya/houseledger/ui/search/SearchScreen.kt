@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)

package com.aditya.houseledger.ui.search

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.ledger.MonthSummary
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.ui.components.EmptyState
import com.aditya.houseledger.ui.components.Glyphs
import com.aditya.houseledger.ui.components.entrySharedBounds
import com.aditya.houseledger.ui.home.DayHeader
import com.aditya.houseledger.ui.home.EntryAmount
import com.aditya.houseledger.ui.home.entrySubtitleOf
import com.aditya.houseledger.ui.home.entryTitleOf

/** The pushed Search screen: [SearchScreen] fed by a [SearchViewModel] from the pushed-screen store. */
@Composable
fun SearchRoute(vm: SearchViewModel, onOpenEntry: (String) -> Unit, modifier: Modifier = Modifier) {
    val state by vm.state.collectAsState()
    // Back from an opened entry lands on the same place in the same results.
    val listState = rememberLazyListState(vm.scrollIndex, vm.scrollOffset)
    DisposableEffect(listState) {
        onDispose {
            vm.scrollIndex = listState.firstVisibleItemIndex
            vm.scrollOffset = listState.firstVisibleItemScrollOffset
        }
    }
    SearchScreen(
        state = state,
        listState = listState,
        onTextChange = vm::setText,
        onFilters = vm::setFilters,
        onClearAll = vm::clearAll,
        onLoadMore = vm::loadMore,
        onOpenEntry = onOpenEntry,
        modifier = modifier,
    )
}

/** Search over the whole database: a text box, filter chips, the filter's totals and the matches grouped by day. */
@Composable
fun SearchScreen(
    state: SearchUiState,
    listState: LazyListState,
    onTextChange: (String) -> Unit,
    onFilters: ((SearchFilters) -> SearchFilters) -> Unit,
    onClearAll: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenEntry: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        OutlinedTextField(
            value = state.text,
            onValueChange = onTextChange,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("search-field"),
            label = { Text("Search") },
            placeholder = { Text("Payee, note or category") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            trailingIcon = {
                if (state.text.isNotEmpty()) {
                    IconButton(onClick = { onTextChange("") }, Modifier.testTag("search-clear")) {
                        Icon(Glyphs.Close, contentDescription = "Clear search text")
                    }
                }
            },
        )
        FilterChips(state, onFilters)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val empty = state.sections.isEmpty()
            when {
                state.error != null && empty -> EmptyState("Couldn't search", state.error)
                state.loading && empty -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                empty -> {
                    val (title, body) = state.emptyMessage
                    Box(Modifier.testTag("search-empty")) {
                        EmptyState(
                            title, body,
                            actionLabel = if (state.criteria.isNotEmpty()) "Clear search" else null,
                            onAction = onClearAll,
                        )
                    }
                }
                else -> Results(state, listState, onLoadMore, onOpenEntry)
            }
        }
    }
}

@Composable
private fun Results(state: SearchUiState, listState: LazyListState, onLoadMore: () -> Unit, onOpenEntry: (String) -> Unit) {
    LaunchedEffect(listState, state.canLoadMore) {
        if (!state.canLoadMore) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 6
        }.collect { nearEnd -> if (nearEnd) onLoadMore() }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("search-results"), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
        state.error?.let { message ->
            item(key = "error") {
                Text(
                    message, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("search-error"),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                )
            }
        }
        state.totals?.let { totals -> item(key = "totals") { TotalsLine(totals, state.periodLabel) } }
        state.sections.forEach { section ->
            stickyHeader(key = "day-${section.date}") { DayHeader(section) }
            items(section.entries, key = { it.id }) { entry -> ResultRow(entry, state, onOpen = { onOpenEntry(entry.id) }) }
        }
    }
}

/** What every match adds up to (SQL over all of them, not the loaded rows). */
@Composable
private fun TotalsLine(totals: MonthSummary, period: String?) {
    val text = "${formatInr(totals.spentPaise)} spent, ${formatInr(totals.addedPaise)} added"
    Text(
        (if (period != null) "All matches in $period: $text" else "All matches: $text"), Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("search-totals"),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onBackground,
    )
}

@Composable
private fun ResultRow(entry: EntryEntity, state: SearchUiState, onOpen: () -> Unit) {
    val title = entryTitleOf(entry, state.categoryNames)
    val subtitle = entrySubtitleOf(entry, state.categoryNames, state.walletNames)
    Row(
        Modifier.fillMaxWidth().entrySharedBounds(entry.id).background(MaterialTheme.colorScheme.background)
            .testTag("entry-${entry.id}")
            .semantics(mergeDescendants = true) {}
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

@Composable
private fun FilterChips(state: SearchUiState, onFilters: ((SearchFilters) -> SearchFilters) -> Unit) {
    val f = state.filters
    LazyRow(
        Modifier.fillMaxWidth().testTag("search-filters"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            SingleChip(
                "chip-year", "Year", f.year?.toString(),
                options = state.years.map { it.toString() to it.toString() },
                anyLabel = "Any year",
            ) { picked -> onFilters { it.copy(year = picked?.toInt()) } }
        }
        item {
            SingleChip(
                "chip-month", "Month", f.month?.let { MONTH_LABELS[it - 1] },
                shownLabel = f.month?.let { "${MONTH_LABELS[it - 1]} ${f.year ?: state.currentYear}" },
                options = MONTH_LABELS.mapIndexed { i, name -> (i + 1).toString() to name },
                anyLabel = "Any month",
            ) { picked -> onFilters { it.copy(month = picked?.toInt()) } }
        }
        item {
            MultiChip("chip-category", "Category", state.categories, f.categoryIds) { id -> onFilters { it.copy(categoryIds = it.categoryIds.toggle(id)) } }
        }
        item {
            MultiChip("chip-wallet", "Wallet", state.wallets, f.walletIds) { id -> onFilters { it.copy(walletIds = it.walletIds.toggle(id)) } }
        }
        item {
            MultiChip("chip-tag", "Tag", state.tags, f.tagIds) { id -> onFilters { it.copy(tagIds = it.tagIds.toggle(id)) } }
        }
        item {
            MultiChip(
                "chip-kind", "Type", EntryKind.entries.map { FilterOption(it.name, kindLabel(it)) }, f.kinds.map { it.name }.toSet(),
            ) { id -> onFilters { it.copy(kinds = it.kinds.toggle(EntryKind.valueOf(id))) } }
        }
        item {
            SingleChip(
                "chip-member", "Member", f.memberUid?.let { uid -> state.members.firstOrNull { it.id == uid }?.label },
                options = state.members.map { it.id to it.label },
                anyLabel = "Anyone",
            ) { picked -> onFilters { it.copy(memberUid = picked) } }
        }
    }
}

private fun <T> Set<T>.toggle(item: T): Set<T> = if (item in this) this - item else this + item

/** A chip that opens a menu where exactly one option (or none, via [anyLabel]) is picked; the menu closes on a pick. */
@Composable
private fun SingleChip(
    tag: String,
    title: String,
    selectedLabel: String?,
    options: List<Pair<String, String>>,
    anyLabel: String,
    shownLabel: String? = selectedLabel,
    onPick: (String?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selectedLabel != null,
            onClick = { open = true },
            label = { Text(shownLabel?.let { "$title: $it" } ?: title) },
            modifier = Modifier.heightIn(min = 48.dp).testTag(tag).semantics {
                contentDescription = if (shownLabel != null) "$title filter, $shownLabel" else "$title filter, not set"
            },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(anyLabel) }, onClick = { onPick(null); open = false }, modifier = Modifier.testTag("option-any"))
            options.forEach { (id, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    modifier = Modifier.testTag("option-$id"),
                    onClick = { onPick(id); open = false },
                    trailingIcon = if (label == selectedLabel) ({ Icon(Glyphs.Check, contentDescription = "Selected") }) else null,
                )
            }
        }
    }
}

/** A chip whose menu toggles any number of options and stays open while you tick them. */
@Composable
private fun MultiChip(
    tag: String,
    title: String,
    options: List<FilterOption>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val names = options.filter { it.id in selected }.map { it.label }
    val label = when {
        names.isEmpty() -> title
        names.size == 1 -> "$title: ${names.first()}"
        else -> "$title: ${names.size}"
    }
    Box {
        FilterChip(
            selected = selected.isNotEmpty(),
            onClick = { open = true },
            label = { Text(label) },
            modifier = Modifier.heightIn(min = 48.dp).testTag(tag).semantics {
                contentDescription = if (names.isEmpty()) "$title filter, not set" else "$title filter, ${names.joinToString(", ")}"
            },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (options.isEmpty()) DropdownMenuItem(text = { Text("No ${title.lowercase()} yet") }, onClick = { open = false }, enabled = false)
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    modifier = Modifier.testTag("option-${option.id}"),
                    onClick = { onToggle(option.id) },
                    trailingIcon = if (option.id in selected) ({ Icon(Glyphs.Check, contentDescription = "Selected") }) else null,
                )
            }
            DropdownMenuItem(text = { Text("Done") }, onClick = { open = false }, modifier = Modifier.testTag("option-done"))
        }
    }
}
