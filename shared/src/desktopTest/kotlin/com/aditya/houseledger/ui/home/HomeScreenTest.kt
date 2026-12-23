package com.aditya.houseledger.ui.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.platform.PlatformUi
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.testSessionManager
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.sync.SyncStatus
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.ScreenThread
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.ui.components.SyncDot
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private object ReducedMotionPlatform : PlatformUi {
    override val reducedMotion = true
    override fun dynamicLightAccent(): Color? = null
}

@OptIn(ExperimentalTestApi::class)
class HomeScreenTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val clock = FixedClock(noonIst("2026-12-10"))
    private val cloud = FakeCloudStore { clock.now }

    @Before fun mainDispatcher() = Dispatchers.setMain(ScreenThread)

    private val store = androidx.lifecycle.ViewModelStore()
    private val sessions = mutableListOf<AccountSession>()

    /** View models stop and the databases close while Main is still set; only then is Main reset. */
    @After fun tearDown() {
        store.clear()
        runBlocking { sessions.forEach { it.shutdown() } }
        Dispatchers.resetMain()
    }

    private fun session(): AccountSession = runBlocking {
        testSessionManager(tmp.root, clock, cloud).signIn(SignedInUser("A", "Asha Rao", "a@example.com"))
    }.also { sessions += it }

    private var vmCount = 0
    private fun homeVm(s: AccountSession): HomeViewModel =
        androidx.lifecycle.ViewModelProvider.create(store, object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras) =
                HomeViewModel(s, fixtureZone) as T
        })["home${vmCount++}", HomeViewModel::class]

    private fun ComposeUiTest.themed(content: @androidx.compose.runtime.Composable () -> Unit) = setContent {
        HouseLedgerTheme(ThemeMode.LIGHT, ReducedMotionPlatform, systemDark = false) { content() }
    }

    private fun ComposeUiTest.waitForTag(tag: String) =
        waitUntil(timeoutMillis = 10_000L) { onAllNodesWithTagCount(tag) == 1 }

    private fun ComposeUiTest.onAllNodesWithTagCount(tag: String) =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size

    @Test fun showsFormattedBalanceAndDayTotals() = runComposeUiTest {
        val s = session()
        runBlocking { seedLedger(s.db, clock) }
        val vm = homeVm(s)
        themed {
            val state by vm.state.collectAsState()
            HomeScreen(state = state, onLoadMore = {}, onOpenEntry = {}, onEditEntry = {}, onDelete = {}, onUndoDelete = {}, onOpenDataHealth = {}, onBackUpNow = {}, onAddEntry = {})
        }
        waitForTag("entry-list")
        waitForTag("day-total-2026-12-10") // the first load has landed; the list shows before it does
        onNodeWithTag("balance").assertTextEquals("₹44,583")
        onNodeWithTag("day-total-2026-12-10").assertTextContains("₹907", substring = true)
        onNodeWithText("Today").assertIsDisplayed()
        onNodeWithText("Hi, Asha").assertIsDisplayed()
    }

    @Test fun swipeLeftDeletesWithUndo() = runComposeUiTest {
        val s = session()
        val ids = runBlocking { seedLedger(s.db, clock) }
        val vm = homeVm(s)
        var confirms = 0
        val haptics = object : com.aditya.houseledger.platform.Haptics {
            override fun tick() = Unit
            override fun confirm() { confirms++ }
        }
        themed {
            CompositionLocalProvider(com.aditya.houseledger.platform.LocalHaptics provides haptics) {
                val state by vm.state.collectAsState()
                HomeScreen(
                    state = state, onLoadMore = {}, onOpenEntry = {}, onEditEntry = {},
                    onDelete = { vm.delete(it) }, onUndoDelete = { vm.undoDelete(it) },
                    onOpenDataHealth = {}, onBackUpNow = {}, onAddEntry = {},
                )
            }
        }
        val row = "entry-${ids.dmartExpense}"
        waitForTag(row)
        onNodeWithTag(row).performTouchInput { swipeLeft() }
        waitUntil(timeoutMillis = 10_000L) { onAllNodesWithTagCount(row) == 0 }
        assertEquals(1, confirms) // the delete buzz
        onNodeWithText("Entry deleted").assertIsDisplayed()
        onNodeWithText("Undo").assertIsDisplayed()
        onNodeWithText("Undo").performClick()
        waitForTag(row)
        val history = runBlocking { s.entries.historyOf(ids.dmartExpense).map { it.reason } }
        assertEquals(listOf(HistoryReason.DELETE, HistoryReason.UNDELETE), history.filter { it == HistoryReason.DELETE || it == HistoryReason.UNDELETE })
    }

    @Test fun swipeRightOpensEditAndTapOpensDetail() = runComposeUiTest {
        val s = session()
        val ids = runBlocking { seedLedger(s.db, clock) }
        val vm = homeVm(s)
        var edited: String? = null
        var opened: String? = null
        themed {
            val state by vm.state.collectAsState()
            HomeScreen(
                state = state, onLoadMore = {}, onOpenEntry = { opened = it }, onEditEntry = { edited = it },
                onDelete = {}, onUndoDelete = {}, onOpenDataHealth = {}, onBackUpNow = {}, onAddEntry = {},
            )
        }
        val row = "entry-${ids.milkExpense}"
        waitForTag(row)
        onNodeWithTag(row).performTouchInput { swipeRight() }
        waitUntil(timeoutMillis = 10_000L) { edited != null }
        assertEquals(ids.milkExpense, edited)
        onNodeWithTag(row).assertIsDisplayed() // snapped back, not removed
        onNodeWithTag(row).performClick()
        assertEquals(ids.milkExpense, opened)
    }

    @Test fun syncDotLabels() = runComposeUiTest {
        var status = androidx.compose.runtime.mutableStateOf(SyncStatus.SYNCED)
        var taps = 0
        themed { SyncDot(status.value, onClick = { taps++ }) }
        onNodeWithContentDescription("Synced").assertIsDisplayed()
        status.value = SyncStatus.PENDING
        onNodeWithContentDescription("Changes waiting to upload").assertIsDisplayed()
        status.value = SyncStatus.FAILED
        onNodeWithContentDescription("Sync failed, open Data health").performClick()
        assertEquals(1, taps)
    }

    @Test fun emptyHouseholdState() = runComposeUiTest {
        var added = 0
        themed {
            HomeScreen(
                state = HomeUiState(loading = false, greetingName = "Asha"), onLoadMore = {}, onOpenEntry = {}, onEditEntry = {},
                onDelete = {}, onUndoDelete = {}, onOpenDataHealth = {}, onBackUpNow = {}, onAddEntry = { added++ },
            )
        }
        onNodeWithText("Add your first entry").assertIsDisplayed()
        onNodeWithText("Add entry").performClick()
        assertEquals(1, added)
    }

    @Test fun emptyFilteredMonthState() = runComposeUiTest {
        themed {
            HomeScreen(
                state = HomeUiState(loading = false), monthLabel = "November", onLoadMore = {}, onOpenEntry = {}, onEditEntry = {},
                onDelete = {}, onUndoDelete = {}, onOpenDataHealth = {}, onBackUpNow = {}, onAddEntry = {},
            )
        }
        onNodeWithText("Nothing in November").assertIsDisplayed()
    }

    @Test fun reminderBannerShownWhenDue() = runComposeUiTest {
        var backups = 0
        themed {
            HomeScreen(
                state = HomeUiState(loading = false, showBackupReminder = true, backupAgeDays = 9), onLoadMore = {}, onOpenEntry = {},
                onEditEntry = {}, onDelete = {}, onUndoDelete = {}, onOpenDataHealth = {}, onBackUpNow = { backups++ }, onAddEntry = {},
            )
        }
        onNodeWithText("Your last off-phone backup was 9 days ago").assertIsDisplayed()
        onNodeWithText("Back up now").performClick()
        assertEquals(1, backups)
    }

    @Test fun reminderHiddenWhenNotDue() = runComposeUiTest {
        themed {
            HomeScreen(
                state = HomeUiState(loading = false, showBackupReminder = false), onLoadMore = {}, onOpenEntry = {},
                onEditEntry = {}, onDelete = {}, onUndoDelete = {}, onOpenDataHealth = {}, onBackUpNow = {}, onAddEntry = {},
            )
        }
        assertTrue(onAllNodesWithText("Back up now").fetchSemanticsNodes().isEmpty())
    }

    @Test fun errorShownInline() = runComposeUiTest {
        themed {
            HomeScreen(
                state = HomeUiState(loading = false, error = "Couldn't load your entries."), onLoadMore = {}, onOpenEntry = {},
                onEditEntry = {}, onDelete = {}, onUndoDelete = {}, onOpenDataHealth = {}, onBackUpNow = {}, onAddEntry = {},
            )
        }
        onNodeWithText("Couldn't load your entries.").assertIsDisplayed()
    }
}
