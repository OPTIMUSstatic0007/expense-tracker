package com.aditya.houseledger.ui.insights

import com.aditya.houseledger.ledger.CategoryTotal
import com.aditya.houseledger.ledger.MonthTotal
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.money.yearMonthOf
import com.aditya.houseledger.ui.home.MONTH_NAMES
import com.aditya.houseledger.ui.search.MONTH_LABELS
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.math.roundToInt

/** One donut slice. [fraction] (0..1) only sizes the arc; every money figure stays in [paise]. */
data class Slice(val label: String, val paise: Long, val fraction: Float) {
    /** Share of the month's spending, rounded to a whole percent, for the legend and screen readers. */
    val percent: Int get() = (fraction * 100f).roundToInt()
}

/**
 * Pure rules behind the Insights screen. Money is `Long` paise throughout and all rounding is integer, half up.
 * Spend means expenses only (the SQL already leaves out transfers, adjustments and deleted entries).
 */
object InsightsCalculator {
    const val DONUT_SLICES = 5
    const val OTHER_LABEL = "Other"
    const val UNKNOWN_CATEGORY = "Another category"

    /** A change must be at least this many paise (₹500) and at least [MIN_PERCENT] percent to be mentioned. */
    const val MIN_CHANGE_PAISE = 50_000L
    const val MIN_PERCENT = 10L
    const val MAX_CHANGE_LINES = 3

    /** "YYYY-MM" shifted by [delta] months (negative goes back). */
    fun shiftMonth(yearMonth: String, delta: Int): String =
        yearMonthOf(LocalDate.parse("$yearMonth-01").plus(DatePeriod(months = delta)).toString())

    /** The six months ending at [endMonth], oldest first. A month with no entries is filled with zeros. */
    fun sixMonths(endMonth: String, totals: List<MonthTotal>): List<MonthTotal> {
        val byMonth = totals.associateBy { it.yearMonth }
        return (-5..0).map { back ->
            val month = shiftMonth(endMonth, back)
            byMonth[month] ?: MonthTotal(month, 0, 0)
        }
    }

    /**
     * The five biggest spending categories by spend, everything else summed into "Other". Empty when nothing was
     * spent. [names] maps category id to its name; an id without a name reads "Another category".
     */
    fun donut(spend: List<CategoryTotal>, names: Map<String, String>): List<Slice> {
        val positive = spend.filter { it.totalPaise > 0 }
        if (positive.isEmpty()) return emptyList()
        val total = positive.sumOf { it.totalPaise }
        val sorted = positive.sortedWith(compareByDescending<CategoryTotal> { it.totalPaise }.thenBy { names[it.categoryId] ?: UNKNOWN_CATEGORY })
        val top = sorted.take(DONUT_SLICES)
        val rest = sorted.drop(DONUT_SLICES).sumOf { it.totalPaise }
        fun slice(label: String, paise: Long) = Slice(label, paise, (paise.toDouble() / total.toDouble()).toFloat())
        return top.map { slice(names[it.categoryId] ?: UNKNOWN_CATEGORY, it.totalPaise) } +
            if (rest > 0) listOf(slice(OTHER_LABEL, rest)) else emptyList()
    }

    /**
     * Plain-language lines for categories whose spend moved by at least 10 percent and at least ₹500 against the
     * previous month, biggest rupee change first, at most three. A category with no spend last month and some now
     * reads "New this month: Medical ₹1,200"; a zero previous month never produces a percentage.
     */
    fun changes(
        current: List<CategoryTotal>,
        previous: List<CategoryTotal>,
        names: Map<String, String>,
        prevMonthName: String,
    ): List<String> {
        val currentBy = current.associate { it.categoryId to it.totalPaise }
        val previousBy = previous.associate { it.categoryId to it.totalPaise }
        return (currentBy.keys + previousBy.keys)
            .map { id -> Change(names[id] ?: UNKNOWN_CATEGORY, currentBy[id] ?: 0L, previousBy[id] ?: 0L) }
            .filter { it.size >= MIN_CHANGE_PAISE && it.size >= minPercentPaise(it.before) }
            .sortedWith(compareByDescending<Change> { it.size }.thenBy { it.name })
            .take(MAX_CHANGE_LINES)
            .map { c ->
                when {
                    c.before == 0L -> "New this month: ${c.name} ${formatInr(c.current)}"
                    c.delta > 0 -> "${c.name} up ${roundedPercent(c.size, c.before)}% vs $prevMonthName"
                    else -> "${c.name} down ${roundedPercent(c.size, c.before)}% vs $prevMonthName"
                }
            }
    }

    private data class Change(val name: String, val current: Long, val before: Long) {
        val delta get() = current - before
        val size get() = if (delta < 0) -delta else delta
    }

    /** Smallest change, in paise, that is [MIN_PERCENT] percent of [base] (rounded up, so no overflow and no float). */
    private fun minPercentPaise(base: Long): Long = base / MIN_PERCENT + if (base % MIN_PERCENT != 0L) 1 else 0

    /** [part] as a whole percent of [base] (> 0), half up, in integers. */
    private fun roundedPercent(part: Long, base: Long): Long =
        (part / base) * 100 + ((part % base) * 100 + base / 2) / base

    /**
     * Where the month is heading at its current pace: [spentSoFar] divided by the days elapsed (today counts, so
     * day 1 works), times the days in the month, rounded to the nearest paisa. Null unless [month] ("YYYY-MM") is
     * the month [today] falls in.
     */
    fun forecast(spentSoFar: Long, today: LocalDate, month: String): Long? {
        if (yearMonthOf(today.toString()) != month) return null
        val elapsed = today.day.toLong()
        val inMonth = daysInMonth(month).toLong()
        if (spentSoFar <= 0) return 0
        val whole = spentSoFar / elapsed
        val rest = spentSoFar % elapsed
        if (whole > Long.MAX_VALUE / inMonth) return Long.MAX_VALUE
        return whole * inMonth + (rest * inMonth + elapsed / 2) / elapsed
    }

    fun daysInMonth(month: String): Int {
        val first = LocalDate.parse("$month-01")
        return first.plus(DatePeriod(months = 1)).toEpochDays().minus(first.toEpochDays()).toInt()
    }

    /** "At this pace: ₹38,400 by 31 Dec". */
    fun forecastLine(paise: Long, month: String): String {
        val monthNumber = month.substring(5, 7).toInt()
        val shortName = MONTH_NAMES.getValue(kotlinx.datetime.Month(monthNumber))
        return "At this pace: ${formatInr(paise)} by ${daysInMonth(month)} $shortName"
    }

    /** "November" for "2026-11". */
    fun monthName(month: String): String = MONTH_LABELS[month.substring(5, 7).toInt() - 1]

    /** "November 2026". */
    fun monthTitle(month: String): String = "${monthName(month)} ${month.take(4)}"
}
