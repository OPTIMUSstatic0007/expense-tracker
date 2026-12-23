package com.aditya.houseledger.ui.detail

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.room.useWriterConnection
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

private object Quiet : PlatformUi {
    override val reducedMotion = true
    override fun dynamicLightAccent(): Color? = null
}

@OptIn(ExperimentalTestApi::class)
class EntryDetailTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val clock = FixedClock(noonIst("2026-12-10"))
    private val cloud = FakeCloudStore { clock.now }
    private val minute = 60_000L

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
    private fun vm(s: AccountSession, id: String, beforeLoad: suspend () -> Unit = {}): EntryDetailViewModel =
        androidx.lifecycle.ViewModelProvider.create(store, object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras) =
                EntryDetailViewModel(s, id, fixtureZone, beforeLoad) as T
        })["detail${vmCount++}", EntryDetailViewModel::class]

    private suspend fun AccountSession.addExpense(note: String, paise: Long = 12_500, categoryName: String? = null, walletName: String? = null): String {
        val wallet = walletName?.let { n -> db.walletDao().getAll().first { it.name == n } } ?: db.walletDao().getAll().first()
        val category = categoryName?.let { n -> db.categoryDao().getAll().first { it.name == n } } ?: db.categoryDao().getAll().first()
        return entries.add(
            EntryDraft(kind = EntryKind.EXPENSE, amountPaise = paise, walletId = wallet.id, categoryId = category.id, note = note, occurredAt = this@EntryDetailTest.clock.now),
        )
    }

    private suspend fun AccountSession.editNote(id: String, note: String) {
        this@EntryDetailTest.clock.now += minute
        entries.update(db.entryDao().getById(id)!!.copy(note = note))
    }

    private suspend fun EntryDetailViewModel.until(timeoutMs: Long = 20_000, test: (EntryDetailUi) -> Boolean): EntryDetailUi =
        withTimeout(timeoutMs) { state.first { !it.loading && test(it) } }

    @Test fun historyShowsChangesAndRestoresOldVersion() = runBlocking {
        val s = session()
        val id = s.addExpense("note zero")
        s.editNote(id, "note one")
        s.editNote(id, "note two")
        val vm = vm(s, id)

        val ui = vm.until { it.history.size == 2 }
        assertEquals("note two", ui.entry!!.note)
        // Newest first: the version that was current before the second edit, then the original.
        assertEquals(listOf(HistoryReason.EDIT, HistoryReason.EDIT), ui.history.map { it.reason })
        assertEquals(listOf("note one", "note zero"), ui.history.map { it.snapshot!!.note })
        val oldest = ui.history.last()
        assertEquals(listOf(FieldChange("Note", "note zero", "note one")), oldest.changes)
        assertTrue(oldest.canUse)

        vm.useVersion(oldest.historyId)
        val after = vm.until { it.history.size == 3 && it.entry!!.note == "note zero" }
        assertEquals("note zero", s.db.entryDao().getById(id)!!.note)
        // The state that was current before "Use this version" is itself in history, as a normal edit.
        assertEquals(listOf("note two", "note one", "note zero"), after.history.map { it.snapshot!!.note })
        assertTrue(after.history.all { it.reason == HistoryReason.EDIT })
        assertEquals(3, s.entries.historyOf(id).count { it.reason == HistoryReason.EDIT })
        assertFalse(after.busy)
        assertNull(after.error)
    }

    @Test fun showsNamesNotIdsAndWhoEdited() = runBlocking {
        val s = session()
        val id = s.addExpense("weekly", categoryName = "Groceries", walletName = "UPI")
        val ui = vm(s, id).until { it.entry != null }
        assertEquals("Groceries", ui.categoryName)
        assertEquals("UPI", ui.walletName)
        assertEquals("Asha Rao", ui.creatorName)
        assertTrue(ui.editedLabel.startsWith("Edited by Asha Rao, 10 Dec 2026"), ui.editedLabel)
        assertTrue(ui.canEdit)
    }

    @Test fun removedCategoryWalletAndTagsStillShowAsNames() = runBlocking {
        val s = session()
        val id = s.addExpense("old", categoryName = "Groceries", walletName = "UPI")
        s.editNote(id, "new")
        // The category and wallet the entry (and its history) point to are soft-deleted afterwards.
        val cat = s.db.entryDao().getById(id)!!.categoryId!!
        val wallet = s.db.entryDao().getById(id)!!.walletId
        s.db.categoryDao().getById(cat)!!.let { s.db.categoryDao().upsert(it.copy(sync = it.sync.copy(deletedAt = clock.now))) }
        s.db.walletDao().getById(wallet)!!.let { s.db.walletDao().upsert(it.copy(sync = it.sync.copy(deletedAt = clock.now))) }
        val ui = vm(s, id).until { it.history.isNotEmpty() }
        assertEquals("Groceries (removed)", ui.categoryName)
        assertEquals("UPI (removed)", ui.walletName)
        assertTrue(ui.history.single().canUse)
        val v = vm(s, id)
        v.useVersion(ui.history.single().historyId)
        v.until { it.entry!!.note == "old" }
        // A category or wallet that is gone entirely never shows its id.
        s.db.useWriterConnection { it.usePrepared("DELETE FROM categories WHERE id = '$cat'") { stmt -> stmt.step() } }
        val gone = vm(s, id).until { it.entry != null }
        assertEquals("Unknown category", gone.categoryName)
    }

    @Test fun missingEntryIsReportedNotCrashed() = runBlocking {
        val s = session()
        val ui = vm(s, "no-such-id").until { it.missing }
        assertNull(ui.entry)
        assertTrue(ui.history.isEmpty())
    }

    @Test fun aLoadFailureShowsAnErrorAndTheNextChangeRecovers() = runBlocking {
        val s = session()
        val id = s.addExpense("first")
        var failures = 1
        val vm = vm(s, id) { if (failures-- > 0) error("disk went away") }
        val failed = withTimeout(20_000) { vm.state.first { it.error != null } }
        assertEquals("Couldn't load this entry.", failed.error)
        // The collector is still alive: the next write loads cleanly and clears the error.
        s.editNote(id, "second")
        val ok = vm.until { it.entry?.note == "second" }
        assertNull(ok.error)
    }

    @Test fun screenShowsDetailAndUseThisVersionWorks() = runComposeUiTest {
        val s = session()
        val id = runBlocking {
            s.addExpense("note zero", paise = 1_234_550).also { s.editNote(it, "note one") }
        }
        val vm = vm(s, id)
        var edited: String? = null
        setContent {
            HouseLedgerTheme(ThemeMode.LIGHT, Quiet, systemDark = false) {
                val ui by vm.state.collectAsState()
                EntryDetailScreen(ui, onEdit = { edited = it }, onUseVersion = vm::useVersion)
            }
        }
        waitUntil(timeoutMillis = 10_000L) { onAllNodesWithText("History").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("detail-amount").assertIsDisplayed()
        onNodeWithText("Asha Rao").assertIsDisplayed()
        onNodeWithText("note one").assertIsDisplayed()
        onNodeWithTag("detail-edit").performClick()
        assertEquals(id, edited)
        onNodeWithText("Use this version").performScrollTo().performClick()
        waitUntil(timeoutMillis = 10_000L) { runBlocking { s.db.entryDao().getById(id)!!.note } == "note zero" }
        assertEquals(2, runBlocking { s.entries.historyOf(id).size })
    }
}
