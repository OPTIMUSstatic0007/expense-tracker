@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.backup

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.BackupLog
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.ui.health.HealthHarness
import com.aditya.houseledger.ui.health.QuietPlatform
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupExportTest : HealthHarness() {
    private val files = FakeFileGateway()
    private val secrets = FakeSecretStore()

    private fun vm(s: AccountSession) = vm(BackupExportViewModel::class) { BackupExportViewModel(s, fakePlatform(files, secrets), fixtureZone) }
    private fun ComposeUiTest.show(vm: BackupExportViewModel) = setContent {
        HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { BackupExportRoute(vm, onRestore = {}) }
    }
    private suspend fun BackupExportViewModel.until(what: (BackupExportUi) -> Boolean) = withTimeout(20_000) { state.first { !it.busy && what(it) } }
    private fun AccountSession.lastBackup() = runBlocking { BackupLog(db).lastOffPhoneExport() }

    /** A first export, all the way through; returns the recovery key that was shown. */
    private suspend fun firstExport(s: AccountSession): String {
        val v = vm(s)
        v.until { it.stage == ExportStage.SETUP }
        v.setPassword("correct horse"); v.setConfirm("correct horse"); v.submit()
        val key = v.until { it.stage == ExportStage.RECOVERY_KEY }.recoveryKey!!
        v.recoveryKeyStored()
        v.until { it.stage == ExportStage.DONE }
        return key
    }

    @Test fun firstExportShowsRecoveryKeyOnceAndRecordsBackup() = runComposeUiTest {
        val s = session(); runBlocking { s.addExpense("milk") }
        val v = vm(s)
        show(v)
        waitForTag("backup-confirm")
        onNodeWithTag("backup-password").performTextInput("correct horse")
        onNodeWithTag("backup-confirm").performTextInput("correct horse")
        onNodeWithTag("backup-submit").performScrollTo().performClick()
        waitForTag("recovery-key")
        val key = v.state.value.recoveryKey!!
        onNodeWithTag("recovery-key").assertTextEquals(key)
        // Nothing is saved or remembered until the owner confirms the key is stored.
        assertTrue(files.saved.isEmpty())
        assertTrue(secrets.values.isEmpty())
        assertNull(s.lastBackup())

        onNodeWithTag("recovery-key-stored").performScrollTo().performClick()
        waitForTag("backup-done")
        assertEquals(clock.now, s.lastBackup())
        assertNotNull(runBlocking { s.db.syncStateDao().getByKey("backup.recoveryKeyShownAt") })
        val bytes = files.saved.getValue("HouseLedger-2026-12-10.hlbackup")
        // Either secret opens it, and it holds the ledger.
        assertEquals("milk", runBlocking { s.backupFiles.decode(bytes, "correct horse".toCharArray()) }.entries.single().note)
        assertEquals("milk", runBlocking { s.backupFiles.decode(bytes, key.toCharArray()) }.entries.single().note)
        assertNull(v.state.value.recoveryKey)
        assertEquals("", v.state.value.password)
    }

    @Test fun aLaterExportAsksOnlyForThePasswordAndKeepsTheKey() = runBlocking<Unit> {
        val s = session()
        val key = firstExport(s)
        files.saved.clear()
        clock.now += 1000
        val v = vm(s)
        v.until { it.stage == ExportStage.PASSWORD }
        v.setPassword("correct horsf"); v.submit()
        assertEquals("That isn't the password you set for backups", v.until { it.passwordError != null }.passwordError)
        assertTrue(files.saved.isEmpty())
        v.setPassword("correct horse"); v.submit()
        assertNull(v.until { it.stage == ExportStage.DONE }.recoveryKey)
        assertEquals(clock.now, s.lastBackup())
        s.backupFiles.decode(files.saved.values.single(), key.toCharArray()) // still the first key
    }

    @Test fun aChangedPasswordKeepsTheKeyAndReplacesTheOldPassword() = runBlocking<Unit> {
        val s = session()
        val key = firstExport(s)
        files.saved.clear()
        val v = vm(s)
        v.until { it.stage == ExportStage.PASSWORD }
        v.changePassword()
        v.setPassword("another one"); v.setConfirm("another one"); v.submit()
        v.until { it.stage == ExportStage.DONE }
        val bytes = files.saved.values.single()
        s.backupFiles.decode(bytes, "another one".toCharArray())
        s.backupFiles.decode(bytes, key.toCharArray())
        assertFailsWith<com.aditya.houseledger.backup.file.BackupFileException> { s.backupFiles.decode(bytes, "correct horse".toCharArray()) }
    }

    @Test fun aLostKeyIsReplacedByANewOneThatIsShown() = runBlocking<Unit> {
        val s = session()
        val old = firstExport(s)
        secrets.values.clear() // what a move to another phone does to Keystore secrets
        val v = vm(s)
        v.until { it.stage == ExportStage.SETUP }
        v.setPassword("correct horse"); v.setConfirm("correct horse"); v.submit()
        val ui = v.until { it.stage == ExportStage.RECOVERY_KEY }
        assertTrue(ui.replacesOldKey)
        assertNotEquals(old, ui.recoveryKey)
    }

    @Test fun passwordRulesInline() = runComposeUiTest {
        val s = session()
        show(vm(s))
        waitForTag("backup-confirm")
        onNodeWithTag("backup-password").performTextInput("1234567")
        onNodeWithTag("backup-confirm").performTextInput("1234567")
        onNodeWithTag("backup-submit").performScrollTo().performClick()
        waitFor("the length rule") { runCatching { onNodeWithText("Use at least 8 characters", useUnmergedTree = true).assertExists() }.isSuccess }
        onNodeWithTag("backup-password").performTextInput("8")
        onNodeWithTag("backup-submit").performScrollTo().performClick()
        waitFor("the match rule") { runCatching { onNodeWithText("The passwords don't match", useUnmergedTree = true).assertExists() }.isSuccess }
        assertTrue(files.saved.isEmpty())
    }

    @Test fun cancellingOrFailingToSaveRecordsNoBackup() = runBlocking<Unit> {
        val s = session()
        firstExport(s)
        val before = s.lastBackup()
        clock.now += 1000
        val v = vm(s)
        v.until { it.stage == ExportStage.PASSWORD }
        files.cancel = true
        v.setPassword("correct horse"); v.submit()
        v.until { it.message == "Nothing was saved." }
        files.cancel = false; files.failWrite = true
        v.submit() // the password is still there, so one tap tries again
        v.until { it.message?.startsWith("Couldn't finish saving") == true }
        assertEquals(before, s.lastBackup())
    }

    @Test fun encodeRejectsSomethingThatIsNotARecoveryKey() = runBlocking<Unit> {
        val s = session()
        assertFailsWith<IllegalArgumentException> { s.backupFiles.encode("correct horse".toCharArray(), "ABC") }
    }
}
