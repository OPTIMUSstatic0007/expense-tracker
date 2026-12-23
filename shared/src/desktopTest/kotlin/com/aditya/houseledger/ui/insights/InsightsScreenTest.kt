@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.insights

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.platform.PlatformUi
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.testSessionManager
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.Ids
import com.aditya.houseledger.testing.ScreenThread
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import java.nio.file.Files
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private object QuietPlatform : PlatformUi {
    override val reducedMotion = true
    override fun dynamicLightAccent(): Color? = null
}

/** Today is 10 Dec 2026. Dec: spent 2,247 (Groceries 907, Electricity 1,340), added 42,000. Nov and Oct are added by the tests. */
class InsightsScreenTest {
    private val dir = Files.createTempDirectory("insights-test").toFile()
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val sessions = testSessionManager(dir, clock, FakeCloudStore { clock.now })
    private val vmStore = ViewModelStore()

    @BeforeTest fun main() = Dispatchers.setMain(ScreenThread)

    @AfterTest fun tearDown() {
        vmStore.clear()
        runBlocking { sessions.signOut() }
        Dispatchers.resetMain()
        dir.deleteRecursively()
    }

    private fun session(): AccountSession = runBlocking { sessions.signIn(SignedInUser("uA", "Asha", "a@example.com")) }

    private var n = 0
    private fun vm(s: AccountSession, beforeLoad: suspend (String) -> Unit = {}): InsightsViewModel =
        ViewModelProvider.create(vmStore, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras) =
                InsightsViewModel(s, fixtureZone, beforeLoad, dayCheckMs = 50) as T
        })["insights${n++}", InsightsViewModel::class]

    private suspend fun InsightsViewModel.await(predicate: (InsightsUiState) -> Boolean): InsightsUiState =
        withTimeout(20_000) { state.first { predicate(it) } }

    private suspend fun InsightsViewModel.awaitMonth(month: String): InsightsData =
        await { it.month == month && it.shown != null }.shown!!

    private suspend fun AccountSession.add(
        date: String, paise: Long, kind: EntryKind = EntryKind.EXPENSE, category: String? = null, wallet: String? = null, to: String? = null,
    ): String {
        val w = wallet ?: db.walletDao().getAll().first().id
        return entries.add(EntryDraft(kind = kind, amountPaise = paise, walletId = w, toWalletId = to, categoryId = category, occurredAt = noonIst(date)))
    }

    /** Dec from the shared seed; Nov: Groceries 300 and Electricity 3,000; Sep: Groceries 200; Oct: only a transfer and an adjustment. */
    private fun seeded(): Pair<AccountSession, Ids> {
        val s = session()
        val ids = runBlocking { seedLedger(s.db, clock) }
        runBlocking {
            s.add("2026-11-03", 300_00, category = ids.groceries)
            s.add("2026-11-04", 3_000_00, category = ids.electricity)
            s.add("2026-09-12", 200_00, category = ids.groceries)
            s.add("2026-10-04", 700_00, EntryKind.TRANSFER, wallet = ids.bank, to = ids.cash)
            s.add("2026-10-05", -40_00, EntryKind.ADJUSTMENT, wallet = ids.cash)
        }
        return s to ids
    }

    // ---- view model ----

    @Test fun totalsBarsDonutAndPaceComeFromSql(): Unit = runBlocking {
        val (s, ids) = seeded()
        val d = vm(s).awaitMonth("2026-12")
        // Expenses only; the transfer, the adjustment, the deleted entry and the January entry are not in December.
        assertEquals(2_247_00L, d.spentPaise)
        assertEquals(42_000_00L, d.addedPaise)
        assertEquals(listOf("2026-07", "2026-08", "2026-09", "2026-10", "2026-11", "2026-12"), d.bars.map { it.yearMonth })
        assertEquals(listOf(0L, 0L, 200_00L, 0L, 3_300_00L, 2_247_00L), d.bars.map { it.spentPaise })
        assertEquals(listOf("Electricity", "Groceries"), d.slices.map { it.label })
        assertEquals(listOf(1_340_00L, 907_00L), d.slices.map { it.paise })
        assertEquals("November", d.previousMonthName)
        // 2,247 over 10 days in a 31-day month.
        assertEquals("At this pace: ₹6,965.70 by 31 Dec", d.forecastLine)
        assertEquals(listOf("Electricity down 55% vs November", "Groceries up 202% vs November"), d.changes)
    }

    @Test fun aMonthOfOnlyTransfersAndAdjustmentsIsEmpty(): Unit = runBlocking {
        val (s, _) = seeded()
        val vm = vm(s)
        vm.awaitMonth("2026-12")
        vm.select("2026-10")
        val d = vm.awaitMonth("2026-10")
        assertEquals(0L, d.spentPaise)
        assertEquals(0L, d.addedPaise)
        assertTrue(d.isEmpty)
        assertEquals(emptyList(), d.slices)
        assertEquals(emptyList(), d.changes)
        assertNull(d.forecastLine)
    }

    @Test fun pastMonthsHaveNoPaceLineAndComparePreviousMonth(): Unit = runBlocking {
        val (s, _) = seeded()
        val vm = vm(s)
        vm.select("2026-11")
        val d = vm.awaitMonth("2026-11")
        assertEquals(3_300_00L, d.spentPaise)
        assertNull(d.forecastLine)
        // October had no spending at all: Electricity is new; Groceries at ₹300 is under the ₹500 floor.
        assertEquals(listOf("New this month: Electricity ₹3,000"), d.changes)
    }

    @Test fun futureMonthsAreIgnored(): Unit = runBlocking {
        val (s, _) = seeded()
        val vm = vm(s)
        vm.awaitMonth("2026-12")
        vm.select("2027-01")
        assertEquals("2026-12", vm.state.value.month)
    }

    @Test fun aNewMonthIsShownWhenMidnightPasses(): Unit = runBlocking {
        val (s, _) = seeded()
        val vm = vm(s)
        withTimeout(20_000) { vm.state.first { it.shown != null } }
        clock.now = noonIst("2027-01-01")
        val st = withTimeout(20_000) { vm.state.first { it.month == "2027-01" && it.shown != null } }
        assertEquals("2027-01", st.currentMonth)
        assertEquals(20_00L, st.shown!!.spentPaise)
        // A month chosen by hand stays when the next one begins.
        vm.select("2026-12")
        clock.now = noonIst("2027-02-01")
        assertEquals("2026-12", withTimeout(20_000) { vm.state.first { it.currentMonth == "2027-02" } }.month)
    }

    @Test fun anEntryChangeRefreshesTheMonthOnShow(): Unit = runBlocking {
        val (s, ids) = seeded()
        val vm = vm(s)
        vm.awaitMonth("2026-12")
        s.add("2026-12-10", 100_00, category = ids.groceries)
        val d = vm.await { it.shown?.spentPaise == 2_347_00L }.shown!!
        assertEquals(1_007_00L, d.slices.first { it.label == "Groceries" }.paise)
    }

    @Test fun aSlowLoadForAnOldMonthCannotOverwriteTheMonthNowShown(): Unit = runBlocking {
        val (s, _) = seeded()
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val seen = Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
        val vm = vm(s) { month ->
            if (month == "2026-11") {
                started.complete(Unit)
                // Not cancellable: the old load really does run on after another month was chosen.
                withContext(NonCancellable) { gate.await() }
            }
        }
        val watcher = launch { vm.state.collect { seen.add(it.month to it.data?.month) } }
        vm.awaitMonth("2026-12")
        vm.select("2026-11")
        withTimeout(10_000) { started.await() }
        vm.select("2026-10")
        delay(500) // the header already says October while November's numbers are still being read
        assertEquals(null, vm.state.value.shown)
        gate.complete(Unit) // the November load finishes now, late
        vm.awaitMonth("2026-10")
        delay(1_000)
        watcher.cancel()
        val st = vm.state.value
        assertEquals("2026-10", st.month)
        assertEquals("2026-10", st.data?.month)
        // The header never showed October next to November's numbers.
        assertTrue(seen.none { (shown, data) -> data == "2026-11" && shown != "2026-11" }, seen.toString())
        assertTrue(seen.none { (shown, data) -> shown == "2026-10" && data == "2026-11" })
    }

    @Test fun aFailedLoadSaysSoAndRetryRecovers(): Unit = runBlocking {
        val (s, _) = seeded()
        val broken = java.util.concurrent.atomic.AtomicBoolean(true)
        val vm = vm(s) { if (broken.get()) error("disk on fire") }
        val failed = vm.await { it.error != null }
        assertEquals("Couldn't load your insights. Try again.", failed.error)
        assertTrue(!failed.error!!.contains("disk"))
        broken.set(false)
        vm.retry()
        vm.awaitMonth("2026-12")
        assertNull(vm.state.value.error)
    }

    // ---- screen ----

    private fun ComposeUiTest.show(vm: InsightsViewModel) = setContent {
        HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
            val state by vm.state.collectAsState()
            InsightsScreen(state, onSelectMonth = vm::select, onRetry = vm::retry)
        }
    }

    private fun ComposeUiTest.count(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size
    private fun ComposeUiTest.waitFor(tag: String) = waitUntil(timeoutMillis = 10_000L) { count(tag) >= 1 }

    @Test fun swipeChangesMonth() = runComposeUiTest {
        val (s, _) = seeded()
        val vm = vm(s)
        show(vm)
        waitFor("insights-content")
        onNodeWithTag("month-title-2026-12").assertIsDisplayed()
        onNodeWithTag("month-pager").performTouchInput { swipeRight() }
        waitUntil(timeoutMillis = 10_000L) { vm.state.value.month == "2026-11" && vm.state.value.shown != null }
        waitFor("month-title-2026-11")
        onNodeWithTag("insights-spent").assertTextEquals("₹3,300")
        onNodeWithTag("month-pager").performTouchInput { swipeLeft() }
        waitUntil(timeoutMillis = 10_000L) { vm.state.value.month == "2026-12" && vm.state.value.shown != null }
        onNodeWithTag("insights-spent").assertTextEquals("₹2,247")
    }

    @Test fun arrowsStepMonthsAndTheNewestHasNoNext() = runComposeUiTest {
        val (s, _) = seeded()
        val vm = vm(s)
        show(vm)
        waitFor("insights-content")
        onNodeWithTag("month-next").assertIsNotEnabled()
        onNodeWithTag("month-prev").performClick()
        waitUntil(timeoutMillis = 10_000L) { vm.state.value.month == "2026-11" && vm.state.value.shown != null }
        waitFor("month-title-2026-11")
        onNodeWithTag("month-next").performClick()
        waitUntil(timeoutMillis = 10_000L) { vm.state.value.month == "2026-12" && vm.state.value.shown != null }
        waitFor("month-title-2026-12")
    }

    @Test fun anyMonthOrYearCanBePicked() = runComposeUiTest {
        val (s, _) = seeded()
        val vm = vm(s)
        show(vm)
        waitFor("insights-content")
        onNodeWithTag("month-title-2026-12").performClick()
        onNodeWithTag("month-picker").assertIsDisplayed()
        onNodeWithTag("pick-year-2023").performClick()
        onNodeWithTag("pick-month-11").performClick()
        waitUntil(timeoutMillis = 10_000L) { vm.state.value.month == "2023-11" && vm.state.value.shown != null }
        waitFor("month-title-2023-11")
        onNodeWithTag("insights-spent").assertTextEquals("₹100")
        assertEquals(0, count("month-picker"))
        // The current year's later months cannot be picked.
        onNodeWithTag("month-title-2023-11").performClick()
        onNodeWithTag("pick-year-2026").performClick()
        onNodeWithTag("pick-month-12").assertIsDisplayed()
        onNodeWithTag("pick-month-12").performClick()
        waitUntil(timeoutMillis = 10_000L) { vm.state.value.month == "2026-12" && vm.state.value.shown != null }
    }

    @Test fun barsAndSlicesReadOutTheirNumbers() = runComposeUiTest {
        val (s, _) = seeded()
        val vm = vm(s)
        show(vm)
        waitFor("insights-content")
        onNodeWithTag("bar-2026-12", useUnmergedTree = true).assertContentDescriptionEquals("December 2026, spent ₹2,247")
        onNodeWithTag("bar-2026-11", useUnmergedTree = true).assertContentDescriptionEquals("November 2026, spent ₹3,300")
        onNodeWithTag("bar-2026-07", useUnmergedTree = true).assertContentDescriptionEquals("July 2026, spent ₹0")
        onNodeWithTag("slice-0", useUnmergedTree = true).assertContentDescriptionEquals("Electricity, ₹1,340, 60 percent of spending")
        onNodeWithTag("slice-1", useUnmergedTree = true).assertContentDescriptionEquals("Groceries, ₹907, 40 percent of spending")
        // The legend is also plain text, so colour is never the only carrier.
        onNodeWithText("Electricity", useUnmergedTree = true).assertExists()
        onNodeWithTag("insights-forecast").assertTextEquals("At this pace: ₹6,965.70 by 31 Dec")
        onNodeWithTag("insights-change-0").assertTextEquals("Electricity down 55% vs November")
    }

    @Test fun anEmptyMonthSaysSoInsteadOfDrawingBlankCharts() = runComposeUiTest {
        val (s, _) = seeded()
        val vm = vm(s)
        show(vm)
        waitFor("insights-content")
        vm.select("2025-06") // six empty months either side
        waitFor("insights-empty")
        onNodeWithText("Nothing in June").assertIsDisplayed()
        onNodeWithText("No entries in June 2025 yet.").assertIsDisplayed()
        assertEquals(0, count("insights-donut"))
        assertEquals(0, count("insights-bars"))
    }

    @Test fun aMonthWithBarsButNoSpendingExplainsTheMissingRing() = runComposeUiTest {
        val (s, _) = seeded()
        val vm = vm(s)
        show(vm)
        waitFor("insights-content")
        vm.select("2026-10") // only a transfer and an adjustment, but November is inside the six-month window
        waitFor("insights-no-spending")
        onNodeWithText("No spending in October 2026.").assertIsDisplayed()
        assertEquals(0, count("insights-donut"))
        onNodeWithTag("insights-spent").assertTextEquals("₹0")
    }

    @Test fun theChosenMonthSurvivesRotation() = runComposeUiTest {
        val (s, _) = seeded()
        val vm = vm(s)
        var shown by mutableStateOf(true)
        setContent {
            HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
                if (shown) {
                    val state by vm.state.collectAsState()
                    InsightsScreen(state, onSelectMonth = vm::select, onRetry = vm::retry)
                }
            }
        }
        waitFor("insights-content")
        onNodeWithTag("month-prev").performClick()
        waitUntil(timeoutMillis = 10_000L) { vm.state.value.month == "2026-11" && vm.state.value.shown != null }
        waitFor("month-title-2026-11")
        shown = false // the activity is recreated: the screen is torn down and built again over the same view model
        waitUntil(timeoutMillis = 10_000L) { count("insights-content") == 0 }
        shown = true
        waitFor("month-title-2026-11")
        waitFor("insights-content")
        onNodeWithTag("insights-spent").assertTextEquals("₹3,300")
        assertEquals("2026-11", vm.state.value.month)
    }

    @Test fun aFailedLoadShowsAPlainErrorWithTryAgain() = runComposeUiTest {
        val (s, _) = seeded()
        val broken = java.util.concurrent.atomic.AtomicBoolean(true)
        val vm = vm(s) { if (broken.get()) error("boom") }
        show(vm)
        waitUntil(timeoutMillis = 10_000L) { onAllNodes(androidx.compose.ui.test.hasText("Couldn't load insights")).fetchSemanticsNodes().isNotEmpty() }
        broken.set(false)
        onNodeWithText("Try again").performClick()
        waitFor("insights-content")
    }
}
