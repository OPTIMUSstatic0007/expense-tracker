package com.aditya.houseledger.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClockTest {
    @Test
    fun uuidGeneratorProducesDistinctLowercaseIds() {
        val ids = List(1000) { UuidGenerator.newId() }
        assertEquals(1000, ids.toSet().size)
        val pattern = Regex("^[0-9a-f-]{36}$")
        assertTrue(ids.all { pattern.matches(it) })
    }
}
