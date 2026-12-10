package com.aditya.houseledger.sync

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConflictRuleTest {
    @Test
    fun conflictRule() {
        assertTrue(ConflictRule.remoteWins(200, "a", 100, "z"))
        assertFalse(ConflictRule.remoteWins(100, "z", 200, "a"))
        assertTrue(ConflictRule.remoteWins(100, "b", 100, "a"))
        assertFalse(ConflictRule.remoteWins(100, "a", 100, "b"))
        assertFalse(ConflictRule.remoteWins(100, "a", 100, "a"))
    }
}
