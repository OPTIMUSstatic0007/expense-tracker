@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.budgets

import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.recurring.FakeNotifier
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.addOneEntry
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.CloudMapping
import com.aditya.houseledger.sync.RemoteDoc
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.ui.budgets.BudgetsRoute
import com.aditya.houseledger.ui.budgets.BudgetsViewModel
import com.aditya.houseledger.ui.health.HealthHarness
import com.aditya.houseledger.ui.health.QuietPlatform
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class BudgetTest : HealthHarness() {
    private val notes = FakeNotifier()
    private suspend fun AccountSession.category(name: String) = db.categoryDao().getAll().first { it.name == name }.id

    private suspend fun AccountSession.spend(category: String, rupees: Long, date: String = "2026-12-10", kind: EntryKind = EntryKind.EXPENSE): String {
        val wallets = db.walletDao().getAll()
        return entries.add(
            EntryDraft(
                kind = kind, amountPaise = rupees * 100, walletId = wallets[0].id, toWalletId = wallets[1].id.takeIf { kind == EntryKind.TRANSFER },
                categoryId = category.takeIf { kind != EntryKind.TRANSFER }, occurredAt = noonIst(date),
            ),
        )
    }

    @Test fun thresholds() {
        assertEquals(listOf(null, 80, null, 100, 100, null), listOf(0 to 79, 0 to 80, 80 to 99, 80 to 100, 0 to 130, 100 to 300).map { (a, b) -> BudgetThresholds.crossed(a, b) })
    }

    @Test fun thresholdsNotifyOncePerMonth(): Unit = runBlocking {
        val s = session(); val rent = s.category("Rent"); val watcher = BudgetWatcher(s, notes, fixtureZone)
        BudgetRepository(s).set(rent, 10_000_00, "2026-12")
        s.spend(rent, 7_000); watcher.check()
        assertEquals(emptyList(), notes.budgets)
        val extra = s.spend(rent, 1_100); watcher.check()
        assertEquals(listOf("Rent 80"), notes.budgets)
        s.entries.softDelete(extra); watcher.check()
        s.entries.undoDelete(extra)
        s.entries.update(s.db.entryDao().getById(extra)!!.copy(amountPaise = 1_500_00)); watcher.check()
        assertEquals(listOf("Rent 80"), notes.budgets)
        s.spend(rent, 1_700); watcher.check(); watcher.check()
        assertEquals(listOf("Rent 80", "Rent 100"), notes.budgets)
        clock.now = noonIst("2027-01-05")
        s.spend(rent, 50_000, "2026-12-20"); watcher.check() // backdated into last month
        assertEquals(2, notes.budgets.size)
        s.spend(rent, 8_000, "2027-01-05"); watcher.check()
        assertEquals(listOf("Rent 80", "Rent 100", "Rent 80"), notes.budgets)
    }

    @Test fun jumpStraightPastHundredNotifiesOnce(): Unit = runBlocking {
        val s = session(); val rent = s.category("Rent"); val watcher = BudgetWatcher(s, notes, fixtureZone)
        BudgetRepository(s).set(rent, 10_000_00, "2026-12")
        s.spend(rent, 12_000)
        coroutineScope { repeat(4) { launch { watcher.check() } } } // several checks at once
        assertEquals(listOf("Rent 100"), notes.budgets)
    }

    /** The other phone adds an expense; this one learns of it by syncing and the running watcher notifies. */
    @Test fun remoteEntryTriggersCheck(): Unit = runBlocking {
        val s = session(); s.addOneEntry(); val rent = s.category("Rent"); val hid = s.db.householdDao().firstId()!!
        BudgetRepository(s).set(rent, 10_000_00, "2026-12")
        val template = s.db.entryDao().getById(s.spend(rent, 1))!!
        s.engine.syncOnce()
        val watching = launch { BudgetWatcher(s, notes, fixtureZone).watch(debounceMs = 50) }
        val remote = template.copy(id = "from-other-phone", amountPaise = 8_500_00, sync = SyncMeta(clock.now + 1, "uB"))
        cloud.setRemote(hid, CloudCollection.ENTRIES, RemoteDoc(remote.id, CloudMapping.entryToFields(remote, emptyList()), null))
        s.engine.syncOnce()
        withTimeout(10_000) { while (notes.budgets.isEmpty()) delay(20) }
        delay(300)
        watching.cancel()
        assertEquals(listOf("Rent 80"), notes.budgets)
    }

    @Test fun onlyExpensesOfTheMonthCount(): Unit = runBlocking {
        val s = session(); val rent = s.category("Rent"); val food = s.category("Groceries"); val repo = BudgetRepository(s)
        repo.set(rent, 1_000_00, "2026-12"); repo.set(food, 100_00, "2026-12")
        s.spend(rent, 100); s.spend(rent, 900, kind = EntryKind.TRANSFER); s.spend(rent, 900, kind = EntryKind.INCOME); s.spend(rent, 900, "2026-11-30")
        s.spend(food, 99)
        assertEquals(listOf("Groceries" to 99, "Rent" to 10), repo.progress("2026-12").map { it.categoryName to it.percent })
        assertEquals("Groceries", repo.topBudget("2026-12")!!.categoryName)
        assertEquals(emptyList(), repo.progress("2026-11")) // before the budget began
    }

    @Test fun oneBudgetPerCategory(): Unit = runBlocking {
        val s = session(); val rent = s.category("Rent"); val repo = BudgetRepository(s)
        val id = repo.set(rent, 1_000_00, "2026-12")
        assertEquals(id, repo.set(rent, 2_000_00, "2027-01"))
        assertEquals(2_000_00, repo.progress("2026-12").single().limitPaise)
        repo.remove(id)
        assertNull(repo.topBudget("2026-12"))
        repo.set(rent, 3_000_00, "2026-12")
        assertEquals(3_000_00, repo.progress("2026-12").single().limitPaise)
        assertFailsWith<InvalidEntry> { repo.set(rent, 0, "2026-12") }
        assertFailsWith<InvalidEntry> { repo.set("", 100, "2026-12") }
    }

    @Test fun budgetsScreenEmptyStateAndBars() = runComposeUiTest {
        val s = session(); val rent = runBlocking { s.category("Rent") }
        setContent {
            HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
                BudgetsRoute(remember { vm(BudgetsViewModel::class) { BudgetsViewModel(s, notes, fixtureZone) } })
            }
        }
        waitForTag("budgets-empty")
        onNodeWithText("Set a budget").performClick()
        waitForTag("budget-save")
        onNodeWithTag("budget-save").performClick()
        waitForTag("budget-form-error")
        onNodeWithTag("budget-amount").performTextReplacement("10,000")
        val emoji = runBlocking { s.db.categoryDao().getById(rent)!!.emoji }
        onNodeWithTag("bc-${"$emoji Rent".trim()}").performScrollTo().performClick()
        onNodeWithTag("budget-save").performClick()
        waitForTag("budget-Rent")
        onNodeWithTag("budget-Rent").assertTextContains("₹10,000 left")
        assertEquals(1, notes.permissionAsked)
        runBlocking { s.spend(rent, 10_350) }
        waitFor("the bar to follow the spending") { runCatching { onNodeWithTag("budget-Rent").assertTextContains("₹350 over") }.isSuccess }
        onNodeWithTag("budget-Rent").performClick()
        waitForTag("budget-remove")
        onNodeWithTag("budget-remove").performClick()
        waitForTag("budgets-empty")
    }
}
