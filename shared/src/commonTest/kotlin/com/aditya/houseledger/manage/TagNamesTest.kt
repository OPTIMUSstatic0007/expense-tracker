package com.aditya.houseledger.manage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TagNamesTest {
    @Test fun normalises() {
        assertEquals("trip", TagNames.normalise("#Trip "))
        assertEquals("goa-trip", TagNames.normalise("goa trip"))
        assertEquals("दिवाली", TagNames.normalise("दिवाली"))
        assertEquals("a-b", TagNames.normalise("a  b"))
        assertNull(TagNames.normalise("###"))
        assertNull(TagNames.normalise(" - "))
    }

    @Test fun matchesNamesStoredBeforeTheyWereTidied() {
        assertTrue(TagNames.same("Goa trip", "goa-trip"))
        assertTrue(TagNames.same("Diwali", "#diwali"))
        assertFalse(TagNames.same("#", "##"))
    }

    @Test fun movingSwapsNeighboursAndStopsAtTheEnds() {
        val ids = listOf("a", "b", "c")
        assertEquals(listOf("b", "a", "c"), moved(ids, "b", up = true))
        assertEquals(listOf("a", "c", "b"), moved(ids, "b", up = false))
        assertNull(moved(ids, "a", up = true))
        assertNull(moved(ids, "c", up = false))
        assertNull(moved(ids, "x", up = true))
    }
}
