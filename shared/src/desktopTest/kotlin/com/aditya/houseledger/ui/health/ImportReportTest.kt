@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.health

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.legacy.LegacyTransaction
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.csvImporter
import com.aditya.houseledger.session.legacyImportFlow
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ImportReportTest : HealthHarness() {
    private val t0 = noonIst("2026-11-02")

    // The old app gives every transaction a UUID, exactly like this app does, so the tests must too.
    private fun old(name: String) = java.util.UUID.nameUUIDFromBytes(name.toByteArray()).toString()
    private val i1 = old("i1"); private val i2 = old("i2"); private val i3 = old("i3")
    private val e1 = old("e1"); private val e2 = old("e2")
    private val z1 = old("z1"); private val z2 = old("z2"); private val g1 = old("g1")
    private val a1 = old("a1"); private val a2 = old("a2")

    private fun tx(id: String, type: String = "Debit", amount: Double = 100.0, note: String = "", updatedAt: Long = t0, category: String = "Groceries") =
        LegacyTransaction(id, amount, type, category, note, t0, updatedAt, false)

    private fun zelle(id: String) = tx(id, note = """{"notes":"","paidTo":"","expenseType":"Zelle"}""")

    private fun imported(vararg rows: LegacyTransaction): AccountSession {
        val s = session()
        cloud.legacy["uA"] = rows.toList()
        runBlocking { s.legacyImportFlow(fixtureZone).runIfFirstTime(s.user) }
        return s
    }

    private fun vm(s: AccountSession) = vm(ImportReportViewModel::class) { ImportReportViewModel(s, fixtureZone) }
    private fun ComposeUiTest.show(vm: ImportReportViewModel) = setContent {
        HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { ImportReportRoute(vm, onOpenConflicts = {}) }
    }
    private fun ComposeUiTest.scrollTo(tag: String) {
        waitForTag("report-list")
        onNodeWithTag("report-list").performScrollToNode(hasTestTag(tag))
        waitForTag(tag)
    }
    private suspend fun AccountSession.wallet(kind: WalletKind) = db.walletDao().firstOfKind(kind)!!
    private suspend fun AccountSession.walletOf(id: String) = db.entryDao().getById(id)!!.walletId

    @Test fun remapFromReport() = runComposeUiTest {
        val s = imported(zelle(z1), zelle(z2), tx(g1))
        val upi = runBlocking { s.wallet(WalletKind.UPI) }
        val other = runBlocking { s.wallet(WalletKind.OTHER) }
        assertEquals(other.id, runBlocking { s.walletOf(z1) })
        show(vm(s))

        scrollTo("unmatched-Zelle")
        onNodeWithText("2 entries in Other").assertExists()
        onNodeWithTag("remap-Zelle").performClick()
        onNodeWithTag("choice-${upi.id}").performClick() // one pick, no further question
        waitFor("the row to go once its entries moved") { !has("unmatched-Zelle") }
        assertEquals(upi.id, runBlocking { s.walletOf(z1) })
        assertEquals(upi.id, runBlocking { s.walletOf(z2) })
        assertNotEquals(upi.id, runBlocking { s.walletOf(g1) }) // other entries untouched
        // history was written by the move
        assertEquals(true, runBlocking { s.entries.historyOf(z1).any { it.reason == HistoryReason.EDIT } })
        scrollTo("report-no-unmatched")
    }

    @Test fun theReportShowsCountsAndClashes() = runComposeUiTest {
        val s = imported(tx(a1, amount = 100.0), tx(a2, type = "Credit"))
        // A newer local edit, then a re-import of an older, different legacy version: a clash.
        clock.now += 1000
        runBlocking { s.entries.update(s.db.entryDao().getById(a1)!!.copy(amountPaise = 12_000)) }
        cloud.legacy["uA"] = listOf(tx(a1, amount = 150.0, updatedAt = t0 + 1), tx(a2, type = "Credit"))
        runBlocking { s.legacyImportFlow(fixtureZone).reimport(s.user) }
        show(vm(s))
        waitForTag("report-counts")
        onNodeWithText("Already the same").assertExists()
        scrollTo("clash-$a1")
        onNodeWithText("₹120").assertExists()
    }

    @Test fun bulkMoveNamesCountAndDestinationAndMovesOnlyImportedDefaults() = runComposeUiTest {
        val s = imported(tx(i1, type = "Credit"), tx(i2, type = "Credit"), tx(i3, type = "Credit"), tx(e1), tx(e2))
        val bank = runBlocking { s.wallet(WalletKind.BANK) }
        val cash = runBlocking { s.wallet(WalletKind.CASH) }
        val upi = runBlocking { s.wallet(WalletKind.UPI) }
        // An income the owner added in the new app (its own UUID id) also sits in Bank: it must not move.
        val mine = java.util.UUID.randomUUID().toString()
        runBlocking {
            s.entries.add(EntryDraft(kind = EntryKind.INCOME, amountPaise = 5_00, walletId = bank.id, categoryId = s.db.categoryDao().getAll().first().id, occurredAt = t0, id = mine))
        }
        // So does an income from the old app's CSV with no payment method: it is not from the old-app import either.
        runBlocking { s.csvImporter(fixtureZone).import(OLD_CSV_HEADER + "2026-11-04,Credit,Salary,,Acme,pay,,1000.00,\n") }
        val fromCsv = runBlocking { s.db.entryDao().getAll().single { it.payee == "Acme" }.id }
        assertEquals(bank.id, runBlocking { s.walletOf(fromCsv) })
        show(vm(s))

        scrollTo("move-income")
        onNodeWithTag("move-income-count").assertTextContains("3 income", substring = true)
        onNodeWithTag("move-income").performClick()
        onNodeWithTag("choice-${upi.id}").performClick()
        // The confirm names the count and the destination, and nothing has moved yet.
        onNodeWithText("Move 3 income entries?").assertExists()
        onNodeWithText("From Bank to UPI", substring = true).assertExists()
        assertEquals(bank.id, runBlocking { s.walletOf(i1) })
        onNodeWithTag("confirm-no").performClick()
        assertEquals(bank.id, runBlocking { s.walletOf(i1) }) // cancel moves nothing

        onNodeWithTag("move-income").performClick()
        onNodeWithTag("choice-${upi.id}").performClick()
        onNodeWithTag("confirm-yes").performClick()
        waitFor("the income entries to move") { runBlocking { s.walletOf(i1) == upi.id && s.walletOf(i2) == upi.id && s.walletOf(i3) == upi.id } }
        assertEquals(bank.id, runBlocking { s.walletOf(mine) })
        assertEquals(bank.id, runBlocking { s.walletOf(fromCsv) })
        assertEquals(cash.id, runBlocking { s.walletOf(e1) }) // expenses are a separate button
        // Each moved entry has history, written through the repository.
        assertEquals(true, runBlocking { s.entries.historyOf(i1).any { it.reason == HistoryReason.EDIT } })
        scrollTo("move-income-none")
    }

    @Test fun movingAgainOnlyTakesWhatIsLeft() = runBlocking {
        val s = imported(tx(i1, type = "Credit"), tx(i2, type = "Credit"))
        val upi = s.wallet(WalletKind.UPI)
        val v = vm(s)
        withTimeout(20_000) { v.state.first { it.incomeDefaulted?.count == 2 } }
        v.moveDefaulted(EntryKind.INCOME, upi.id)
        withTimeout(20_000) { v.state.first { !it.busy && it.message != null && it.incomeDefaulted == null } }
        val historyAfterFirst = s.entries.historyOf(i1).size
        // A repeat (a double tap that got through, or a retry after a failure) finds nothing and writes no more history.
        v.moveDefaulted(EntryKind.INCOME, upi.id)
        withTimeout(20_000) { v.state.first { !it.busy && it.message == "Moved 0 entries to UPI." } }
        assertEquals(historyAfterFirst, s.entries.historyOf(i1).size)
        assertEquals(upi.id, s.walletOf(i1))
    }

    @Test fun aSecondMoveWhileBusyIsIgnored() = runBlocking {
        val s = imported(tx(i1, type = "Credit"))
        val upi = s.wallet(WalletKind.UPI)
        val v = vm(s)
        withTimeout(20_000) { v.state.first { it.incomeDefaulted != null } }
        v.moveDefaulted(EntryKind.INCOME, upi.id); v.moveDefaulted(EntryKind.INCOME, upi.id)
        withTimeout(20_000) { v.state.first { !it.busy && it.message != null } }
        assertEquals(1, s.entries.historyOf(i1).count { it.reason == HistoryReason.EDIT })
    }

    @Test fun nothingImportedYetSaysSo() = runComposeUiTest {
        val s = session()
        show(vm(s))
        waitFor("the empty state") { runCatching { onNodeWithText("Nothing imported yet").assertExists() }.isSuccess }
    }

    @Test fun unmatchedTextsStayListedAfterAReimportThatChangedNothing() = runComposeUiTest {
        val s = imported(zelle(z1), zelle(z2))
        runBlocking { s.legacyImportFlow(fixtureZone).reimport(s.user) }
        show(vm(s))
        scrollTo("unmatched-Zelle")
        onNodeWithText("2 entries in Other").assertExists()
    }

    @Test fun unmatchedTextsFromACsvCanBeMovedWithoutAnyOldAppImport() = runComposeUiTest {
        val s = session()
        runBlocking { s.csvImporter(fixtureZone).import(OLD_CSV_HEADER + "2026-11-03,Debit,Groceries,Zelle,DMart,milk,50.00,,\n") }
        val upi = runBlocking { s.wallet(WalletKind.UPI) }
        show(vm(s))
        scrollTo("unmatched-Zelle")
        onNodeWithText("1 entry in Other").assertExists()
        onNodeWithTag("remap-Zelle").performClick()
        onNodeWithTag("choice-${upi.id}").performClick()
        waitFor("the row to go once its entry moved") { !has("unmatched-Zelle") }
        assertEquals(upi.id, runBlocking { s.db.entryDao().getAll().single().walletId })
        waitForTag("report-message") // the result is still told, although nothing is left to list
    }

    private companion object {
        const val OLD_CSV_HEADER = "Date,Entry Type,Category,Expense Type,Paid To,Notes,Debit,Credit,Balance\n"
    }
}
