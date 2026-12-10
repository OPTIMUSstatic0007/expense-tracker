package com.aditya.houseledger.money

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MoneyTest {
    @Test fun formatsIndianGroupingAndDropsZeroPaise() {
        assertEquals("₹845", formatInr(84_500))
        assertEquals("₹24,860.50", formatInr(2_486_050))
        assertEquals("₹1,23,456", formatInr(12_345_600))
        assertEquals("₹1,00,00,000.05", formatInr(1_000_000_005))
        assertEquals("₹0", formatInr(0))
        assertEquals("\u2212₹845", formatInr(-84_500)) // U+2212 minus, as in the mockups
        assertEquals("+₹42,000", formatInr(4_200_000, showPlus = true))
    }

    @Test fun parsesUserInput() {
        assertEquals(84_500L, parseRupeesToPaise("845"))
        assertEquals(84_550L, parseRupeesToPaise("845.5"))
        assertEquals(123_456_00L, parseRupeesToPaise("1,23,456"))
        assertNull(parseRupeesToPaise("845.555"))
        assertNull(parseRupeesToPaise("abc"))
        assertNull(parseRupeesToPaise(""))
    }

    @Test fun tiesRoundUp() {
        assertEquals(13L, legacyRupeesToPaise(0.125))
        assertEquals(30L, legacyRupeesToPaise(0.1 + 0.2))
    }

    @Test fun legacyDoublesBecomeExactPaise() { // Review Focus 1
        assertEquals(30L, legacyRupeesToPaise(0.1 + 0.2))
        assertEquals(1_999L, legacyRupeesToPaise(19.99))
        assertEquals(134_000L, legacyRupeesToPaise(1339.9999999))
        assertEquals(84_500L, legacyRupeesToPaise(845.0))
    }
}
