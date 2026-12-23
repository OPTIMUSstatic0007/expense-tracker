@file:OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)

package com.aditya.houseledger.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.ledger.DayTotal
import com.aditya.houseledger.ledger.EntryFilter
import com.aditya.houseledger.ledger.MonthSummary
import com.aditya.houseledger.money.monthRange
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.home.DaySection
import com.aditya.houseledger.ui.home.groupByDay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone

const val SEARCH_PAGE_SIZE = 60
const val SEARCH_DEBOUNCE_MS = 250L

val MONTH_LABELS = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
)

/** What the chips select. [month] is 1..12; with no [year] it means that month of the current year. */
data class SearchFilters(
    val year: Int? = null,
    val month: Int? = null,
    val categoryIds: Set<String> = emptySet(),
    val walletIds: Set<String> = emptySet(),
    val tagIds: Set<String> = emptySet(),
    val kinds: Set<EntryKind> = emptySet(),
    val memberUid: String? = null,
) {
    val isEmpty get() = this == SearchFilters()
}

data class FilterOption(val id: String, val label: String)

data class SearchUiState(
    val text: String = "",
    val filters: SearchFilters = SearchFilters(),
    /** Year chip options, from the data (newest first). */
    val years: List<Int> = emptyList(),
    val categories: List<FilterOption> = emptyList(),
    val wallets: List<FilterOption> = emptyList(),
    val tags: List<FilterOption> = emptyList(),
    val members: List<FilterOption> = emptyList(),
    val loading: Boolean = true,
    val sections: List<DaySection> = emptyList(),
    /** Spent and added over EVERY match (SQL), not over the loaded rows. Null until the first result. */
    val totals: MonthSummary? = null,
    val canLoadMore: Boolean = false,
    val categoryNames: Map<String, String> = emptyMap(),
    val walletNames: Map<String, String> = emptyMap(),
    /** The year a month chip without a year refers to. */
    val currentYear: Int = 0,
    val error: String? = null,
) {
    private fun label(options: List<FilterOption>, ids: Collection<String>) =
        ids.map { id -> options.firstOrNull { it.id == id }?.label ?: "" }.filter { it.isNotBlank() }.sorted()

    /** The date range chips as words, like "March 2026" or "2026". A month alone carries the current year. Null when neither is set. */
    val periodLabel: String?
        get() = when {
            filters.month != null && filters.year != null -> "${MONTH_LABELS[filters.month - 1]} ${filters.year}"
            // No year chosen: the query uses the current year (from the view model's clock), so say so.
            filters.month != null -> "${MONTH_LABELS[filters.month - 1]} $currentYear"
            filters.year != null -> filters.year.toString()
            else -> null
        }

    /** What was searched for, in words: the text, the period and each chosen filter. Empty when nothing is narrowed. */
    val criteria: List<String>
        get() = buildList {
            text.trim().takeIf { it.isNotEmpty() }?.let { add("\u201C$it\u201D") }
            periodLabel?.let { add(it) }
            addAll(label(categories, filters.categoryIds))
            addAll(label(wallets, filters.walletIds))
            addAll(label(tags, filters.tagIds).map { "#$it" })
            addAll(filters.kinds.map { kindLabel(it) }.sorted())
            filters.memberUid?.let { uid -> members.firstOrNull { it.id == uid }?.label?.let { add(it) } }
        }

    /** True when only the month/year chips narrow the list (Home's "Nothing in <Month>" case). */
    val onlyPeriod: Boolean
        get() = text.isBlank() && periodLabel != null &&
            filters.copy(year = null, month = null).isEmpty

    /** The heading and sentence of the empty state, naming what was searched. */
    val emptyMessage: Pair<String, String>
        get() {
            val period = periodLabel
            return when {
                onlyPeriod && period != null -> {
                    // Home's wording for a month alone: "Nothing in <Month>"; the sentence carries the year.
                    val title = if (filters.month != null && filters.year == null) MONTH_LABELS[filters.month - 1] else period
                    "Nothing in $title" to "No entries in $period yet."
                }
                criteria.isEmpty() -> "No entries yet" to "Entries you add show up here."
                else -> {
                    val searched = criteria.joinToString(", ")
                    (if (text.isNotBlank()) "Nothing found for \u201C${text.trim()}\u201D" else "Nothing found") to
                        "No entries match $searched. Try removing a filter."
                }
            }
        }
}

fun kindLabel(kind: EntryKind): String = when (kind) {
    EntryKind.EXPENSE -> "Expense"
    EntryKind.INCOME -> "Income"
    EntryKind.TRANSFER -> "Transfer"
    EntryKind.ADJUSTMENT -> "Adjustment"
}

/**
 * Search's state holder. The list is keyset-paged on (occurredAt, id) over the filtered set; the totals on top and each
 * day header's total are SQL over every match. Typing is debounced; a newer query cancels an older one, and a result
 * that is no longer current is dropped before it is published. The view model lives in the pushed-screen store, so
 * text, filters, loaded rows and scroll position survive opening an entry and coming back.
 */
class SearchViewModel(
    private val session: AccountSession,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val pageSize: Int = SEARCH_PAGE_SIZE,
    private val debounceMs: Long = SEARCH_DEBOUNCE_MS,
    /** What is already narrowed when the screen opens. */
    initial: SearchFilters = SearchFilters(),
    /** Test seam: runs at the start of every query, before it touches the database. */
    private val beforeQuery: suspend (EntryFilter) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(SearchUiState(filters = initial, currentYear = toOccurredDate(session.clock.nowMs(), zone).take(4).toInt()))
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private val text = MutableStateFlow("")
    private val filters = MutableStateFlow(initial)

    /** Where the list was scrolled to when the screen was left. */
    var scrollIndex = 0
    var scrollOffset = 0

    private val lock = Mutex()
    private var loaded: List<EntryEntity> = emptyList()
    private var exhausted = false
    private var activeFilter = EntryFilter()
    private var generation = 0L

    private val ledger get() = session.ledger

    init {
        viewModelScope.launch {
            launch { guarded { session.db.categoryDao().observeAll().collect { c -> _state.update { s ->
                s.copy(
                    categories = c.filter { it.sync.deletedAt == null }.sortedWith(compareBy({ it.sortOrder }, { it.name })).map { FilterOption(it.id, it.name) },
                    categoryNames = c.associate { it.id to it.name },
                )
            } } } }
            launch { guarded { session.db.walletDao().observeAll().collect { w -> _state.update { s ->
                s.copy(
                    wallets = w.filter { it.sync.deletedAt == null }.sortedWith(compareBy({ it.sortOrder }, { it.name })).map { FilterOption(it.id, it.name) },
                    walletNames = w.associate { it.id to it.name },
                )
            } } } }
            launch { guarded { session.db.tagDao().observeAll().collect { t -> _state.update { s ->
                s.copy(tags = t.filter { it.sync.deletedAt == null }.sortedBy { it.name }.map { FilterOption(it.id, it.name) })
            } } } }
            launch { guarded { session.db.memberDao().observeAll().collect { m -> _state.update { s ->
                s.copy(members = m.map { FilterOption(it.uid, it.displayName) })
            } } } }
            launch {
                guarded {
                    // Typing waits for a pause; clearing the box and every chip act at once.
                    val typed = text.debounce { if (it.isBlank()) 0L else debounceMs }
                    combine(typed, filters) { t, f -> t to f }.collectLatest { (t, f) ->
                        val filter = toEntryFilter(t, f)
                        val gen = lock.withLock { generation += 1; activeFilter = filter; loaded = emptyList(); exhausted = false; generation }
                        ledger.observeChanges().collectLatest { guarded { refresh(filter, gen) } }
                    }
                }
            }
        }
    }

    fun setText(value: String) {
        _state.update { it.copy(text = value) }
        text.value = value
    }

    fun setFilters(transform: (SearchFilters) -> SearchFilters) {
        val next = transform(filters.value)
        _state.update { it.copy(filters = next) }
        filters.value = next
    }

    /** Clears the text and every chip. */
    fun clearAll() {
        _state.update { it.copy(text = "", filters = SearchFilters()) }
        text.value = ""
        filters.value = SearchFilters()
    }

    fun loadMore() {
        viewModelScope.launch {
            guarded {
                lock.withLock {
                    val gen = generation
                    val filter = activeFilter
                    val last = loaded.lastOrNull() ?: return@withLock
                    if (exhausted) return@withLock
                    val page = ledger.searchPage(filter, last.occurredAt, last.id, pageSize)
                    if (gen != generation) return@withLock // the query changed while this page loaded
                    exhausted = page.size < pageSize
                    loaded = loaded + page
                    publish(filter, gen)
                }
            }
        }
    }

    private fun toEntryFilter(text: String, f: SearchFilters): EntryFilter {
        val year = f.year ?: _state.value.currentYear
        val range: Pair<String?, String?> = when {
            f.month != null -> monthRange("$year-${f.month.toString().padStart(2, '0')}")
            f.year != null -> "${f.year}-01-01" to "${f.year}-12-31"
            else -> null to null
        }
        return EntryFilter(
            fromDate = range.first, toDate = range.second,
            categoryIds = f.categoryIds, walletIds = f.walletIds, tagIds = f.tagIds, kinds = f.kinds,
            createdBy = f.memberUid, text = text,
        )
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = "Couldn't search your entries. Try again.") }
        }
    }

    /** Reloads the matches from the top (keeping as many rows as are on screen) and their totals. */
    private suspend fun refresh(filter: EntryFilter, gen: Long) = lock.withLock {
        if (gen != generation) return@withLock
        beforeQuery(filter)
        val want = maxOf(pageSize, loaded.size)
        val rows = ledger.searchPage(filter, Long.MAX_VALUE, MAX_ID, want)
        if (gen != generation) return@withLock
        loaded = rows
        exhausted = rows.size < want
        publish(filter, gen)
    }

    private suspend fun publish(filter: EntryFilter, gen: Long) {
        val now = session.clock.nowMs()
        val today = toOccurredDate(now, zone)
        val totals = ledger.searchTotals(filter)
        val dayTotals: Map<String, DayTotal> = ledger.searchDayTotals(filter, loaded.map { it.occurredDate }.distinct()).associateBy { it.date }
        val years = ledger.years()
        if (gen != generation) return // a newer query took over while this one was reading
        _state.update {
            it.copy(
                loading = false,
                years = years,
                sections = groupByDay(loaded, dayTotals, today),
                totals = totals,
                canLoadMore = !exhausted,
                error = null,
            )
        }
    }

    private companion object {
        const val MAX_ID = "\uFFFF"
    }
}
