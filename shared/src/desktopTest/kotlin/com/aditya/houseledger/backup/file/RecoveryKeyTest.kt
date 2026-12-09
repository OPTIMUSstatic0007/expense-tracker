package com.aditya.houseledger.backup.file

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RecoveryKeyTest {
    @Test
    fun generateMatchesFormat() {
        val re = Regex("^([0-9A-HJKMNP-TV-Z]{4}-){5}[0-9A-HJKMNP-TV-Z]{4}$")
        repeat(50) { assertTrue(re.matches(RecoveryKey.generate())) }
    }

    @Test
    fun generateIsRandom() {
        assertNotEquals(RecoveryKey.generate(), RecoveryKey.generate())
    }

    @Test
    fun normalizeMapsLookalikes() {
        assertEquals("AB00111X", RecoveryKey.normalize("ab0o-il1x"))
        assertEquals("AB00111X", RecoveryKey.normalize(" ab0o il1x "))
    }

    @Test
    fun generatedKeyIsValidAfterNormalize() {
        assertTrue(RecoveryKey.isValid(RecoveryKey.normalize(RecoveryKey.generate())))
    }

    @Test
    fun invalidKeysRejected() {
        assertFalse(RecoveryKey.isValid("U".repeat(24)))
        assertFalse(RecoveryKey.isValid("A".repeat(23)))
        assertFalse(RecoveryKey.isValid("A".repeat(25)))
    }
}
