package com.aditya.houseledger.ui.add

import com.aditya.houseledger.money.groupIndian

sealed interface PadKey {
    data class Digit(val value: Int) : PadKey {
        init { require(value in 0..9) { "Digit out of range: $value" } }
    }
    data object Dot : PadKey
    data object Backspace : PadKey
}

const val MAX_WHOLE_DIGITS = 11
private const val MAX_DECIMALS = 2

/**
 * The amount being typed on the sheet's own number pad. Only the typed text is stored; paise are built from its
 * digits with Long arithmetic, so there is no floating point anywhere and the value can never jump.
 */
data class AmountInput(val text: String = "") {
    private val whole get() = text.substringBefore('.')
    private val hasDot get() = '.' in text

    fun press(key: PadKey): AmountInput = when (key) {
        is PadKey.Digit -> pressDigit(key.value)
        PadKey.Dot -> when {
            hasDot -> this
            text.isEmpty() -> AmountInput("0.")
            else -> AmountInput("$text.")
        }
        PadKey.Backspace -> AmountInput(text.dropLast(1))
    }

    private fun pressDigit(d: Int): AmountInput {
        val c = '0' + d
        return when {
            hasDot -> if (text.substringAfter('.').length >= MAX_DECIMALS) this else AmountInput(text + c)
            text == "0" -> AmountInput(c.toString()) // "007" collapses to "7"; "00" stays "0"
            text.length >= MAX_WHOLE_DIGITS -> this
            else -> AmountInput(text + c)
        }
    }

    /** Exact paise; empty or "0." is 0. At most 11 whole digits, so it always fits a Long. */
    val paise: Long
        get() {
            val rupees = whole.ifEmpty { "0" }.toLong()
            val fraction = text.substringAfter('.', "").padEnd(MAX_DECIMALS, '0').toLong()
            return rupees * 100 + fraction
        }

    /** What the sheet shows while typing: en-IN grouping, the typed dot and decimals kept, no currency symbol. */
    val display: String
        get() {
            val grouped = groupIndian(whole.ifEmpty { "0" })
            return if (hasDot) "$grouped.${text.substringAfter('.')}" else grouped
        }

    companion object {
        /** The input that shows [paise] (a non-negative amount), for editing an existing entry. */
        fun ofPaise(paise: Long): AmountInput {
            require(paise >= 0) { "Amount cannot be negative" }
            if (paise == 0L) return AmountInput()
            val rupees = paise / 100
            val fraction = (paise % 100).toString().padStart(2, '0').trimEnd('0')
            return AmountInput(if (fraction.isEmpty()) "$rupees" else "$rupees.$fraction")
        }
    }
}
