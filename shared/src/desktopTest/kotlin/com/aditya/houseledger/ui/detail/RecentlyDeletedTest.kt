package com.aditya.houseledger.ui.detail

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.entries.EntryDraft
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
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private object QuietPlatform : PlatformUi {
    override val reducedMotion = true
    override fun dynamicLightAccent(): Color? = null
}

@OptIn(ExperimentalTestApi::class)
class RecentlyDeletedTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = noonIst("2026-12-10")
    private val clock = FixedClock(t0)
    private val cloud = FakeCloudStore { clock.now }
    private val day = 24L * 60 * 60 * 1000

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
            .also { it.bootstrap.ensure(it.user) }
    }.also { sessions += it }

    private var vmCount = 0
    private fun vm(s: AccountSession, now: Flow<Long>, beforeLoad: suspend () -> Unit = {}): RecentlyDeletedViewModel =
        androidx.lifecycle.ViewModelProvider.create(store, object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras) =
                RecentlyDeletedViewModel(s, now, fixtureZone, beforeLoad) as T
        })["deleted${vmCount++}", RecentlyDeletedViewModel::class]

    private suspend fun AccountSession.addExpense(note: String): String {
        val wallet = db.walletDao().getAll().first()
        val category = db.categoryDao().getAll().first()
        return entries.add(EntryDraft(kind = EntryKind.EXPENSE, amountPaise = 4_500, walletId = wallet.id, categoryId = category.id, note = note, occurredAt = t0))
    }

    private suspend fun RecentlyDeletedViewModel.until(test: (RecentlyDeletedUi) -> Boolean): RecentlyDeletedUi =
        withTimeout(20_000) { state.first { !it.loading && test(it) } }

    @Test fun recentlyDeletedAgesOut() = runBlocking {
        val s = session()
        val id = s.addExpense("tea")
        s.entries.softDelete(id) // deleted at T = t0
        val now = MutableStateFlow(t0 + 29 * day)

        // The repository follows the latest `now`, not the time the flow was created.
        val seen = MutableStateFlow<List<EntryEntity>?>(null)
        val job = launch { s.entries.observeRecentlyDeleted(now).collect { seen.value = it } }
        try {
            assertEquals(listOf(id), withTimeout(20_000) { seen.first { !it.isNullOrEmpty() } }!!.map { it.id })
            now.value = t0 + 31 * day
            withTimeout(20_000) { seen.first { it != null && it.isEmpty() } }
        } finally {
            job.cancel()
        }
        assertNotNull(s.db.entryDao().getById(id)) // aged out of the list, never hard-deleted

        // The same through the screen's state holder.
        val vmNow = MutableStateFlow(t0 + 29 * day)
        val vm = vm(s, vmNow)
        assertEquals(listOf(id), vm.until { it.rows.isNotEmpty() }.rows.map { it.entry.id })
        vmNow.value = t0 + 31 * day
        assertTrue(vm.until { it.rows.isEmpty() }.rows.isEmpty())
    }

    @Test fun newestDeletionFirst() = runBlocking {
        val s = session()
        val a = s.addExpense("a")
        val b = s.addExpense("b")
        val c = s.addExpense("c")
        s.entries.softDelete(b); clock.now += 1000
        s.entries.softDelete(c); clock.now += 1000
        s.entries.softDelete(a)
        val ui = vm(s, MutableStateFlow(clock.now)).until { it.rows.size == 3 }
        assertEquals(listOf(a, c, b), ui.rows.map { it.entry.id })
    }

    @Test fun restoreFromRecentlyDeleted() = runBlocking {
        val s = session()
        val id = s.addExpense("tea")
        s.entries.softDelete(id)
        clock.now += 1000
        val vm = vm(s, MutableStateFlow(clock.now))
        vm.until { it.rows.size == 1 }
        vm.restore(id)
        val ui = vm.until { it.rows.isEmpty() }
        assertNull(ui.error)
        assertNull(s.db.entryDao().getById(id)!!.sync.deletedAt)
        assertEquals(listOf(HistoryReason.DELETE, HistoryReason.UNDELETE), s.entries.historyOf(id).map { it.reason })
    }

    @Test fun aLoadFailureShowsAnErrorAndTheNextChangeRecovers() = runBlocking {
        val s = session()
        val id = s.addExpense("tea")
        var failures = 1
        val vm = vm(s, MutableStateFlow(clock.now)) { if (failures-- > 0) error("disk went away") }
        val failed = withTimeout(20_000) { vm.state.first { it.error != null } }
        assertEquals("Couldn't load your deleted entries.", failed.error)
        s.entries.softDelete(id)
        val ok = vm.until { it.rows.size == 1 }
        assertNull(ok.error)
    }

    @Test fun screenListsRowsAndRestoreWorks() = runComposeUiTest {
        val s = session()
        val id = runBlocking { s.addExpense("tea").also { s.entries.softDelete(it) } }
        val vm = vm(s, MutableStateFlow(clock.now))
        setContent {
            HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
                val ui by vm.state.collectAsState()
                RecentlyDeletedScreen(ui, onRestore = vm::restore)
            }
        }
        waitUntil(timeoutMillis = 10_000L) { onAllNodesWithTag("deleted-$id").fetchSemanticsNodes().size == 1 }
        onNodeWithText("₹45").assertIsDisplayed()
        onNodeWithTag("restore-$id").performClick()
        waitUntil(timeoutMillis = 10_000L) { runBlocking { s.db.entryDao().getById(id)!!.sync.deletedAt } == null }
        waitUntil(timeoutMillis = 10_000L) { onNodeWithText("Nothing deleted lately").isDisplayedSafe() }
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.isDisplayedSafe() =
        try { assertIsDisplayed(); true } catch (e: AssertionError) { false }
}
