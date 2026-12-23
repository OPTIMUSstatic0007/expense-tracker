@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.health

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class ConflictHistoryTest : HealthHarness() {
    private fun ConflictHistoryViewModel_(s: AccountSession) = vm(ConflictHistoryViewModel::class) { ConflictHistoryViewModel(s, fixtureZone) }

    private fun androidx.compose.ui.test.ComposeUiTest.show(vm: ConflictHistoryViewModel) = setContent {
        HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { ConflictHistoryRoute(vm) }
    }

    /** This phone's version (amount 4,500) loses to another phone's newer one (9,900): the old one goes to history. */
    private fun withRemoteOverwrite(): Pair<AccountSession, String> = runBlocking {
        val s = session()
        val id = s.addExpense("tea")
        val local = s.db.entryDao().getById(id)!!
        clock.now += 1_000
        s.entries.applyRemote(local.copy(amountPaise = 9_900, sync = local.sync.copy(editedAt = clock.now, editedBy = "u2")), emptyList(), null)
        s to id
    }

    private fun historyId(s: AccountSession, id: String) =
        runBlocking { s.entries.historyOf(id).first { it.reason == HistoryReason.REMOTE_OVERWRITE }.historyId }

    @Test fun aLostVersionShowsWhatItWouldChangeAndCanBeUsed() = runComposeUiTest {
        val (s, id) = withRemoteOverwrite()
        val h = historyId(s, id)
        show(ConflictHistoryViewModel_(s))
        waitForTag("conflict-$h")
        onNodeWithText("Amount: ₹99 to ₹45").assertExists()
        onNodeWithTag("use-$h").assertIsEnabled().performClick()
        waitFor("the entry to take the old version") { runBlocking { s.db.entryDao().getById(id)!!.amountPaise } == 4_500L }
        // The version it replaced went to history, so this too can be undone.
        assertEquals(true, runBlocking { s.entries.historyOf(id).any { it.reason == HistoryReason.EDIT } })
        waitFor("the button to switch off once nothing differs") { runCatching { onNodeWithTag("use-$h").assertIsNotEnabled() }.isSuccess }
    }

    @Test fun anImportClashCanBeUsedToo() = runComposeUiTest {
        val s = session()
        val id = runBlocking { s.addExpense("tea") }
        val local = runBlocking { s.db.entryDao().getById(id)!! }
        runBlocking { s.entries.recordHistory(id, HistoryReason.IMPORT_CLASH, local.copy(amountPaise = 15_000)) }
        val h = runBlocking { s.entries.historyOf(id).single().historyId }
        show(ConflictHistoryViewModel_(s))
        waitForTag("conflict-$h")
        onNodeWithText("The old app's version", substring = true).assertExists()
        onNodeWithTag("use-$h").performClick()
        waitFor("the old app's amount") { runBlocking { s.db.entryDao().getById(id)!!.amountPaise } == 15_000L }
    }

    @Test fun aVersionWithoutItsCategoryIsNotOffered() = runComposeUiTest {
        val s = session()
        val id = runBlocking { s.addExpense("tea") }
        val local = runBlocking { s.db.entryDao().getById(id)!! }
        runBlocking { s.entries.recordHistory(id, HistoryReason.IMPORT_CLASH, local.copy(amountPaise = 15_000, categoryId = null)) }
        val h = runBlocking { s.entries.historyOf(id).single().historyId }
        show(ConflictHistoryViewModel_(s))
        waitForTag("conflict-$h")
        onNodeWithTag("use-$h").assertIsNotEnabled()
        onNodeWithText("This version has no category", substring = true).assertExists()
    }

    @Test fun aDeletedEntryCannotTakeAVersion() = runComposeUiTest {
        val (s, id) = withRemoteOverwrite()
        runBlocking { s.entries.softDelete(id) }
        val h = historyId(s, id)
        show(ConflictHistoryViewModel_(s))
        waitForTag("conflict-$h")
        onNodeWithTag("use-$h").assertIsNotEnabled()
        onNodeWithText("This entry is deleted", substring = true).assertExists()
    }

    @Test fun nothingLostShowsTheEmptyState() = runComposeUiTest {
        val s = session()
        show(ConflictHistoryViewModel_(s))
        waitFor("the empty state") { runCatching { onNodeWithText("Nothing lost a conflict").assertExists() }.isSuccess }
    }
}
