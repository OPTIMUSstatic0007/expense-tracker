package com.aditya.houseledger.sync

import kotlin.test.Test
import kotlin.test.assertEquals

class BackoffTest {
    @Test
    fun backoffTable() {
        assertEquals(30_000L, Backoff.delayAfter(1))
        assertEquals(120_000L, Backoff.delayAfter(2))
        assertEquals(600_000L, Backoff.delayAfter(3))
        assertEquals(3_600_000L, Backoff.delayAfter(4))
        assertEquals(3_600_000L, Backoff.delayAfter(5))
        assertEquals(3_600_000L, Backoff.delayAfter(500))
    }
}
