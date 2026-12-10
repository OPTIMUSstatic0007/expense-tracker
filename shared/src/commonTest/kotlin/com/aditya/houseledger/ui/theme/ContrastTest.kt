package com.aditya.houseledger.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertTrue

class ContrastTest {
    private fun channel(c: Float): Double {
        val v = c.toDouble()
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(c: Color): Double =
        0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun check(name: String, c: HlColors) {
        val primary = contrast(c.textPrimary, c.background)
        val secondary = contrast(c.textSecondary, c.card)
        val income = contrast(c.income, c.card)
        val expense = contrast(c.expense, c.card)
        assertTrue(primary >= 4.5, "$name textPrimary on background $primary")
        assertTrue(secondary >= 4.5, "$name textSecondary on card $secondary")
        assertTrue(income >= 3.0, "$name income on card $income")
        assertTrue(expense >= 3.0, "$name expense on card $expense")
    }

    @Test
    fun textMeetsAa() {
        check("light", Tokens.Light)
        check("dark", Tokens.Dark)
    }
}
