package com.aditya.houseledger.money

import kotlin.math.roundToLong

private const val MINUS = "\u2212"
private val RUPEES_INPUT = Regex("""\d+(\.\d{1,2})?""")

/** Formats [paise] as Indian-grouped rupees, e.g. 2486050 -> "₹24,860.50". Paise are shown only when non-zero. */
fun formatInr(paise: Long, showPlus: Boolean = false): String {
    val digits = paise.toString().removePrefix("-") // avoids overflow on Long.MIN_VALUE
    val padded = digits.padStart(3, '0')
    val rupees = padded.dropLast(2)
    val fraction = padded.takeLast(2)
    val grouped = groupIndian(rupees)
    val body = if (fraction == "00") "₹$grouped" else "₹$grouped.$fraction"
    return when {
        paise < 0 -> MINUS + body
        showPlus && paise > 0 -> "+$body"
        else -> body
    }
}

internal fun groupIndian(rupees: String): String {
    if (rupees.length <= 3) return rupees
    val head = rupees.dropLast(3)
    val tail = rupees.takeLast(3)
    val pairs = head.reversed().chunked(2).joinToString(",").reversed()
    return "$pairs,$tail"
}

/** Parses user-typed rupees ("1,23,456", "845.5") into paise. Returns null for anything invalid. Long arithmetic only. */
fun parseRupeesToPaise(text: String): Long? {
    val cleaned = text.filterNot { it == ',' || it.isWhitespace() }
    if (!RUPEES_INPUT.matches(cleaned)) return null
    val whole = cleaned.substringBefore('.')
    val fraction = cleaned.substringAfter('.', "").padEnd(2, '0')
    val rupees = whole.toLongOrNull() ?: return null
    if (rupees > (Long.MAX_VALUE - 99) / 100) return null
    return rupees * 100 + fraction.toLong()
}

/**
 * Converts a legacy Double rupee amount to exact paise, absorbing floating-point noise. Ties round up
 * (0.125 rupees is 13 paise); legacy amounts are positive, so "up" and "away from zero" agree.
 */
fun legacyRupeesToPaise(amount: Double): Long = (amount * 100).roundToLong()
