package com.aditya.houseledger.ui.home

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.ledger.DayTotal
import kotlin.test.Test
import kotlin.test.assertEquals

class DayGroupingTest {
    private fun entry(id: String, date: String, at: Long) = EntryEntity(
        id = id, householdId = "h", kind = EntryKind.EXPENSE, amountPaise = 100, walletId = "w", toWalletId = null,
        categoryId = null, occurredAt = at, occurredDate = date, createdBy = "u", createdAt = at,
        recurringRuleId = null, legacyPaymentText = null, sync = SyncMeta(editedAt = at, editedBy = "u"),
    )

    @Test fun labels() {
        val entries = listOf(
            entry("a", "2026-12-10", 30), entry("b", "2026-12-09", 20), entry("c", "2026-12-08", 11), entry("d", "2026-12-08", 10),
        )
        val sections = groupByDay(entries, emptyMap(), today = "2026-12-10")
        assertEquals(listOf("Today", "Yesterday", "Tue, 8 Dec"), sections.map { it.label })
        assertEquals(listOf("c", "d"), sections[2].entries.map { it.id })
    }

    @Test fun dayWithoutSqlTotalUsesZerosNeverRowSums() {
        val sections = groupByDay(listOf(entry("a", "2026-12-10", 1)), emptyMap(), today = "2026-12-10")
        assertEquals(DayTotal("2026-12-10", 0, 0), sections.single().total)
    }

    @Test fun usesSqlTotalWhenPresent() {
        val totals = mapOf("2026-12-10" to DayTotal("2026-12-10", 999, 5))
        val sections = groupByDay(listOf(entry("a", "2026-12-10", 1)), totals, today = "2026-12-10")
        assertEquals(DayTotal("2026-12-10", 999, 5), sections.single().total)
    }
}
