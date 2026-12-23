@file:OptIn(ExperimentalTestApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.aditya.houseledger.ui.search

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.ledger.MonthSummary
import com.aditya.houseledger.money.formatInr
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
import com.aditya.houseledger.ui.nav.AppNav
import com.aditya.houseledger.ui.nav.SessionStores
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import java.nio.file.Files
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull

private class SearchHost : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

private class SearchLifecycle : androidx.lifecycle.LifecycleOwner {
    override val lifecycle = androidx.lifecycle.LifecycleRegistry.createUnsafe(this).also { it.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
}

private class SearchBack : androidx.compose.ui.backhandler.BackGestureDispatcher() {
    fun back() {
        activeListener?.let { it.onStarted(); it.onCompleted() }
    }
}

private object QuietPlatform : PlatformUi {
    override val reducedMotion = true
    override fun dynamicLightAccent(): Color? = null
}

class SearchTest {
    private val dir = Files.createTempDirectory("search-test").toFile()
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val sessions = testSessionManager(dir, clock, FakeCloudStore { clock.now })
    private val host = SearchHost()
    private val back = SearchBack()
    private val lifecycle = SearchLifecycle()
    private val vmStore = ViewModelStore()

    @BeforeTest fun main() = Dispatchers.setMain(ScreenThread)

    @AfterTest fun tearDown() {
        vmStore.clear()
        host.viewModelStore.clear()
        runBlocking { sessions.signOut() }
        Dispatchers.resetMain()
        dir.deleteRecursively()
    }

    private fun session(): AccountSession = runBlocking { sessions.signIn(SignedInUser("uA", "Asha", "a@example.com")) }

    private var n = 0
    private fun vm(s: AccountSession, debounceMs: Long = 10, beforeQuery: suspend (com.aditya.houseledger.ledger.EntryFilter) -> Unit = {}): SearchViewModel =
        ViewModelProvider.create(vmStore, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras) =
                SearchViewModel(s, fixtureZone, debounceMs = debounceMs, beforeQuery = beforeQuery) as T
        })["search${n++}", SearchViewModel::class]

    private suspend fun SearchViewModel.await(what: String, predicate: (SearchUiState) -> Boolean): SearchUiState =
        withTimeoutOrNull(20_000) { state.first { predicate(it) } }
            ?: throw AssertionError("Timed out after 20 s waiting for: $what\nSearchViewModel state at the timeout: ${state.value}")

    private suspend fun AccountSession.add(
        at: Long, paise: Long, note: String = "", payee: String = "", kind: EntryKind = EntryKind.EXPENSE, category: String? = null,
    ) {
        val wallet = db.walletDao().getAll().first()
        val cat = category ?: db.categoryDao().getAll().first().id
        entries.add(EntryDraft(kind = kind, amountPaise = paise, walletId = wallet.id, categoryId = cat, note = note, payee = payee, occurredAt = at))
    }

    // ---- view model ----

    @Test fun filterTotalCoversAllMatches() = runBlocking {
        val s = session(); s.bootstrap.ensure(s.user)
        repeat(300) { s.add(noonIst("2026-11-01") + it * 1000L, 10_00, note = "bulkmatch") }
        repeat(5) { s.add(noonIst("2026-11-02") + it * 1000L, 7_00, note = "other") }
        val vm = vm(s)
        vm.setText("bulkmatch")
        val st = vm.await("the totals to cover all 300 matches and the first page to load") { it.totals?.spentPaise == 300 * 10_00L && it.sections.isNotEmpty() }
        assertEquals(60, st.sections.sumOf { it.entries.size }) // only the first page is loaded ...
        assertEquals(MonthSummary(300 * 10_00L, 0), st.totals) // ... but the totals cover all 300
        assertEquals(300 * 10_00L, st.sections.single().total.spentPaise) // and so does the day header
        assertTrue(st.canLoadMore)
    }

    @Test fun pagingHasNoDuplicatesOrGapsAcrossPages() = runBlocking {
        val s = session(); s.bootstrap.ensure(s.user)
        val same = noonIst("2026-11-01")
        repeat(150) { s.add(same, 1_00, note = "same") } // many rows with the same occurredAt
        val vm = vm(s)
        vm.setText("same")
        vm.await("the first page of 60 same-second entries") { it.sections.sumOf { x -> x.entries.size } == 60 }
        repeat(3) { vm.loadMore() }
        val st = vm.await("all 150 same-second entries with no more pages") { it.sections.sumOf { x -> x.entries.size } == 150 && !it.canLoadMore }
        val ids = st.sections.flatMap { it.entries }.map { it.id }
        assertEquals(150, ids.size); assertEquals(150, ids.toSet().size)
    }

    @Test fun typingIsDebouncedToOneQuery() = runBlocking {
        val s = session(); val ids = runBlocking { seedLedger(s.db, clock) }
        val queried = Collections.synchronizedList(mutableListOf<String>())
        val vm = vm(s, debounceMs = 200) { f -> f.text?.takeIf { it.isNotBlank() }?.let { queried.add(it) } }
        "dmart".forEachIndexed { i, _ -> vm.setText("dmart".take(i + 1)) }
        vm.await("only the dmart entry after the debounced typing") { st -> st.sections.flatMap { it.entries }.map { it.id } == listOf(ids.dmartExpense) }
        assertEquals(listOf("dmart"), queried.distinct())
    }

    @Test fun slowOlderQueryCannotOverwriteANewerOne() = runBlocking {
        val s = session(); val ids = runBlocking { seedLedger(s.db, clock) }
        s.add(noonIst("2026-12-02"), 3_00, note = "slow burn")
        val vm = vm(s) { f -> if (f.text == "slow") delay(1_500) }
        vm.setText("slow")
        delay(300) // the slow query is now running
        vm.setText("dmart")
        vm.await("only the dmart entry after the debounced typing") { st -> st.sections.flatMap { it.entries }.map { it.id } == listOf(ids.dmartExpense) }
        delay(2_000) // long enough for the slow one to have finished, had it not been dropped
        val st = vm.state.value
        assertEquals("dmart", st.text)
        assertEquals(listOf(ids.dmartExpense), st.sections.flatMap { it.entries }.map { it.id })
    }

    @Test fun memberAndKindAndYearsComeFromTheData() = runBlocking {
        val s = session(); val ids = runBlocking { seedLedger(s.db, clock) }
        val vm = vm(s)
        val all = vm.await("totals, years and members to load") { it.totals != null && it.years.isNotEmpty() && it.members.isNotEmpty() }
        assertEquals(listOf(2027, 2026, 2023), all.years)
        assertTrue("u1" in all.members.map { it.id })
        vm.setFilters { it.copy(kinds = setOf(EntryKind.INCOME)) }
        val income = vm.await("the income filter to show only the salary entry") { it.filters.kinds.isNotEmpty() && it.sections.flatMap { x -> x.entries }.map { e -> e.id } == listOf(ids.salaryEntry) }
        assertEquals(MonthSummary(0, 42_000_00), income.totals)
        vm.setFilters { SearchFilters(memberUid = "nobody") }
        vm.await("an empty result for member nobody") { it.filters.memberUid == "nobody" && it.sections.isEmpty() && it.totals == MonthSummary(0, 0) }
        vm.setFilters { SearchFilters(year = 2023) }
        val y = vm.await("the 2023 filter to show only the old medical entry") { it.filters.year == 2023 && it.sections.flatMap { x -> x.entries }.map { e -> e.id } == listOf(ids.oldMedicalExpense) }
        assertEquals(MonthSummary(100_00, 0), y.totals)
    }

    @Test fun emptyMessagesNameWhatWasSearched() {
        val categories = listOf(FilterOption("c1", "Food"))
        val base = SearchUiState(loading = false, currentYear = 2026, categories = categories)
        assertEquals("Nothing found for \u201Czzz\u201D" to "No entries match \u201Czzz\u201D. Try removing a filter.", base.copy(text = "zzz").emptyMessage)
        assertEquals(
            "Nothing found for \u201Czzz\u201D" to "No entries match \u201Czzz\u201D, Food. Try removing a filter.",
            base.copy(text = " zzz ", filters = SearchFilters(categoryIds = setOf("c1"))).emptyMessage,
        )
        assertEquals("Nothing found" to "No entries match March 2026, Food. Try removing a filter.",
            base.copy(filters = SearchFilters(year = 2026, month = 3, categoryIds = setOf("c1"))).emptyMessage)
        assertEquals("Nothing in March" to "No entries in March 2026 yet.", base.copy(filters = SearchFilters(month = 3)).emptyMessage)
        assertEquals("Nothing in March 2025" to "No entries in March 2025 yet.", base.copy(filters = SearchFilters(year = 2025, month = 3)).emptyMessage)
        assertEquals("No entries yet" to "Entries you add show up here.", base.emptyMessage)
        // A month without a year is the current year, and the sentence says so.
        assertEquals("Nothing found" to "No entries match January 2026, Food. Try removing a filter.",
            base.copy(filters = SearchFilters(month = 1, categoryIds = setOf("c1"))).emptyMessage)
        assertEquals("January 2026", base.copy(filters = SearchFilters(month = 1)).periodLabel)
    }

    // ---- errors and cancellation ----

    @Test fun aFailedQueryShowsPlainErrorAndTheNextSuccessClearsIt() = runBlocking {
        val s = session(); val ids = runBlocking { seedLedger(s.db, clock) }
        var fail = true
        val vm = vm(s) { if (fail) throw IllegalStateException("db boom: SQLITE_BUSY") }
        val failed = vm.await("an error state from the failing query") { it.error != null }
        assertEquals("Couldn't search your entries. Try again.", failed.error)
        assertTrue(!failed.error!!.contains("boom"))
        fail = false
        vm.setText("dmart")
        val ok = vm.await("the error to clear and only the dmart entry to show") { it.error == null && it.sections.flatMap { x -> x.entries }.map { e -> e.id } == listOf(ids.dmartExpense) }
        assertEquals(null, ok.error)
    }

    @Test fun theErrorIsShownOnScreenWithoutRawText() = runComposeUiTest {
        setContent {
            HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
                SearchScreen(
                    SearchUiState(loading = false, error = "Couldn't search your entries. Try again."),
                    listState = androidx.compose.foundation.lazy.rememberLazyListState(),
                    onTextChange = {}, onFilters = {}, onClearAll = {}, onLoadMore = {}, onOpenEntry = {},
                )
            }
        }
        onNodeWithText("Couldn't search").assertIsDisplayed()
        onNodeWithText("Couldn't search your entries. Try again.").assertIsDisplayed()
    }

    @Test fun aCancelledSlowQueryShowsNoErrorAndTheNewerResultsWin() = runBlocking {
        val s = session(); val ids = runBlocking { seedLedger(s.db, clock) }
        s.add(noonIst("2026-12-02"), 3_00, note = "slow burn")
        val vm = vm(s) { f -> if (f.text == "slow") delay(1_500) }
        val errors = Collections.synchronizedList(mutableListOf<String>())
        val watcher = kotlinx.coroutines.GlobalScope.launch { vm.state.collect { st -> st.error?.let { errors.add(it) } } }
        try {
            vm.setText("slow")
            delay(300)
            vm.setText("dmart") // cancels the running slow query
            val st = vm.await("only the dmart entry after the newer query cancelled the slow one") { x -> x.sections.flatMap { it.entries }.map { it.id } == listOf(ids.dmartExpense) }
            delay(2_000)
            assertEquals(emptyList(), errors.toList())
            assertEquals(null, vm.state.value.error)
            assertEquals(listOf(ids.dmartExpense), vm.state.value.sections.flatMap { it.entries }.map { it.id })
            assertEquals(null, st.error)
        } finally {
            watcher.cancel()
        }
    }

    // ---- screens, through the real navigation ----

    private fun ComposeUiTest.show(s: AccountSession, stores: SessionStores = SessionStores()) = setContent {
        shownStores = stores
        CompositionLocalProvider(
            androidx.compose.ui.backhandler.LocalBackGestureDispatcher provides back,
            androidx.lifecycle.compose.LocalLifecycleOwner provides lifecycle,
            LocalViewModelStoreOwner provides host,
        ) {
            HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { AppNav(s, stores) }
        }
    }

    private fun ComposeUiTest.has(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    /**
 * Like waitUntil with a 10 s limit, but a timeout names what was awaited and what the screen held.
 * The search view model's state is added when the pushed Search screen has created one.
 */
private fun ComposeUiTest.waitFor(what: String, condition: () -> Boolean) {
    try {
        waitUntil(timeoutMillis = 10_000L, condition = condition)
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("Timed out after 10 s waiting for: $what\nSearchViewModel state at the timeout: ${currentSearchState()}\nSemantics tree:\n${onRoot().printToString()}", e)
    }
}

private var shownStores: SessionStores? = null

private fun currentSearchState(): String = runCatching {
    val owner = shownStores!!.pushedOwner()
    ViewModelProvider.create(owner.viewModelStore, object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras): T =
            throw IllegalStateException("no search view model")
    })["search", SearchViewModel::class].state.value.toString()
}.getOrElse { "(no search view model: ${it.message})" }

private fun ComposeUiTest.waitForTag(tag: String) = waitFor("a node tagged \"$tag\"") { has(tag) }
    private fun ComposeUiTest.goBack() { runOnUiThread { back.back() }; waitForIdle() }

    private fun ComposeUiTest.openSearch() {
        waitForTag("open-search")
        // The members' initials load beside the button and push it left; a tap while it moves is lost.
        waitFor("the member's initial") { onAllNodesWithContentDescription("Aditya").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("open-search").performClick()
        waitForTag("search-field")
    }

    @Test fun homeHasASearchButtonThatIsLabelledAndBigEnough() = runComposeUiTest {
        val s = session(); runBlocking { seedLedger(s.db, clock) }
        show(s)
        waitForTag("open-search")
        onNodeWithTag("open-search").assertContentDescriptionEquals("Search entries")
        onNodeWithTag("open-search").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    @Test fun openingAResultAndComingBackKeepsTextFiltersAndResults() = runComposeUiTest {
        val s = session(); val ids = runBlocking { seedLedger(s.db, clock) }
        show(s)
        openSearch()
        onNodeWithTag("search-field").performTextInput("dmart")
        waitFor("has(\"entry-\${ids.dmartExpense}\") && !has(\"entry-\${ids.milkExpense}\")") { has("entry-${ids.dmartExpense}") && !has("entry-${ids.milkExpense}") }
        onNodeWithTag("search-totals").assertTextContains(formatInr(845_00), substring = true)

        onNodeWithTag("entry-${ids.dmartExpense}").performClick()
        waitForTag("detail-header")
        goBack() // from the detail back to the search
        waitForTag("search-field")
        onNodeWithTag("search-field").assertTextContains("dmart")
        waitForTag("entry-${ids.dmartExpense}")
        assertEquals(false, has("entry-${ids.milkExpense}")) // the filtered results, not the full list
        onNodeWithTag("search-totals").assertTextContains(formatInr(845_00), substring = true)

        goBack() // and the search closes to Home
        waitForTag("title-home")
    }

    @Test fun filterChipsNarrowTheResultsAndTheTotals() = runComposeUiTest {
        val s = session(); val ids = runBlocking { seedLedger(s.db, clock) }
        show(s)
        openSearch()
        waitForTag("entry-${ids.dmartExpense}")
        onNodeWithTag("chip-category").performClick()
        onNodeWithTag("option-${ids.groceries}").performClick()
        onNodeWithTag("option-done").performClick()
        waitFor("!has(\"entry-\${ids.salaryEntry}\") && has(\"entry-\${ids.milkExpense}\")") { !has("entry-${ids.salaryEntry}") && has("entry-${ids.milkExpense}") }
        // dmart + milk + the future one: 845 + 62 + 20
        onNodeWithTag("search-totals").assertTextContains(formatInr(927_00), substring = true)

        onNodeWithTag("chip-year").performClick()
        onNodeWithTag("option-2027").performClick()
        waitFor("!has(\"entry-\${ids.milkExpense}\") && has(\"entry-\${ids.futureGroceryExpense}\")") { !has("entry-${ids.milkExpense}") && has("entry-${ids.futureGroceryExpense}") }
        onNodeWithTag("search-totals").assertTextContains(formatInr(20_00), substring = true)
    }

    @Test fun emptyResultsNameTheSearchAndAMonthAloneReadsNothingInMonth() = runComposeUiTest {
        val s = session(); runBlocking { seedLedger(s.db, clock) }
        show(s)
        openSearch()
        onNodeWithTag("search-field").performTextInput("zebra")
        waitForTag("search-empty")
        onNodeWithText("Nothing found for \u201Czebra\u201D").assertIsDisplayed()
        onNodeWithText("No entries match \u201Czebra\u201D. Try removing a filter.").assertIsDisplayed()

        onNodeWithTag("search-clear").performClick() // text cleared: the whole list is back
        waitFor("!has(\"search-empty\")") { !has("search-empty") }
        onNodeWithTag("chip-month").performClick()
        onNodeWithTag("option-1").performClick() // January of the current year has nothing
        waitForTag("search-empty")
        onNodeWithText("Nothing in January").assertIsDisplayed()
        onNodeWithText("No entries in January 2026 yet.").assertIsDisplayed()
    }

    @Test fun aMonthWithoutAYearShowsTheYearInChipTotalsAndEmptySentence() = runComposeUiTest {
        val s = session(); val ids = runBlocking { seedLedger(s.db, clock) } // clock is 2026-12-10
        show(s)
        openSearch()
        waitForTag("entry-${ids.dmartExpense}")
        onNodeWithTag("chip-month").performClick()
        onNodeWithTag("option-12").performClick()
        waitFor("!has(\"entry-\${ids.oldMedicalExpense}\")") { !has("entry-${ids.oldMedicalExpense}") }
        onNodeWithTag("chip-month").assertTextContains("December 2026", substring = true)
        onNodeWithTag("search-totals").assertTextContains("December 2026", substring = true)

        onNodeWithTag("chip-month").performClick()
        onNodeWithTag("option-1").performClick()
        onNodeWithTag("chip-category").performClick()
        onNodeWithTag("option-${ids.groceries}").performClick()
        onNodeWithTag("option-done").performClick()
        waitForTag("search-empty")
        onNodeWithText("No entries match January 2026, Groceries. Try removing a filter.").assertIsDisplayed()
    }
}
