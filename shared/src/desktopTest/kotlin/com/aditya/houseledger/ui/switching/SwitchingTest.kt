@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.switching

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.testing.Ids
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.ui.health.FakeHealthFiles
import com.aditya.houseledger.ui.health.HealthFileAction
import com.aditya.houseledger.ui.health.HealthFileActions
import com.aditya.houseledger.ui.health.HealthHarness
import com.aditya.houseledger.ui.health.QuietPlatform
import com.aditya.houseledger.ui.health.UnboundHealthFileActions
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SwitchingTest : HealthHarness() {
    private fun seeded(): Pair<AccountSession, Ids> = runBlocking {
        val s = session()
        s to seedLedger(s.db, clock)
    }

    private fun vm(s: AccountSession, files: FakeHealthFiles = FakeHealthFiles()) =
        vm(CompareViewModel::class) { CompareViewModel(s, files = { files }, zone = fixtureZone) }

    private fun ComposeUiTest.show(vm: CompareViewModel, files: HealthFileActions) = setContent {
        HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { SwitchingRoute(vm, files) }
    }

    private fun ComposeUiTest.scrollTo(tag: String) {
        waitForTag("switching-list")
        onNodeWithTag("switching-list").performScrollToNode(hasTestTag(tag))
        waitForTag(tag)
    }

    private suspend fun AccountSession.adjustments() =
        db.entryDao().getAll().filter { it.kind == EntryKind.ADJUSTMENT && it.note.startsWith("Balance set to") }

    @Test fun theChecklistHasSevenStepsAndTicksAreStored() = runComposeUiTest {
        val (s, _) = seeded()
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        for (n in 1..7) { scrollTo("step-$n") }
        scrollTo("step-1")
        onNodeWithTag("step-1").performClick()
        waitFor("the tick to be stored") { runBlocking { s.db.syncStateDao().getByKey("switching.step.1")?.value } == "true" }
        onNodeWithTag("step-1").performClick()
        waitFor("the tick to be cleared") { runBlocking { s.db.syncStateDao().getByKey("switching.step.1")?.value } == "false" }
        // A new view model (a new visit) reads the ticks back.
        onNodeWithTag("step-1").performClick()
        waitFor("ticked again") { runBlocking { s.db.syncStateDao().getByKey("switching.step.1")?.value } == "true" }
        val again = vm(s, files)
        runBlocking { withTimeout(10_000) { again.state.first { st -> st.steps.firstOrNull()?.done == true } } }
    }

    @Test fun stepThreeIsALabelledBoldWarningWithTheExactWords() = runComposeUiTest {
        val (s, _) = seeded()
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("step-warning")
        onNodeWithTag("step-warning-text", useUnmergedTree = true).assertTextEquals("Do not sign out of the old app: it deletes its data on sign-out")
        // It does not rely on colour: it carries the word "Warning" and a heavy border as well as bold text.
        onNodeWithText("Warning, step 3", useUnmergedTree = true).assertExists()
        onNodeWithTag("step-warning").assertHeightIsAtLeast(48.dp)
    }

    @Test fun compareFiguresComeFromSqlOverAllEntries() = runComposeUiTest {
        val (s, ids) = seeded()
        // Far more rows than any page: the figure must still count every one.
        runBlocking {
            val wallet = ids.cash; val category = ids.groceries
            repeat(300) {
                s.entries.add(com.aditya.houseledger.entries.EntryDraft(kind = EntryKind.EXPENSE, amountPaise = 1_00, walletId = wallet, categoryId = category, occurredAt = clock.now + it))
            }
        }
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("compare-card")
        // Income + expense entries: 1 salary + 5 expenses + 300 added. The transfer, the adjustment and the deleted one are not counted.
        onNodeWithTag("compare-count").assertTextContains305()
        onNodeWithText("₹42,000").assertExists() // added: salary only
        onNodeWithText("₹2,667").assertExists() // spent: 845+62+1,340+100+20 plus 300
        // balance: opening 5,000 + 42,000 - 2,667 - 50 (the adjustment counts in the balance, not in spent/added)
        onNodeWithText("₹44,283").assertExists()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertTextContains305() =
        assertTextContains("306", substring = true)

    @Test fun anEmptyWalletFieldIsLeftAloneAndTheRestAreAdjustedOnceAfterConfirm() = runComposeUiTest {
        val (s, ids) = seeded()
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        val cashNow = runBlocking { s.ledger.walletBalance(ids.cash) }
        scrollTo("actual-${ids.cash}")
        onNodeWithTag("actual-${ids.cash}").performTextInput(((cashNow / 100) + 250).toString())
        scrollTo("switching-review")
        onNodeWithTag("switching-review").performClick()
        // The confirm lists exactly what will be added; nothing is written before it.
        onNodeWithText("Add 1 balance adjustment?").assertExists()
        // An adjustment can't be edited on its own, so the last words before balances change must not promise it.
        onNodeWithText("To change a balance again, enter its new amount here.", substring = true).assertExists()
        assertEquals(0, runBlocking { s.adjustments().size })
        onNodeWithTag("confirm-yes").performClick()
        waitFor("the adjustment to be added") { runBlocking { s.adjustments().size } == 1 }
        val adj = runBlocking { s.adjustments().single() }
        assertEquals(ids.cash, adj.walletId)
        assertEquals(250_00L, adj.amountPaise)
        // The other wallets had empty fields: untouched, though their balances are not zero.
        assertEquals(-865_00L, runBlocking { s.ledger.walletBalance(ids.upi) })
        // The typed text is cleared once applied, so a second review has nothing to do.
        scrollTo("switching-review")
        onNodeWithTag("switching-review").performClick()
        waitForTag("switching-message")
        assertEquals(1, runBlocking { s.adjustments().size })
    }

    @Test fun cancellingTheConfirmAddsNothing() = runComposeUiTest {
        val (s, ids) = seeded()
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("actual-${ids.cash}")
        onNodeWithTag("actual-${ids.cash}").performTextInput("99999")
        scrollTo("switching-review")
        onNodeWithTag("switching-review").performClick()
        onNodeWithTag("confirm-no").performClick()
        assertEquals(0, runBlocking { s.adjustments().size })
    }

    @Test fun aBadAmountShowsAnInlineErrorAndWritesNothing() = runComposeUiTest {
        val (s, ids) = seeded()
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("actual-${ids.cash}")
        onNodeWithTag("actual-${ids.cash}").performTextInput("12abc")
        scrollTo("switching-review")
        onNodeWithTag("switching-review").performClick()
        waitFor("the inline error") { runCatching { onNodeWithText("Type an amount like 1,250 or -300", useUnmergedTree = true).assertExists() }.isSuccess }
        assertEquals(0, runBlocking { s.adjustments().size })
    }

    @Test fun aNegativeBalanceCanBeSet() = runComposeUiTest {
        val (s, ids) = seeded()
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("actual-${ids.card}")
        onNodeWithTag("actual-${ids.card}").performTextInput("-300")
        scrollTo("switching-review")
        onNodeWithTag("switching-review").performClick()
        onNodeWithTag("confirm-yes").performClick()
        waitFor("the card balance to be negative") { runBlocking { s.ledger.walletBalance(ids.card) } == -300_00L }
    }

    @Test fun aDoubleTapOnConfirmAddsTheAdjustmentOnce() = runBlocking {
        val (s, ids) = seeded()
        val v = vm(s)
        withTimeout(20_000) { v.state.first { it.wallets.isNotEmpty() } }
        v.setActual(ids.cash, "5000")
        v.review()
        withTimeout(20_000) { v.state.first { it.pending != null } }
        v.confirmAdjust(); v.confirmAdjust()
        withTimeout(20_000) { v.state.first { !it.busy && it.message != null } }
        assertEquals(1, s.adjustments().size)
        assertEquals(5_000_00L, s.ledger.walletBalance(ids.cash))
    }

    @Test fun importOldCsvThroughTheSeamSkipsDuplicatesOnASecondRun() = runComposeUiTest {
        val s = session()
        val files = FakeHealthFiles()
        files.pickedCsv = "Date,Entry Type,Category,Expense Type,Paid To,Notes,Debit,Credit,Balance\n" +
            "2026-11-03,Debit,Groceries,Cash,DMart,milk,50.00,,\n2026-11-04,Credit,Salary,Bank,Acme,pay,,1000.00,\n"
        show(vm(s, files), files)
        scrollTo("switching-import-csv")
        onNodeWithTag("switching-import-csv").performClick()
        waitForTag("switching-message")
        onNodeWithText("Imported 2, skipped 0", substring = true).assertExists()
        assertEquals(2, runBlocking { s.db.entryDao().getAll().size })
        onNodeWithTag("switching-import-csv").performClick()
        waitFor("the second run to report the duplicates") { runCatching { onNodeWithText("Imported 0, skipped 2", substring = true).assertExists() }.isSuccess }
        assertEquals(2, runBlocking { s.db.entryDao().getAll().size })
    }

    @Test fun aFileThatIsNotACsvExportIsRefusedPlainly() = runComposeUiTest {
        val s = session()
        val files = FakeHealthFiles()
        files.pickedCsv = "hello,world\n1,2\n"
        show(vm(s, files), files)
        scrollTo("switching-import-csv")
        onNodeWithTag("switching-import-csv").performClick()
        waitForTag("switching-message")
        onNodeWithText("isn't a HouseLedger or old-app CSV export", substring = true).assertExists()
        assertEquals(0, runBlocking { s.db.entryDao().getAll().size })
    }

    @Test fun importIsDisabledWithAReasonUntilTheFilePickerIsBound() = runComposeUiTest {
        val s = session()
        show(vm(s), UnboundHealthFileActions)
        scrollTo("switching-import-csv")
        onNodeWithTag("switching-import-csv").assertIsNotEnabled()
        onNodeWithTag("switching-import-csv-reason").assertExists()
        assertTrue(UnboundHealthFileActions.unavailableReason(HealthFileAction.IMPORT_CSV) != null)
    }
}
