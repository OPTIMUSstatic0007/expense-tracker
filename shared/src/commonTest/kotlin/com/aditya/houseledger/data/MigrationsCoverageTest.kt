package com.aditya.houseledger.data

import kotlin.test.Test
import kotlin.test.assertEquals

class MigrationsCoverageTest {
    @Test
    fun migrationsAreContiguous() {
        for (n in 1 until HouseLedgerDatabase.VERSION) {
            val matching = HouseLedgerDatabase.ALL_MIGRATIONS.filter { it.startVersion == n && it.endVersion == n + 1 }
            assertEquals(1, matching.size, "expected exactly one migration $n -> ${n + 1}")
        }
    }
}
