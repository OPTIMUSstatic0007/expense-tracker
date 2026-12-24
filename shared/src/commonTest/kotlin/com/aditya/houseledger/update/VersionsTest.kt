package com.aditya.houseledger.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VersionsTest {
    @Test
    fun newerComesAfterOlder() {
        for ((newer, older) in listOf("2.0.1" to "2.0.0", "v2.1.0" to "2.0.9", "2.0.0" to "2.0.0-beta1", "2.0.0-beta2" to "2.0.0-beta1", "2.0.0-beta10" to "2.0.0-beta9", "2.10.0" to "2.9.0", "2.0.1-beta1" to "2.0.0")) {
            assertTrue(Versions.compare(newer, older) > 0, "$newer > $older")
            assertTrue(Versions.compare(older, newer) < 0, "$older < $newer")
        }
    }

    @Test
    fun theSameVersionWrittenDifferently() {
        assertEquals(0, Versions.compare("2.0.0", "v2.0.0"))
        assertEquals(0, Versions.compare("2.0", "2.0.0"))
    }
}
