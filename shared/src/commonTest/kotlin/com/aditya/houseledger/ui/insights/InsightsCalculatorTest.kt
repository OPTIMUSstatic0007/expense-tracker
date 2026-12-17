package com.aditya.houseledger.ui.insights

import androidx.compose.ui.graphics.Color
import com.aditya.houseledger.ledger.CategoryTotal
import com.aditya.houseledger.ledger.MonthTotal
import com.aditya.houseledger.ui.theme.Tokens
import kotlinx.datetime.LocalDate
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InsightsCalculatorTest {
    private val names = mapOf("g" to "Groceries", "r" to "Rent", "m" to "Medical", "e" to "Electricity", "f" to "Fuel", "t" to "Travel", "x" to "Gifts")
    private fun ct(id: String, rupees: Long) = CategoryTotal(id, rupees * 100)
    private fun changes(cur: List<CategoryTotal>, prev: List<CategoryTotal>) = InsightsCalculator.changes(cur, prev, names, "November")

    // ---- Review Focus 4 ----

    @Test fun insightsEdgeCases() {
        // Previous month 0: a "New this month" line, never a percentage.
        assertEquals(listOf("New this month: Medical ₹1,200"), changes(listOf(ct("m", 1200)), emptyList()))
        assertTrue(changes(listOf(ct("m", 1200)), emptyList()).none { it.contains("%") || it.contains("∞") })
        // Both zero: nothing to say.
        assertEquals(emptyList(), changes(emptyList(), emptyList()))
        // A month of only transfers and adjustments has no category spend (the SQL leaves them out): no lines, empty donut.
        assertEquals(emptyList(), changes(emptyList(), emptyList()))
        assertEquals(emptyList(), InsightsCalculator.donut(emptyList(), names))
        assertEquals(emptyList(), InsightsCalculator.donut(listOf(CategoryTotal("g", 0)), names))
        // Day 1 of the month: spent x days in the month.
        assertEquals(31 * 1_234_50L, InsightsCalculator.forecast(1_234_50, LocalDate(2026, 12, 1), "2026-12"))
        assertEquals(30 * 99_99L, InsightsCalculator.forecast(99_99, LocalDate(2026, 11, 1), "2026-11"))
    }

    @Test fun categoryThatDroppedToNothingReadsAsDown() {
        assertEquals(listOf("Rent down 100% vs November"), changes(emptyList(), listOf(ct("r", 10_000))))
    }

    // ---- changes ----

    @Test fun changeThresholds() {
        // +9% (and +₹450): below 10%.
        assertEquals(emptyList(), changes(listOf(ct("g", 5_450)), listOf(ct("g", 5_000))))
        // +₹400 on a small base is +40% but under ₹500.
        assertEquals(emptyList(), changes(listOf(ct("g", 1_400)), listOf(ct("g", 1_000))))
        // Exactly 10% and exactly ₹500 counts.
        assertEquals(listOf("Groceries up 10% vs November"), changes(listOf(ct("g", 5_500)), listOf(ct("g", 5_000))))
        // +18% and +₹900.
        assertEquals(listOf("Groceries up 18% vs November"), changes(listOf(ct("g", 5_900)), listOf(ct("g", 5_000))))
        // Down.
        assertEquals(listOf("Rent down 12% vs November"), changes(listOf(ct("r", 17_600)), listOf(ct("r", 20_000))))
        // A small new category is below the rupee floor.
        assertEquals(emptyList(), changes(listOf(ct("m", 300)), emptyList()))
    }

    @Test fun changesAreLargestFirstAndCappedAtThree() {
        val cur = listOf(ct("g", 6_000), ct("r", 30_000), ct("m", 2_000), ct("e", 9_000), ct("f", 4_000))
        val prev = listOf(ct("g", 5_000), ct("r", 20_000), ct("e", 6_000), ct("f", 3_000))
        assertEquals(
            listOf("Rent up 50% vs November", "Electricity up 50% vs November", "New this month: Medical ₹2,000"),
            changes(cur, prev),
        )
    }

    @Test fun percentRoundsHalfUpInIntegers() {
        // 1 paisa short of 12.5% rounds down to 12, exactly 12.5% rounds up to 13.
        assertEquals(listOf("Groceries up 13% vs November"), changes(listOf(CategoryTotal("g", 900_000)), listOf(CategoryTotal("g", 800_000))))
        assertEquals(listOf("Groceries up 12% vs November"), changes(listOf(CategoryTotal("g", 899_999)), listOf(CategoryTotal("g", 800_000))))
    }

    // ---- donut ----

    @Test fun donutGroupsOther() {
        val spend = listOf(ct("g", 100), ct("r", 600), ct("m", 50), ct("e", 200), ct("f", 30), ct("t", 20), ct("x", 10))
        val slices = InsightsCalculator.donut(spend, names)
        assertEquals(listOf("Rent", "Electricity", "Groceries", "Medical", "Fuel", "Other"), slices.map { it.label })
        assertEquals(20L * 100 + 10 * 100, slices.last().paise)
        assertEquals(1010L * 100, slices.sumOf { it.paise })
        assertEquals(59, slices.first().percent) // 600 of 1010 is 59.4%
        assertTrue(kotlin.math.abs(slices.sumOf { it.fraction.toDouble() } - 1.0) < 1e-4)
        // Five or fewer categories: no "Other".
        assertEquals(listOf("Rent", "Groceries"), InsightsCalculator.donut(listOf(ct("g", 100), ct("r", 600)), names).map { it.label })
        // A category that is literally exactly sixth still folds into Other.
        assertEquals("Other", InsightsCalculator.donut(spend.take(6), names).last().label)
    }

    @Test fun donutNamesAnUnknownCategorySafely() {
        assertEquals("Another category", InsightsCalculator.donut(listOf(ct("zzz", 10)), names).single().label)
    }

    // ---- six months ----

    @Test fun sixMonthsFillsGaps() {
        val out = InsightsCalculator.sixMonths(
            "2026-02",
            listOf(MonthTotal("2026-02", 500, 0), MonthTotal("2025-11", 300, 900), MonthTotal("2024-01", 1, 1)),
        )
        assertEquals(listOf("2025-09", "2025-10", "2025-11", "2025-12", "2026-01", "2026-02"), out.map { it.yearMonth })
        assertEquals(listOf(0L, 0L, 300L, 0L, 0L, 500L), out.map { it.spentPaise })
        assertEquals(900L, out[2].addedPaise)
    }

    // ---- forecast ----

    @Test fun forecastIsIntegerPaceForTheCurrentMonthOnly() {
        // 10,000 spent by day 10 of a 31-day month: 31,000.
        assertEquals(31_000_00L, InsightsCalculator.forecast(10_000_00, LocalDate(2026, 12, 10), "2026-12"))
        // Not the current month: nothing.
        assertNull(InsightsCalculator.forecast(10_000_00, LocalDate(2026, 12, 10), "2026-11"))
        assertNull(InsightsCalculator.forecast(10_000_00, LocalDate(2026, 12, 10), "2027-12"))
        // Rounds to the nearest paisa: 100 paise over 3 days in a 31-day month is 1033.33 -> 1033.
        assertEquals(1033L, InsightsCalculator.forecast(100, LocalDate(2026, 12, 3), "2026-12"))
        assertEquals(1044L, InsightsCalculator.forecast(101, LocalDate(2026, 12, 3), "2026-12")) // 1043.67
    }

    @Test fun forecastDoesNotOverflow() {
        assertEquals(Long.MAX_VALUE, InsightsCalculator.forecast(Long.MAX_VALUE, LocalDate(2026, 12, 1), "2026-12"))
        assertEquals(0L, InsightsCalculator.forecast(0, LocalDate(2026, 12, 9), "2026-12"))
    }

    @Test fun forecastLineWording() {
        assertEquals("At this pace: ₹38,400 by 31 Dec", InsightsCalculator.forecastLine(38_400_00, "2026-12"))
        assertEquals("At this pace: ₹1,000 by 28 Feb", InsightsCalculator.forecastLine(1_000_00, "2027-02"))
        assertEquals(29, InsightsCalculator.daysInMonth("2028-02"))
    }

    @Test fun compactAmounts() {
        assertEquals("₹0", compactInr(0))
        assertEquals("₹999", compactInr(99_999))
        assertEquals("₹1k", compactInr(100_000))
        assertEquals("₹12.4k", compactInr(12_450_00))
        assertEquals("₹1.2L", compactInr(1_25_000_00))
        assertEquals("₹3.4Cr", compactInr(3_45_00_000_00))
    }

    // ---- colours ----

    private fun lum(c: Color): Double {
        fun ch(v: Float): Double = v.toDouble().let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
    }
    private fun contrast(a: Color, b: Color) = (maxOf(lum(a), lum(b)) + 0.05) / (minOf(lum(a), lum(b)) + 0.05)

    @Test fun chartColoursHoldContrastInBothThemes() {
        listOf("light" to (ChartColors.Light to Tokens.Light), "dark" to (ChartColors.Dark to Tokens.Dark)).forEach { (name, p) ->
            val (palette, tokens) = p
            palette.forEachIndexed { i, c ->
                assertTrue(contrast(c, tokens.background) >= 3.0, "$name slice $i on background ${contrast(c, tokens.background)}")
                assertTrue(contrast(c, tokens.card) >= 3.0, "$name slice $i on card ${contrast(c, tokens.card)}")
            }
            assertTrue(contrast(tokens.accent, tokens.card) >= 3.0, "$name selected bar")
            assertTrue(contrast(tokens.textSecondary, tokens.card) >= 3.0, "$name other bars")
            // Neighbouring slices differ enough to tell apart.
            assertEquals(palette.size, palette.toSet().size)
        }
    }
}
