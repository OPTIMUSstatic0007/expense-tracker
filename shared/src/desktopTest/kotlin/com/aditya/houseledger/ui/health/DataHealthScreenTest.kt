@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.health

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.legacy.LegacyTransaction
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.addOneEntry
import com.aditya.houseledger.session.csvImporter
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.RemoteDoc
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DataHealthScreenTest : HealthHarness() {
    private fun vm(s: AccountSession, files: FakeHealthFiles = FakeHealthFiles(), cloudTimeoutMs: Long = 10_000) =
        vm(DataHealthViewModel::class) { DataHealthViewModel(s, files = { files }, zone = fixtureZone, cloudTimeoutMs = cloudTimeoutMs) }

    private fun androidx.compose.ui.test.ComposeUiTest.show(vm: DataHealthViewModel, files: HealthFileActions) = setContent {
        HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
            DataHealthRoute(vm, files, onOpenImportReport = {}, onOpenConflicts = {})
        }
    }

    /** The list is lazy: bring the node into the composition before using it. */
    private fun androidx.compose.ui.test.ComposeUiTest.scrollTo(tag: String) {
        waitForTag("health-list")
        onNodeWithTag("health-list").performScrollToNode(hasTestTag(tag))
        waitForTag(tag)
    }

    /** A session whose one entry failed to upload. */
    private fun withFailedPush(): Pair<AccountSession, String> = runBlocking {
        val s = session()
        s.addOneEntry()
        val id = s.db.entryDao().getAll().single().id
        cloud.failNext(CloudCollection.ENTRIES, id, RuntimeException("quota exceeded"))
        s.engine.push()
        assertNotNull(s.db.syncFailureDao().getById("entries", id))
        s to id
    }

    @Test fun retryButtonRetriesFailure() = runComposeUiTest {
        val (s, id) = withFailedPush()
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("retry-entries-$id")
        onNodeWithText("quota exceeded", substring = true).assertExists()
        onNodeWithTag("health-verdict").assertTextContains("Your data is at risk", substring = true)

        onNodeWithTag("retry-entries-$id").performClick()
        waitFor("the failure row to disappear") { !has("failure-entries-$id") }
        assertNotNull(cloud.remote(s.db.householdDao().firstId()!!, CloudCollection.ENTRIES, id))
        assertEquals(false, s.db.entryDao().getById(id)!!.sync.dirty)
        assertNull(s.db.syncFailureDao().getById("entries", id))
    }

    @Test fun retryThatFailsAgainSaysSoAndKeepsTheRow() = runComposeUiTest {
        val (s, id) = withFailedPush()
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("retry-entries-$id")
        cloud.failNext(CloudCollection.ENTRIES, id, RuntimeException("still down"))
        onNodeWithTag("retry-entries-$id").performClick()
        waitForTag("health-message")
        onNodeWithTag("health-message").assertTextContains("Still couldn't upload it", substring = true)
        onNodeWithText("still down", substring = true).assertExists()
        assertEquals(2, s.db.syncFailureDao().getById("entries", id)!!.attempts)
    }

    @Test fun dismissRemovesTheFailureRowOnly() = runComposeUiTest {
        val (s, id) = withFailedPush()
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("dismiss-entries-$id")
        onNodeWithTag("dismiss-entries-$id").performClick()
        waitFor("the failure row to disappear") { !has("failure-entries-$id") }
        assertNull(s.db.syncFailureDao().getById("entries", id))
        assertEquals(true, s.db.entryDao().getById(id)!!.sync.dirty) // the change itself is still queued
        assertEquals(1, s.db.entryDao().getAll().size)
    }

    @Test fun aPullFailureRowCanBeRetriedFromTheScreen() = runComposeUiTest {
        val s = session(); runBlocking { s.addOneEntry(); s.engine.syncOnce() }
        val hid = runBlocking { s.db.householdDao().firstId()!! }
        cloud.setRemote(hid, CloudCollection.ENTRIES, RemoteDoc("bad", buildJsonObject { put("kind", "EXPENSE") }, null))
        runBlocking { s.engine.pull() }
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("retry-entries-bad")
        onNodeWithTag("retry-entries-bad").performClick()
        waitForTag("health-message")
        assertEquals(2, runBlocking { s.db.syncFailureDao().getById("entries", "bad") }!!.attempts) // retried, still broken
    }

    @Test fun offlineShowsCouldntReachTheCloudAndTheRestStillWorks() = runComposeUiTest {
        val s = session(); runBlocking { s.addOneEntry() }
        cloud.offline = true
        val files = FakeHealthFiles()
        val v = vm(s, files)
        show(v, files)
        runBlocking { withTimeout(10_000) { v.state.first { it.cloud == CloudCount.Unreachable } } }
        scrollTo("health-check-cloud")
        onNodeWithTag("health-cloud-count").assertTextContains("Couldn't reach the cloud", substring = true)
        onNodeWithTag("health-phone-count").assertTextContains("1", substring = true) // the rest of the screen is live
        onNodeWithTag("health-sync-now").assertIsEnabled()

        cloud.offline = false
        onNodeWithTag("health-sync-now").performClick()
        waitFor("sync to finish and the cloud count to arrive") { runCatching { onNodeWithTag("health-cloud-count").assertTextContains("1", substring = true) }.isSuccess && !has("health-check-cloud") }
        scrollTo("health-unsynced")
        onNodeWithTag("health-unsynced").assertTextContains("0", substring = true)
    }

    @Test fun aHangingCloudCallTimesOutWithoutBlockingTheScreen() = runComposeUiTest {
        val s = session()
        // A cloud that never answers: the count gives up after the (short, test) timeout.
        val slow = object : com.aditya.houseledger.sync.CloudStore by cloud {
            override suspend fun countLive(hid: String, collection: CloudCollection): Long { kotlinx.coroutines.awaitCancellation() }
        }
        val s2 = withSlowCloud(s, slow)
        val files = FakeHealthFiles()
        val v = vm(s2, files, cloudTimeoutMs = 300)
        show(v, files)
        waitForTag("health-phone-count") // the screen is up while the count is still pending
        runBlocking { withTimeout(10_000) { v.state.first { it.cloud == CloudCount.Unreachable } } }
        scrollTo("health-check-cloud")
        onNodeWithTag("health-cloud-count").assertTextContains("Couldn't reach the cloud", substring = true)
    }

    private fun withSlowCloud(s: AccountSession, slow: com.aditya.houseledger.sync.CloudStore): AccountSession = AccountSession(
        s.user, s.db, s.entries, s.ledger, s.points, s.bootstrap, s.clock, s.ids, slow,
    )

    @Test fun fileButtonsAreDisabledWithAReasonUntilBound() = runComposeUiTest {
        val s = session()
        val unbound = UnboundHealthFileActions
        show(vm(s), unbound)
        for (tag in listOf("health-export-backup", "health-restore-file", "health-export-csv")) {
            scrollTo(tag)
            onNodeWithTag(tag).assertIsNotEnabled()
            onNodeWithTag("$tag-reason").assertTextContains("file picker", substring = true)
        }
    }

    @Test fun boundFileButtonsCallTheSeam() = runComposeUiTest {
        val s = session()
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("health-export-backup")
        onNodeWithTag("health-export-backup").assertIsEnabled().performClick()
        scrollTo("health-restore-file")
        onNodeWithTag("health-restore-file").performClick()
        assertEquals(listOf("exportBackup", "restoreFromFile"), files.calls)
        assertTrue(!has("health-export-backup-reason"))
    }

    @Test fun restorePointsListedWithRestoreThroughTheSeam() = runComposeUiTest {
        val s = session()
        val point = runBlocking { s.points.create(com.aditya.houseledger.backup.points.PointKind.BEFORE_ACTION, "before test") }
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("restore-point-${point.id}")
        onNodeWithTag("restore-point-${point.id}").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf("restorePoint:${point.id}"), files.calls)
    }

    @Test fun csvExportUsesTheDateRangeAndTheSeam() = runComposeUiTest {
        val s = session()
        runBlocking {
            s.addExpense("in range")
            s.entries.add(com.aditya.houseledger.entries.EntryDraft(
                kind = com.aditya.houseledger.data.EntryKind.EXPENSE, amountPaise = 1_00, walletId = s.db.walletDao().getAll().first().id,
                categoryId = s.db.categoryDao().getAll().first().id, note = "too old", occurredAt = noonIst("2025-01-05"),
            ))
        }
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("csv-from")

        onNodeWithTag("csv-from").performTextInput("2026-13-45")
        scrollTo("health-export-csv")
        onNodeWithTag("health-export-csv").performClick()
        scrollTo("csv-error")
        assertTrue(files.savedCsv.isEmpty()) // nothing saved for a bad date

        scrollTo("csv-from")
        onNodeWithTag("csv-from").performTextClearance()
        onNodeWithTag("csv-from").performTextInput("2026-12-01")
        onNodeWithTag("csv-to").performTextInput("2026-12-31")
        scrollTo("health-export-csv")
        onNodeWithTag("health-export-csv").performClick()
        waitFor("the CSV to be saved") { files.savedCsv.isNotEmpty() }
        val (name, text) = files.savedCsv.single()
        assertEquals("HouseLedger-entries-2026-12-10.csv", name)
        assertTrue("in range" in text)
        assertTrue("too old" !in text)
        waitForTag("health-message")
        onNodeWithTag("health-message").assertTextContains("Saved 1 entry", substring = true)
    }

    @Test fun reimportShowsASummaryAndTheLastReport() = runComposeUiTest {
        val s = session()
        cloud.legacy["uA"] = listOf(LegacyTransaction("old1", 100.0, "Debit", "Groceries", "", noonIst("2026-11-02"), noonIst("2026-11-02"), false))
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("health-last-import")
        onNodeWithTag("health-last-import").assertTextContains("Nothing has been imported", substring = true)
        scrollTo("health-reimport")
        onNodeWithTag("health-reimport").performClick()
        waitForTag("health-message")
        onNodeWithTag("health-message").assertTextContains("1 new", substring = true)
        scrollTo("open-import-report")
        onNodeWithTag("health-last-import").assertTextContains("1 new", substring = true)
        assertNotNull(s.db.entryDao().getById("old1"))
    }

    @Test fun aSecondTapWhileBusyIsIgnored() = runBlocking {
        val s = session()
        cloud.legacy["uA"] = listOf(LegacyTransaction("old1", 100.0, "Debit", "Groceries", "", noonIst("2026-11-02"), noonIst("2026-11-02"), false))
        var reads = 0
        val counting = object : com.aditya.houseledger.sync.CloudStore by cloud {
            override suspend fun readLegacyTransactions(uid: String): List<LegacyTransaction> {
                reads++
                kotlinx.coroutines.delay(500)
                return cloud.readLegacyTransactions(uid)
            }
        }
        val v = vm(withSlowCloud(s, counting))
        withTimeout(20_000) { v.state.first { !it.loading } }
        v.reimport(); v.reimport() // a double tap
        withTimeout(20_000) { v.state.first { !it.busy && it.message != null } }
        assertEquals(1, reads)
    }

    @Test fun lostConflictCountShows() = runComposeUiTest {
        val s = session()
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("open-conflicts")
        onNodeWithTag("open-conflicts").assertTextContains("(0)", substring = true)
    }

    /** A session whose one failure is a cloud document this phone cannot read. */
    private fun withFailedPull(): AccountSession = runBlocking {
        val s = session(); s.addOneEntry(); s.engine.syncOnce()
        cloud.setRemote(s.db.householdDao().firstId()!!, CloudCollection.ENTRIES, RemoteDoc("bad", buildJsonObject { put("kind", "EXPENSE") }, null))
        s.engine.pull()
        assertNotNull(s.db.syncFailureDao().getById("entries", "bad"))
        s
    }

    @Test fun aDownloadFailureIsNamedAsOneAndCannotBeDismissed() = runComposeUiTest {
        val s = withFailedPull()
        val files = FakeHealthFiles()
        val v = vm(s, files)
        show(v, files)
        waitForTag("health-verdict")
        onNodeWithTag("health-verdict").assertTextContains("1 item in the cloud couldn't be read", substring = true)
        scrollTo("failure-entries-bad")
        onNodeWithText("Couldn't be read from the cloud").assertExists()
        onNodeWithText("An entry in the cloud").assertExists()
        assertTrue(!has("dismiss-entries-bad"))
        onNodeWithTag("retry-entries-bad").performClick()
        waitForTag("health-message")
        onNodeWithTag("health-message").assertTextContains("Still couldn't read it", substring = true)

        // Even a stale row that reaches the view model must not erase the only record of the missing entry.
        v.dismiss(v.state.value.failures.single())
        runBlocking { withTimeout(10_000) { v.state.first { !it.busy && it.message?.contains("can't be dismissed") == true } } }
        assertNotNull(runBlocking { s.db.syncFailureDao().getById("entries", "bad") })
    }

    @Test fun theImportReportOpensForACsvImportWithUnmatchedPayments() = runComposeUiTest {
        val s = session()
        runBlocking {
            s.csvImporter(fixtureZone).import(
                "Date,Entry Type,Category,Expense Type,Paid To,Notes,Debit,Credit,Balance\n2026-11-03,Debit,Groceries,Zelle,DMart,milk,50.00,,\n",
            )
        }
        val files = FakeHealthFiles()
        show(vm(s, files), files)
        scrollTo("open-import-report")
    }
}
