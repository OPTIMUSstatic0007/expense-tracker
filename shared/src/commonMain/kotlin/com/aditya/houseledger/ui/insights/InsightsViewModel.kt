@file:OptIn(ExperimentalCoroutinesApi::class)

package com.aditya.houseledger.ui.insights

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.ledger.MonthTotal
import com.aditya.houseledger.money.monthRange
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.money.yearMonthOf
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.DAY_CHECK_MS
import com.aditya.houseledger.ui.todayFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** Everything shown for one month. [month] says which one, so a late result for another month is never drawn. */
data class InsightsData(
    val month: String,
    val spentPaise: Long,
    val addedPaise: Long,
    /** The six months ending at [month], oldest first. */
    val bars: List<MonthTotal>,
    val slices: List<Slice>,
    val changes: List<String>,
    /** "At this pace: ..." for the month in progress; null for every other month or when nothing was spent yet. */
    val forecastLine: String?,
    /** What the change lines compare with, like "November". */
    val previousMonthName: String,
) {
    /** True when the month has no spending and nothing added (transfers and adjustments do not count). */
    val isEmpty get() = spentPaise == 0L && addedPaise == 0L
}

data class InsightsUiState(
    /** The month on show, "YYYY-MM". */
    val month: String,
    /** The month today falls in; the newest month that can be shown. */
    val currentMonth: String,
    /** Years that can be picked, newest first. */
    val years: List<Int>,
    val loading: Boolean = true,
    /** The numbers; only trusted when `data.month == month`. */
    val data: InsightsData? = null,
    val error: String? = null,
) {
    /** The numbers for the month on show, or null while they load. */
    val shown: InsightsData? get() = data?.takeIf { it.month == month }
}

/**
 * Insights' state holder. Every figure is SQL over the whole table. A change to the entries reloads the month on
 * show; choosing another month cancels the load of the old one, and a result is published only if its month is still
 * the one chosen. The chosen month lives here, in the session's store, so it survives rotation.
 */
class InsightsViewModel(
    private val session: AccountSession,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    /** Test seam: runs at the start of every load, before it reads the database. */
    private val beforeLoad: suspend (month: String) -> Unit = {},
    private val dayCheckMs: Long = DAY_CHECK_MS,
) : ViewModel() {
    private var currentMonth = yearMonthOf(toOccurredDate(session.clock.nowMs(), zone))
    private val _state = MutableStateFlow(InsightsUiState(month = currentMonth, currentMonth = currentMonth, years = listOf(currentMonth.take(4).toInt())))
    val state: StateFlow<InsightsUiState> = _state.asStateFlow()

    private val selected = MutableStateFlow(currentMonth)
    private val retries = MutableStateFlow(0)
    private var names: Map<String, String> = emptyMap()

    private val ledger get() = session.ledger

    init {
        viewModelScope.launch {
            launch {
                guarded {
                    session.db.categoryDao().observeAll().collect { c ->
                        names = c.associate { it.id to it.name }
                        retries.update { it + 1 } // names changed: draw the month again
                    }
                }
            }
            launch { todayFlow(session.clock, zone, dayCheckMs).drop(1).collect(::dayChanged) }
            guarded {
                combine(selected, retries) { month, _ -> month }.collectLatest { month ->
                    ledger.observeChanges().collectLatest { guarded { load(month) } }
                }
            }
        }
    }

    /** Midnight passed: the pace line counts one more day, and a new month can be shown (at once if the old one was on show). */
    private fun dayChanged(today: String) {
        val before = currentMonth
        currentMonth = yearMonthOf(today)
        _state.update { it.copy(currentMonth = currentMonth) }
        if (currentMonth != before && selected.value == before) select(currentMonth) else retries.update { it + 1 }
    }

    /** Shows [month] ("YYYY-MM"). Months after the current one are ignored. */
    fun select(month: String) {
        val target = if (month > currentMonth) currentMonth else month
        if (target == selected.value) return
        selected.value = target
        _state.update { it.copy(month = target, loading = true, error = null) }
    }

    /** Tries again after a failed load. */
    fun retry() {
        _state.update { it.copy(loading = true, error = null) }
        retries.update { it + 1 }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = "Couldn't load your insights. Try again.") }
        }
    }

    private suspend fun load(month: String) {
        beforeLoad(month)
        val today = toOccurredDate(session.clock.nowMs(), zone)
        val previous = InsightsCalculator.shiftMonth(month, -1)
        val (from, to) = monthRange(month)
        val firstBar = InsightsCalculator.shiftMonth(month, -5)
        val summary = ledger.monthSummary(month)
        val spend = ledger.categorySpend(from, to)
        val (prevFrom, prevTo) = monthRange(previous)
        val prevSpend = ledger.categorySpend(prevFrom, prevTo)
        val totals = ledger.monthlyTotals(monthRange(firstBar).first, to)
        val years = ledger.years()
        // Spent so far this month, up to and including today, for the pace line.
        val soFar = if (yearMonthOf(today) == month) ledger.rangeSummary(from, today).spentPaise else 0L
        if (month != selected.value) return // another month was chosen while this one loaded
        val prevName = InsightsCalculator.monthName(previous)
        val forecast = InsightsCalculator.forecast(soFar, LocalDate.parse(today), month)?.takeIf { it > 0 }
        val data = InsightsData(
            month = month,
            spentPaise = summary.spentPaise,
            addedPaise = summary.addedPaise,
            bars = InsightsCalculator.sixMonths(month, totals),
            slices = InsightsCalculator.donut(spend, names),
            changes = InsightsCalculator.changes(spend, prevSpend, names, prevName),
            forecastLine = forecast?.let { InsightsCalculator.forecastLine(it, month) },
            previousMonthName = prevName,
        )
        _state.update {
            if (it.month != month) it
            else it.copy(loading = false, data = data, error = null, years = (years + currentMonth.take(4).toInt()).distinct().sortedDescending())
        }
    }
}
