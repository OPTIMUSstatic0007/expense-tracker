package com.aditya.houseledger.money

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals

class LocalDatesTest { // Review Focus 2
    @Test fun occurredDateUsesGivenZone() {
        val ms = 1_796_841_000_000L // 2026-12-09T18:30:00Z = 2026-12-10 00:00 IST
        assertEquals("2026-12-10", toOccurredDate(ms, TimeZone.of("Asia/Kolkata")))
        assertEquals("2026-12-09", toOccurredDate(ms, TimeZone.UTC))
        assertEquals("2026-12-09", toOccurredDate(ms - 1_800_000, TimeZone.of("Asia/Kolkata"))) // 23:30 IST
    }

    @Test fun monthHelpers() {
        assertEquals("2026-12", yearMonthOf("2026-12-10"))
        assertEquals("2028-02-01" to "2028-02-29", monthRange("2028-02"))
    }
}
