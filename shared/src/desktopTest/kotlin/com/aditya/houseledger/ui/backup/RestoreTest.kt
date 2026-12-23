@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.backup

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.backup.file.BackupCodec
import com.aditya.houseledger.backup.file.RecoveryKey
import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.backup.restore.RestoreMode
import com.aditya.houseledger.backup.restore.RestoreResult
import com.aditya.houseledger.backup.snapshot.SnapshotExporter
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.health.HealthHarness
import com.aditya.houseledger.ui.health.QuietPlatform
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RestoreTest : HealthHarness() {
    private val files = FakeFileGateway()
    private val key = RecoveryKey.generate()

    private fun vm(s: AccountSession, source: RestoreSource = RestoreSource.File) =
        vm(RestoreViewModel::class) { RestoreViewModel(s, source, files) }
    private fun ComposeUiTest.show(vm: RestoreViewModel) = setContent {
        HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { RestoreRoute(vm) }
    }
    private suspend fun RestoreViewModel.until(what: (RestoreUi) -> Boolean) = withTimeout(20_000) { state.first { !it.busy && what(it) } }
    private suspend fun backup(s: AccountSession) = s.backupFiles.encode("correct horse".toCharArray(), key)

    /** Opens [bytes] with [secret]; returns the state it ends in. */
    private suspend fun RestoreViewModel.open(bytes: ByteArray, secret: String): RestoreUi {
        files.toOpen = bytes
        pickFile()
        until { it.stage == RestoreStage.SECRET }
        setSecret(secret)
        openFile()
        return until { it.error != null || it.stage == RestoreStage.PREVIEW }
    }

    @Test fun failedRestoreChangesNothing() = runBlocking<Unit> {
        val s = session()
        s.addExpense("milk")
        val good = backup(s)
        val snapshot = SnapshotExporter(s.db).export("test", clock)
        val elsewhere = snapshot.copy(manifest = snapshot.manifest.copy(householdId = "someone-else"))
        val newerSchema = snapshot.copy(manifest = snapshot.manifest.copy(schemaVersion = 999))
        fun encoded(what: com.aditya.houseledger.backup.snapshot.BackupSnapshot) = BackupCodec.encode(what, "correct horse".toCharArray(), key, 1_000)
        suspend fun facts() = Triple(s.db.entryDao().getAll(), s.db.entryDao().getAll().map { s.entries.historyOf(it.id).size }, s.points.list())
        val before = facts()

        val newer = "This backup was made by a newer version of HouseLedger. Update the app first."
        val cases = listOf(
            Triple(good, "wrong password", "That password or recovery key doesn't open this backup"),
            Triple(good.copyOf(good.size - 40), "correct horse", "This file is damaged"),
            Triple("hello, not a backup".encodeToByteArray(), "correct horse", "This isn't a HouseLedger backup"),
            Triple(good.copyOf().also { it[4] = 2 }, "correct horse", newer),
            Triple(encoded(newerSchema), "correct horse", newer),
            Triple(encoded(elsewhere), "correct horse", "This backup belongs to another household. Sign in with the account that made it."),
        )
        for ((bytes, secret, message) in cases) {
            val v = vm(s)
            val ui = v.open(bytes, secret)
            assertEquals(message, ui.error)
            assertEquals(RestoreStage.SECRET, ui.stage)
            v.restore() // nothing accepted, so nothing to restore
            assertEquals(before, facts(), message)
        }
    }

    @Test fun restorePreviewShowsRevivalsPerModeAndMergeIsDefault() = runComposeUiTest {
        val s = session()
        val id = runBlocking { s.addExpense("milk") }
        val bytes = runBlocking { backup(s) }
        // Deleted after the backup: Merge respects the delete, Replace brings it back.
        clock.now += 1000
        runBlocking { s.entries.softDelete(id) }
        val v = vm(s)
        show(v)
        files.toOpen = bytes
        waitForTag("restore-pick")
        onNodeWithTag("restore-pick").performClick()
        waitForTag("restore-secret")
        onNodeWithTag("restore-secret").performTextInput(key) // the recovery key works as well as the password
        onNodeWithTag("restore-open").performClick()
        waitForTag("restore-preview")
        onNodeWithText("1 entry").assertExists()
        onNodeWithText("2026-12-10 to 2026-12-10").assertExists()
        onNodeWithText("Balance ${com.aditya.houseledger.money.formatInr(-45_00)}").assertExists()
        onNodeWithTag("restore-mode-merge").assertIsSelected()
        onNodeWithTag("restore-mode-replace").assertIsNotSelected()
        assertEquals(0, v.state.value.previews.getValue(RestoreMode.MERGE).entriesToRevive)
        onNodeWithText("1 deleted entry will come back", useUnmergedTree = true).assertExists()
        assertTrue(runBlocking { s.points.list() }.isEmpty()) // looking is free

        onNodeWithTag("restore-mode-replace").performScrollTo().performClick()
        onNodeWithTag("restore-apply").performScrollTo().performClick()
        onNodeWithTag("confirm-no").performClick()
        assertNotNull(runBlocking { s.db.entryDao().getById(id) }!!.sync.deletedAt) // cancel changes nothing
        onNodeWithTag("restore-apply").performScrollTo().performClick()
        onNodeWithTag("confirm-yes").performClick()
        waitForTag("restore-done")
        onNodeWithText("1 brought back").assertExists()
        assertTrue(!has("restore-unhealthy"))
        assertNull(runBlocking { s.db.entryDao().getById(id) }!!.sync.deletedAt)
        assertEquals(listOf("before restore"), runBlocking { s.points.list() }.map { it.label })
    }

    @Test fun aRestorePointOpensWithoutAPassword() = runBlocking<Unit> {
        val s = session()
        val id = s.addExpense("milk")
        val point = s.points.create(PointKind.BEFORE_ACTION, "before test")
        clock.now += 1000
        s.entries.softDelete(id)
        val v = vm(s, RestoreSource.decode(RestoreSource.Point(point.id).encoded()))
        assertEquals("before test", v.until { it.stage == RestoreStage.PREVIEW }.sourceName)
        v.setMode(RestoreMode.REPLACE); v.restore(); v.restore() // a double tap restores once
        assertEquals(1, v.until { it.stage == RestoreStage.DONE }.result!!.revived)
        assertEquals(2, s.points.list().size)
    }

    @Test fun aMissingRestorePointSaysSo() = runBlocking<Unit> {
        val v = vm(session(), RestoreSource.Point("gone"))
        assertEquals("That restore point is no longer on this phone.", v.until { it.error != null }.error)
    }

    @Test fun anUnhealthySafetyCopyIsTold() = runComposeUiTest {
        val ui = RestoreUi(stage = RestoreStage.DONE, result = RestoreResult(1, 0, 0, 0, 0, "p", beforeRestorePointHealthy = false))
        setContent { HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { RestoreScreen(ui, {}, {}, {}, {}, {}) } }
        onNodeWithText("The safety copy taken before this restore failed its check").assertExists()
    }
}
