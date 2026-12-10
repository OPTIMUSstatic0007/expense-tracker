package com.aditya.houseledger.ui.add

import kotlin.test.Test
import kotlin.test.assertEquals

class AmountInputTest {
    private fun type(vararg keys: PadKey): AmountInput = keys.fold(AmountInput()) { a, k -> a.press(k) }
    private fun digits(s: String): Array<PadKey> = s.map { if (it == '.') PadKey.Dot else PadKey.Digit(it - '0') }.toTypedArray()

    @Test fun numberPadEdgeCases() {
        val d = PadKey.Dot
        type(PadKey.Digit(1), d, d, PadKey.Digit(5)).also { assertEquals("1.5", it.text); assertEquals(150L, it.paise) }
        type(*digits("1.239")).also { assertEquals("1.23", it.text); assertEquals(123L, it.paise) }
        type(*digits("007")).also { assertEquals("7", it.text); assertEquals(700L, it.paise) }
        type(*digits("12.5"), PadKey.Backspace, PadKey.Backspace).also { assertEquals("12", it.text); assertEquals(1200L, it.paise) }
        type(*digits("1234567890123")).also { assertEquals("12345678901", it.text); assertEquals(1_234_567_890_100L, it.paise) }
        type(d).also { assertEquals("0.", it.text); assertEquals(0L, it.paise) }
        // Decimals still work after the 11-digit cap, and the cap never lets the value jump.
        type(*digits("99999999999.99")).also { assertEquals(9_999_999_999_999L, it.paise) }
        type(*digits("99999999999"), PadKey.Digit(9)).also { assertEquals(9_999_999_999_900L, it.paise) }
        // "0" then "0" stays "0"; backspace on empty stays empty; "0." backspace gives "0".
        assertEquals("0", type(*digits("00")).text)
        assertEquals("", type(PadKey.Backspace).text)
        assertEquals("0", type(d, PadKey.Backspace).text)
        // One decimal digit means tenths, never hundredths.
        assertEquals(1050L, type(*digits("10.5")).paise)
        assertEquals(1005L, type(*digits("10.05")).paise)
        assertEquals(0L, AmountInput().paise)
    }

    @Test fun displayGroupsIndianWhileTyping() {
        assertEquals("0", AmountInput().display)
        assertEquals("1,23,456", type(*digits("123456")).display)
        assertEquals("1,23,456.", type(*digits("123456.")).display)
        assertEquals("1,23,456.5", type(*digits("123456.5")).display)
        assertEquals("0.", type(PadKey.Dot).display)
        assertEquals("99,99,99,99,999", type(*digits("99999999999")).display)
    }

    @Test fun fromPaiseRoundTrips() {
        listOf(0L, 5L, 50L, 100L, 84500L, 84550L, 84505L, 1_234_567_890_123L).forEach {
            assertEquals(it, AmountInput.ofPaise(it).paise)
        }
        assertEquals("845.5", AmountInput.ofPaise(84550).text)
        assertEquals("845.05", AmountInput.ofPaise(84505).text)
        assertEquals("845", AmountInput.ofPaise(84500).text)
        assertEquals("", AmountInput.ofPaise(0).text)
    }
}
