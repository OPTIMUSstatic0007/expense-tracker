package com.aditya.houseledger.household

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InviteCodesTest {
    @Test
    fun codesAreSixCharactersFromTheAlphabet() {
        val random = Random(7)
        val codes = List(10_000) { InviteCodes.generate(random::nextInt) }
        assertTrue(codes.all { c -> c.length == 6 && c.all { it in InviteCodes.ALPHABET } })
        assertEquals(InviteCodes.ALPHABET.toSet(), codes.flatMap { it.toList() }.toSet())
        assertTrue("01OI".none { it in InviteCodes.ALPHABET })
    }

    @Test
    fun typedCodesAreCleanedUpOrRefused() {
        assertEquals("AB3X9K", InviteCodes.normalise("ab3-x9k"))
        assertEquals("AB3X9K", InviteCodes.normalise("  AB3 X9K "))
        assertNull(InviteCodes.normalise("AB0X9K"))
        assertNull(InviteCodes.normalise("AB3X9"))
        assertNull(InviteCodes.normalise("AB3X9KK"))
        assertNull(InviteCodes.normalise(""))
    }
}
