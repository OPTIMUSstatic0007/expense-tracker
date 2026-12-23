package com.aditya.houseledger.ui.add

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeDown
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.platform.Haptics
import com.aditya.houseledger.platform.LocalHaptics
import com.aditya.houseledger.platform.PlatformUi
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.testSessionManager
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.ScreenThread
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private class Platform(override val reducedMotion: Boolean) : PlatformUi {
    override fun dynamicLightAccent(): Color? = null
}

private class RecordingHaptics : Haptics {
    var ticks = 0
    var confirms = 0
    override fun tick() { ticks++ }
    override fun confirm() { confirms++ }
}

@OptIn(ExperimentalTestApi::class, kotlin.time.ExperimentalTime::class)
class AddEntrySheetTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val clock = FixedClock(noonIst("2026-12-10"))
    private val cloud = FakeCloudStore { clock.now }
    private val store = ViewModelStore()
    private val sessions = mutableListOf<AccountSession>()
    private val haptics = RecordingHaptics()

    @Before fun mainDispatcher() = Dispatchers.setMain(ScreenThread)

    /** View models stop while Main is still set, then the databases close. */
    @After fun tearDown() {
        store.clear()
        runBlocking { sessions.forEach { it.shutdown() } }
        Dispatchers.resetMain()
    }

    private fun session(): AccountSession = runBlocking {
        val s = testSessionManager(tmp.root, clock, cloud).signIn(SignedInUser("A", "Asha Rao", "a@example.com"))
        s.bootstrap.ensure(s.user)
        sessions += s
        s
    }

    private var n = 0
    private fun vm(s: AccountSession, editId: String? = null): AddEntryViewModel =
        ViewModelProvider.create(store, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras) =
                AddEntryViewModel(s, editId, fixtureZone) as T
        })["vm${n++}", AddEntryViewModel::class]

    private class Shown { var open by mutableStateOf(true) }

    private fun ComposeUiTest.show(vm: AddEntryViewModel, reduced: Boolean = true, quickAdd: QuickAddBinding? = null): Shown {
        val shown = Shown()
        setContent {
            HouseLedgerTheme(ThemeMode.LIGHT, Platform(reduced), systemDark = false) {
                CompositionLocalProvider(LocalHaptics provides haptics) {
                    if (shown.open) AddEntrySheetHost(vm, onClose = { shown.open = false }, quickAdd = quickAdd)
                }
            }
        }
        waitUntil(timeoutMillis = 10_000L) { count("save") == 1 }
        return shown
    }

    private fun ComposeUiTest.count(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size
    private fun ComposeUiTest.type(digits: String) = digits.forEach { onNodeWithTag(if (it == '.') "pad-dot" else "pad-$it").performClick() }

    @Test fun typeAmountPickCategorySave() = runComposeUiTest {
        val s = session()
        val upi = runBlocking { s.db.walletDao().getAll().first { it.name == "UPI" } }
        runBlocking { s.db.syncStateDao().upsert(SyncStateEntity(LAST_WALLET_KEY, upi.id)) }
        val shown = show(vm(s))

        type("845")
        onNodeWithTag("save").assertTextContains("Save ₹845")
        onNodeWithText("Groceries", substring = true).performClick()
        onNodeWithTag("save").performClick()

        waitUntil(timeoutMillis = 10_000L) { !shown.open }
        val entry = runBlocking { s.db.entryDao().getAll().single() }
        assertEquals(84500L, entry.amountPaise)
        assertEquals(upi.id, entry.walletId)
        assertEquals(runBlocking { s.db.categoryDao().getAll().first { it.name == "Groceries" }.id }, entry.categoryId)
        assertEquals(0, count("add-sheet"))
        assertEquals(3, haptics.ticks)
        assertEquals(1, haptics.confirms)
    }

    @Test fun saveIsDisabledOnceSavedSoADoubleTapWritesOnce() = runComposeUiTest {
        val s = session()
        val v = vm(s)
        show(v)
        type("845")
        onNodeWithText("Groceries", substring = true).performClick()
        onNodeWithTag("save").performClick()
        waitUntil(timeoutMillis = 10_000L) { v.ui.value.saved }
        runCatching { onNodeWithTag("save").performClick() }
        waitUntil(timeoutMillis = 10_000L) { count("add-sheet") == 0 }
        assertEquals(1, runBlocking { s.db.entryDao().getAll().size })
    }

    @Test fun missingCategoryShowsInlineError() = runComposeUiTest {
        val s = session()
        show(vm(s))
        type("5")
        onNodeWithTag("save").performClick()
        waitUntil(timeoutMillis = 10_000L) { count("error-category") == 1 }
        onNodeWithTag("error-category").assertTextContains("Pick a category")
        assertEquals(0, count("error-amount"))
        assertEquals(1, count("add-sheet"))
        assertEquals(0, runBlocking { s.db.entryDao().getAll().size })
        // Picking one clears the message.
        onNodeWithText("Groceries", substring = true).performClick()
        waitUntil(timeoutMillis = 10_000L) { count("error-category") == 0 }
    }

    @Test fun missingAmountShowsInlineErrorNextToTheAmount() = runComposeUiTest {
        val s = session()
        show(vm(s))
        onNodeWithText("Groceries", substring = true).performClick()
        onNodeWithTag("save").performClick()
        waitUntil(timeoutMillis = 10_000L) { count("error-amount") == 1 }
        onNodeWithTag("error-amount").assertTextContains("Enter an amount")
    }

    @Test fun noteFieldAlwaysVisible() = runComposeUiTest {
        val s = session()
        show(vm(s))
        onNodeWithTag("note-field").assertIsDisplayed()
    }

    @Test fun typeItLineShowsOnlyWithABinding() = runComposeUiTest {
        val s = session()
        show(vm(s))
        assertEquals(0, count("type-it"))
    }

    @Test fun typeItLineShowsWhenABindingIsProvided() = runComposeUiTest {
        val s = session()
        show(vm(s), quickAdd = QuickAddBinding { _, current -> current })
        onNodeWithTag("type-it").assertIsDisplayed()
    }

    @Test fun dismissWithChangesAsksToConfirm() = runComposeUiTest {
        val s = session()
        val shown = show(vm(s))
        type("5")

        onNodeWithTag("sheet-handle").performTouchInput { swipeDown() }
        waitUntil(timeoutMillis = 10_000L) { onAllNodesWithText("Discard this entry?").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(shown.open)
        onNodeWithText("Keep editing").performClick()
        waitUntil(timeoutMillis = 10_000L) { onAllNodesWithText("Discard this entry?").fetchSemanticsNodes().isEmpty() }
        assertTrue(shown.open)
        onNodeWithTag("amount").assertTextContains("5", substring = true)

        // The scrim is the part of the screen above the sheet.
        onNodeWithTag("sheet-scrim").performTouchInput { click(androidx.compose.ui.geometry.Offset(width / 2f, 10f)) }
        waitUntil(timeoutMillis = 10_000L) { onAllNodesWithText("Discard this entry?").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Discard").performClick()
        waitUntil(timeoutMillis = 10_000L) { !shown.open }
        assertEquals(0, runBlocking { s.db.entryDao().getAll().size })
    }

    @Test fun editingLoadsTheEntryAndSavesChanges() = runComposeUiTest {
        val s = session()
        val wallet = runBlocking { s.db.walletDao().getAll().first() }
        val cat = runBlocking { s.db.categoryDao().getAll().first { it.name == "Medical" } }
        val id = runBlocking {
            s.entries.add(com.aditya.houseledger.entries.EntryDraft(com.aditya.houseledger.data.EntryKind.EXPENSE, 84505, wallet.id, categoryId = cat.id, note = "tablets", occurredAt = noonIst("2026-12-05")))
        }
        val shown = show(vm(s, id))
        onNodeWithTag("amount").assertTextContains("₹845.05")
        onNodeWithTag("save").assertTextContains("Save ₹845.05")
        onNodeWithTag("note-field").performTextReplacement("tablets and syrup")
        onNodeWithTag("save").performClick()
        waitUntil(timeoutMillis = 10_000L) { !shown.open }
        val after = runBlocking { s.db.entryDao().getAll().single() }
        assertEquals("tablets and syrup", after.note)
        assertEquals(84505L, after.amountPaise)
    }

    @Test fun dateLabelsAndPickedDatesKeepTheTimeOfDay() {
        val now = noonIst("2026-12-10")
        assertEquals("Today", dateLabel(now, now, fixtureZone))
        assertEquals("Yesterday", dateLabel(noonIst("2026-12-09"), now, fixtureZone))
        assertEquals("3 Dec", dateLabel(noonIst("2026-12-03"), now, fixtureZone))
        assertEquals("30 Dec 2025", dateLabel(noonIst("2025-12-30"), now, fixtureZone))
        val picked = noonIst("2026-12-05") // any instant; the picker reports the chosen day at UTC midnight
        val utcMidnight = kotlin.time.Instant.parse("2026-11-28T00:00:00Z").toEpochMilliseconds()
        assertEquals(noonIst("2026-11-28"), withDate(picked, utcMidnight, fixtureZone))
    }

    @Test fun dismissWithoutChangesClosesAtOnce() = runComposeUiTest {
        val s = session()
        val shown = show(vm(s))
        onNodeWithTag("sheet-handle").performTouchInput { swipeDown() }
        waitUntil(timeoutMillis = 10_000L) { !shown.open }
        assertEquals(0, onAllNodesWithText("Discard this entry?").fetchSemanticsNodes().size)
    }

    @Test fun dismissWithChangesAsksToConfirmWithMotionOn() = runComposeUiTest {
        val s = session()
        val shown = show(vm(s), reduced = false)
        type("5")
        onNodeWithTag("add-sheet").performTouchInput { swipeDown() }
        waitUntil(timeoutMillis = 10_000L) { onAllNodesWithText("Discard this entry?").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(shown.open)
        onNodeWithText("Discard").performClick()
        waitUntil(timeoutMillis = 10_000L) { !shown.open }
    }
}
