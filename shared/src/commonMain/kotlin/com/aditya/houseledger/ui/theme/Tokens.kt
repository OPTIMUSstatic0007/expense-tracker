package com.aditya.houseledger.ui.theme

import androidx.compose.ui.graphics.Color

data class HlColors(
    val background: Color,
    val surface: Color,
    val card: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accent: Color,
    val income: Color,
    val expense: Color,
    val budgetTrack: Color,
    val budgetFill: Color,
    val syncOk: Color,
    val syncPending: Color,
    val syncFailed: Color,
    val balanceGradientStart: Color,
    val balanceGradientEnd: Color,
)

/** Light = style A (calm, tinted), Dark = style B (pure black, glowing green), from visual-style.html. */
object Tokens {
    val Light = HlColors(
        background = Color(0xFFF6F7FB),
        surface = Color(0xFFFFFFFF),
        card = Color(0xFFFFFFFF),
        textPrimary = Color(0xFF1B1C22),
        textSecondary = Color(0xFF5A5E6B),
        accent = Color(0xFF3A5BD9),
        income = Color(0xFF16A34A),
        expense = Color(0xFFD14343),
        budgetTrack = Color(0xFFE8EAF3),
        budgetFill = Color(0xFFF59E0B),
        syncOk = Color(0xFF16A34A),
        syncPending = Color(0xFFD97706),
        syncFailed = Color(0xFFD14343),
        balanceGradientStart = Color(0xFF3A5BD9),
        balanceGradientEnd = Color(0xFF6D4FD8),
    )

    val Dark = HlColors(
        background = Color(0xFF000000),
        surface = Color(0xFF0A0A0A),
        card = Color(0xFF0D0D0D),
        textPrimary = Color(0xFFF2F2F2),
        textSecondary = Color(0xFFA3A3A3),
        accent = Color(0xFF22C55E),
        income = Color(0xFF7EF0B0),
        expense = Color(0xFFFF6B6B),
        budgetTrack = Color(0xFF1D1D1D),
        budgetFill = Color(0xFFFB923C),
        syncOk = Color(0xFF22C55E),
        syncPending = Color(0xFFFACC15),
        syncFailed = Color(0xFFFF6B6B),
        balanceGradientStart = Color(0xFF1F3B2F),
        balanceGradientEnd = Color(0xFF0B0B0B),
    )
}
