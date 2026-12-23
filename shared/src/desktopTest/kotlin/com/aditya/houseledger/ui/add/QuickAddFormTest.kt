package com.aditya.houseledger.ui.add

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.ui.health.HealthHarness
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QuickAddFormTest : HealthHarness() {
    private suspend fun open(s: AccountSession): AddEntryViewModel =
        vm(AddEntryViewModel::class) { AddEntryViewModel(s, null, fixtureZone) }.also { m -> withTimeout(20_000) { m.ui.first { !it.loading } } }

    private fun AddEntryViewModel.type(text: String) = text.indices.forEach { quickAdd(text.substring(0, it + 1)) }
    private suspend fun AccountSession.cat(name: String) = db.categoryDao().getAll().first { it.name == name }.id
    private suspend fun AccountSession.wal(name: String) = db.walletDao().getAll().first { it.name == name }.id

    @Test fun typingFillsTheFormAndSaves(): Unit = runBlocking {
        val s = session(); val m = open(s)
        m.type("groceries 845.50 upi dmart #home")
        val f = m.ui.value.form
        assertEquals(listOf<Any?>(84_550L, s.cat("Groceries"), s.wal("UPI"), "dmart", listOf("home")), listOf(f.amount.paise, f.categoryId, f.walletId, f.payee, f.tagNames))
        assertTrue(m.save())
        assertEquals(84_550, s.db.entryDao().getAll().single().amountPaise)
    }

    @Test fun whatWasChangedByHandStays(): Unit = runBlocking {
        val s = session(); val m = open(s)
        m.type("845 dmart")
        m.setCategory(s.cat("Rent")); m.setWallet(s.wal("Bank")); m.press(PadKey.Backspace) // 84
        m.type("845 dmart upi groceries weekly")
        val f = m.ui.value.form
        assertEquals(listOf<Any?>(8_400L, s.cat("Rent"), s.wal("Bank"), "dmart weekly"), listOf(f.amount.paise, f.categoryId, f.walletId, f.payee))
    }

    @Test fun clearingTheLineClearsWhatItFilled(): Unit = runBlocking {
        val s = session(); val m = open(s)
        val before = m.ui.value.form
        m.type("salary 45000 bank")
        assertEquals(EntryKind.INCOME, m.ui.value.form.kind)
        assertTrue(m.ui.value.categories.any { it.name == "Salary" })
        m.quickAdd("")
        assertEquals(before, m.ui.value.form)
        assertFalse(m.isDirty)
        assertTrue(m.ui.value.categories.any { it.name == "Rent" })
    }

    @Test fun aTypeChosenByHandIsKept(): Unit = runBlocking {
        val s = session(); val m = open(s)
        m.setKind(EntryKind.INCOME)
        m.type("deposit 500")
        assertEquals(EntryKind.INCOME to s.cat("Deposit"), m.ui.value.form.let { it.kind to it.categoryId })
        m.setKind(EntryKind.TRANSFER)
        m.type("deposit 500 rent")
        assertEquals(EntryKind.TRANSFER to null, m.ui.value.form.let { it.kind to it.categoryId })
    }

    /** Learned from the last 180 days: the category used most for that payee, whatever its case; deleted entries don't count. */
    @Test fun payeeCategoryIsLearned(): Unit = runBlocking {
        val s = session(); val wallet = s.wal("Cash")
        suspend fun add(payee: String, category: String, date: String) = s.entries.add(
            EntryDraft(kind = EntryKind.EXPENSE, amountPaise = 100, walletId = wallet, categoryId = s.cat(category), payee = payee, occurredAt = noonIst(date)),
        )
        add("Shinde", "Water", "2026-12-01"); add("shinde ", "Water", "2026-12-02"); add("Shinde", "Rent", "2026-12-03")
        repeat(3) { add("Shinde", "Gas", "2026-01-01") }
        repeat(3) { s.entries.softDelete(add("Shinde", "Medical", "2026-12-04")) }
        val m = open(s)
        m.type("300 SHINDE")
        assertEquals(s.cat("Water") to "SHINDE", m.ui.value.form.let { it.categoryId to it.payee })
    }
}
