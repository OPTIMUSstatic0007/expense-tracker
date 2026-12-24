package com.aditya.houseledger.ui.nav

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.performTextInput
import kotlin.test.assertTrue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.backup.points.RestorePoint
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.legacy.LEGACY_FIRST_IMPORT_KEY
import com.aditya.houseledger.platform.PlatformUi
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.StartPhase
import com.aditya.houseledger.session.testSessionManager
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Stands in for the system back gesture: desktop has none, so the test fires the active BackHandler itself. */
private class TestLifecycle : androidx.lifecycle.LifecycleOwner {
    override val lifecycle = androidx.lifecycle.LifecycleRegistry.createUnsafe(this).also { it.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
}

private class TestViewModelStoreOwner : androidx.lifecycle.ViewModelStoreOwner {
    override val viewModelStore = androidx.lifecycle.ViewModelStore()
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private class TestBackDispatcher : androidx.compose.ui.backhandler.BackGestureDispatcher() {
    fun back() {
        activeListener?.let { it.onStarted(); it.onCompleted() }
    }
}

private object FakePlatform : PlatformUi {
    override val reducedMotion = true
    override fun dynamicLightAccent(): Color? = null
}

private object AnimatedPlatform : PlatformUi {
    override val reducedMotion = false
    override fun dynamicLightAccent(): Color? = null
}

@OptIn(ExperimentalTestApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class RootScreenTest {
    private val backDispatcher = TestBackDispatcher()
    private val lifecycleOwner = TestLifecycle()
    private val hostOwner = TestViewModelStoreOwner()
    private val dir = Files.createTempDirectory("root-screen").toFile()
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val sessions: SessionManager = testSessionManager(dir, clock, FakeCloudStore { clock.now })
    private val ana = SignedInUser("uA", "Asha", "a@example.com")

    private val user = MutableStateFlow<SignedInUser?>(null)
    private val phase = MutableStateFlow<StartPhase>(StartPhase.SignedOut)
    private val lastError = MutableStateFlow<String?>(null)
    private val session = MutableStateFlow<AccountSession?>(null)
    private val locked = MutableStateFlow<Boolean?>(false)
    private val external = com.aditya.houseledger.platform.ExternalActions()
    private var signInClicks = 0
    private var retries = 0
    private var exported: RestorePoint? = null
    private val points = listOf(RestorePoint("p1", PointKind.SCHEDULED, "daily", noonIst("2026-12-09"), "p1.db", true, 4096))

    @BeforeTest fun mainDispatcher() = kotlinx.coroutines.Dispatchers.setMain(com.aditya.houseledger.testing.ScreenThread)

    @AfterTest fun tearDown() {
        // View models stop and the database closes while Main is still set; only then is Main reset.
        hostOwner.viewModelStore.clear()
        runBlocking { sessions.signOut() }
        kotlinx.coroutines.Dispatchers.resetMain()
        dir.deleteRecursively()
    }

    private fun signedInWithOpenSession() = runBlocking {
        user.value = ana
        session.value = sessions.signIn(ana)
        phase.value = StartPhase.Open
        session.value!!
    }

    private fun androidx.compose.ui.test.ComposeUiTest.show(platform: PlatformUi = FakePlatform) = setContent {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.backhandler.LocalBackGestureDispatcher provides backDispatcher,
            androidx.lifecycle.compose.LocalLifecycleOwner provides lifecycleOwner,
            androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner provides hostOwner,
        ) {
            HouseLedgerTheme(ThemeMode.LIGHT, platform, systemDark = false) {
                RootScreen(
                    inputs = RootInputs(user, phase, lastError, session, locked, external),
                    actions = RootActions(
                        signIn = { signInClicks++ },
                        retry = { retries++ },
                        listRestorePoints = { points },
                        exportRestorePoint = { _, p -> exported = p },
                    ),
                )
            }
        }
    }

    private suspend fun finishSetup(s: AccountSession) {
        seedLedger(s.db, clock)
        s.db.syncStateDao().upsert(SyncStateEntity(LEGACY_FIRST_IMPORT_KEY, "true"))
    }

    @Test
    fun signedOutShowsSignIn() = runComposeUiTest {
        show()
        onNodeWithText("Sign in with Google").assertIsDisplayed()
        onNodeWithText("Sign in with Google").performClick()
        assertEquals(1, signInClicks)
        assertEquals(0, onAllNodesWithTagCount("title-home"))
    }

    private fun androidx.compose.ui.test.ComposeUiTest.shows(tag: String) = onAllNodesWithTagCount(tag) > 0

    /** "Add entry" from the widget while locked: nothing is shown until the unlock, then the sheet opens, once. */
    @Test
    fun externalAddEntryWaitsForUnlockAndNothingIsShownBefore() = runComposeUiTest {
        val s = signedInWithOpenSession(); runBlocking { finishSetup(s) }
        locked.value = null
        external.requestAddEntry()
        show()
        waitForIdle()
        assertTrue(!shows("lock-screen") && !shows("title-home"))
        locked.value = true
        waitUntil(timeoutMillis = 10_000L) { shows("lock-screen") }
        assertTrue(!shows("add-sheet") && !shows("title-home"))
        assertEquals(0, onAllNodesWithText("₹", substring = true).fetchSemanticsNodes().size)
        locked.value = false
        waitUntil(timeoutMillis = 10_000L) { shows("type-it") }
        assertEquals(false, external.addEntry.value)
    }

    /** Locking half way through an entry keeps what was entered. */
    @Test
    fun lockingKeepsAHalfTypedEntry() = runComposeUiTest {
        val s = signedInWithOpenSession(); runBlocking { finishSetup(s) }
        external.requestAddEntry()
        show()
        waitUntil(timeoutMillis = 10_000L) { shows("type-it") }
        onNodeWithTag("type-it").performTextInput("845 dmart")
        onNodeWithTag("note-field").performTextInput("weekly shop")
        locked.value = true
        waitUntil(timeoutMillis = 10_000L) { shows("lock-screen") }
        assertTrue(!shows("add-sheet"))
        assertEquals(0, onAllNodesWithText("weekly shop").fetchSemanticsNodes().size)
        locked.value = false
        waitUntil(timeoutMillis = 10_000L) { shows("type-it") }
        onNodeWithTag("type-it").assertTextContains("845 dmart")
        onNodeWithTag("note-field").assertTextContains("weekly shop")
        onNodeWithTag("save").assertTextContains("Save ₹845")
    }

    @Test
    fun onboardingShowsProgressThenHome() = runComposeUiTest {
        val s = signedInWithOpenSession()
        show()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithText("Setting up your household").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Setting up your household").assertIsDisplayed()
        onNodeWithText("Importing from the old app").assertIsDisplayed()
        runBlocking { finishSetup(s) }
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("title-home") == 1 }
        onNodeWithTag("title-home").assertIsDisplayed()
    }

    @Test
    fun onboardingErrorShowsRetry() = runComposeUiTest {
        signedInWithOpenSession()
        lastError.value = "FirebaseException: offline"
        show()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithText("Couldn't finish setting up", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, onAllNodesWithText("Firebase", substring = true).fetchSemanticsNodes().size)
        onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun aLaterFailedRunNeverBringsOnboardingBack() = runComposeUiTest {
        val s = signedInWithOpenSession()
        runBlocking { finishSetup(s) }
        lastError.value = "FirebaseException: offline"
        show()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("title-home") == 1 }
        assertEquals(0, onAllNodesWithText("Setting up your household").fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithText("Retry").fetchSemanticsNodes().size)
    }

    @Test
    fun bottomBarNavigates() = runComposeUiTest {
        val s = signedInWithOpenSession()
        runBlocking { finishSetup(s) }
        show()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("title-home") == 1 }
        onNodeWithTag("tab-insights").performClick()
        onNodeWithTag("title-insights").assertIsDisplayed()
        // The tab is the real Insights screen, showing the seeded month.
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("insights-content") == 1 }

        onNodeWithTag("tab-add").performClick()
        onNodeWithTag("add-sheet").assertIsDisplayed()

        onRootBack()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("add-sheet") == 0 }
        onNodeWithTag("title-insights").assertIsDisplayed()

        onRootBack()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("title-home") == 1 }
    }

    @Test
    fun budgetsShowsItsEmptyStateAndMoreListsItsItems() = runComposeUiTest {
        val s = signedInWithOpenSession()
        runBlocking { finishSetup(s) }
        show()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("title-home") == 1 }
        onNodeWithTag("tab-budgets").performClick()
        onNodeWithText("No budgets yet").assertIsDisplayed()
        onNodeWithTag("tab-more").performClick()
        listOf("Data health", "Recently deleted", "Backup", "Switching from the old app", "Settings").forEach {
            onNodeWithText(it).assertIsDisplayed()
        }
        assertEquals(0, onAllNodesWithText("Debug").fetchSemanticsNodes().size)
    }

    @Test
    fun homeRowOpensDetailAndBackReturns() = runComposeUiTest {
        val s = signedInWithOpenSession()
        runBlocking { finishSetup(s) }
        show()
        openDetailAndBack(s)
    }

    /** With motion on, the row-to-detail shared transition runs; the screens must still arrive and leave cleanly. */
    @Test
    fun homeRowOpensDetailAndBackReturnsWithMotionOn() = runComposeUiTest {
        val s = signedInWithOpenSession()
        runBlocking { finishSetup(s) }
        show(AnimatedPlatform)
        openDetailAndBack(s)
    }

    private fun androidx.compose.ui.test.ComposeUiTest.openDetailAndBack(s: AccountSession) {
        val id = runBlocking { s.db.entryDao().getAll().first { it.payee == "DMart" }.id }
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("entry-$id") == 1 }
        onNodeWithTag("entry-$id").performClick()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("detail-amount") == 1 }
        onNodeWithText("History").assertIsDisplayed()
        onNodeWithTag("detail-edit").performClick() // the edit sheet opens over the detail
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("add-sheet") == 1 }
        onRootBack()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("add-sheet") == 0 }
        onNodeWithTag("detail-amount").assertIsDisplayed()
        onRootBack()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("title-home") == 1 && onAllNodesWithTagCount("detail-amount") == 0 }
    }

    @Test
    fun recentlyDeletedOpensFromMoreAndBackReturns() = runComposeUiTest {
        val s = signedInWithOpenSession()
        runBlocking {
            finishSetup(s)
            s.entries.softDelete(s.db.entryDao().getAll().first { it.payee == "DMart" }.id)
        }
        show()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("title-home") == 1 }
        onNodeWithTag("tab-more").performClick()
        onNodeWithText("Recently deleted").performClick()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("deleted-list") == 1 }
        onRootBack()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("deleted-list") == 0 }
        onNodeWithTag("title-more").assertIsDisplayed()
    }

    @Test
    fun dataHealthOpensFromMoreAndFromTheSyncDotAndBackReturns() = runComposeUiTest {
        val s = signedInWithOpenSession()
        runBlocking { finishSetup(s) }
        show()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("title-home") == 1 }
        onNodeWithTag("tab-more").performClick()
        onNodeWithText("Data health").performClick()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("health-list") == 1 }
        onRootBack()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("health-list") == 0 }
        onNodeWithTag("title-more").assertIsDisplayed()

        onNodeWithTag("tab-home").performClick()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("sync-dot") == 1 }
        onNodeWithTag("sync-dot").performClick()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("health-list") == 1 }
    }

    @Test
    fun switchingOpensFromMore() = runComposeUiTest {
        val s = signedInWithOpenSession()
        runBlocking { finishSetup(s) }
        show()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("title-home") == 1 }
        onNodeWithTag("tab-more").performClick()
        onNodeWithText("Switching from the old app").performClick()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("switching-list") == 1 }
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("step-1") == 1 }
        onRootBack()
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithTagCount("switching-list") == 0 }
    }

    @Test
    fun recoveryScreenListsPointsAndNeverOffersEmptyStart() = runComposeUiTest {
        user.value = ana
        phase.value = StartPhase.OpenFailed("uA", "database disk image is malformed")
        show()
        onNodeWithText("Try again").assertIsDisplayed()
        assertEquals(0, onAllNodesWithText("malformed", substring = true).fetchSemanticsNodes().size)
        waitUntil(timeoutMillis = 5_000L) { onAllNodesWithText("Export restore point").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Export restore point").performClick()
        assertEquals("p1", exported?.id)
        onNodeWithText("Try again").performClick()
        assertEquals(1, retries)
        assertFalse(onAllNodesWithText("Start fresh", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty())
        assertFalse(onAllNodesWithText("empty", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty())
    }

    private fun androidx.compose.ui.test.ComposeUiTest.onAllNodesWithTagCount(tag: String) =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size


    private fun androidx.compose.ui.test.ComposeUiTest.onRootBack() {
        runOnUiThread { backDispatcher.back() }
        waitForIdle()
    }
}
