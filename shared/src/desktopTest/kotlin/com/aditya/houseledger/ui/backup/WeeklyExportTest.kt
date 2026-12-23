@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.backup

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.BackupLog
import com.aditya.houseledger.session.WeeklyExport
import com.aditya.houseledger.session.recoveryKeyName
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.ui.health.DataHealthViewModel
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

class WeeklyExportTest : HealthHarness() {
    private val files = FakeFileGateway()
    private val secrets = FakeSecretStore()
    private val file = "Backups/HouseLedger-2026-12-10.hlbackup"

    private fun weekly(s: AccountSession) = WeeklyExport(s, fakePlatform(files, secrets), fixtureZone)
    private fun vm(s: AccountSession) = vm(BackupExportViewModel::class) { BackupExportViewModel(s, fakePlatform(files, secrets), fixtureZone) }
    private suspend fun BackupExportViewModel.until(what: (BackupExportUi) -> Boolean) = withTimeout(20_000) { state.first { !it.busy && what(it) } }

    /** A session whose password and recovery key are already set. */
    private suspend fun ready(): AccountSession {
        val s = session()
        s.addExpense("milk")
        secrets.put(recoveryKeyName(s.user.uid), s.backupFiles.newRecoveryKey().toCharArray())
        secrets.put("backup.passwordCheck.${s.user.uid}", s.backupFiles.passwordCheck("correct horse".toCharArray()).toCharArray())
        return s
    }

    @Test fun turningItOnMakesTheFirstBackupInTheFolder() = runComposeUiTest {
        val s = runBlocking { ready() }
        val v = vm(s)
        setContent { HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { BackupExportRoute(v, onRestore = {}) } }
        waitForTag("weekly-switch")
        onNodeWithTag("weekly-switch").assertIsOff().performScrollTo().performClick()
        waitForTag("weekly-password")
        onNodeWithTag("weekly-password").performScrollTo().performTextInput("correct horsf")
        onNodeWithTag("weekly-confirm").performScrollTo().performClick()
        waitFor("the wrong password note") { v.state.value.weeklySetup?.error == "That isn't the password you set for backups" }
        assertTrue(files.saved.isEmpty())
        assertNull(runBlocking { weekly(s).folder() })

        onNodeWithTag("weekly-password").performTextClearance()
        onNodeWithTag("weekly-password").performTextInput("correct horse")
        waitFor("the button") { !v.state.value.busy }
        onNodeWithTag("weekly-confirm").performScrollTo().performClick()
        waitFor("the weekly backup to be on") { v.state.value.weeklyFolder == "Backups" }
        onNodeWithTag("weekly-switch").assertIsOn()
        assertEquals("milk", runBlocking { s.backupFiles.decode(files.saved.getValue(file), "correct horse".toCharArray()) }.entries.single().note)
        assertEquals(clock.now, runBlocking { BackupLog(s.db).lastOffPhoneExport() })
    }

    @Test fun aFolderThatCantBeWrittenLeavesItOff() = runBlocking<Unit> {
        val s = ready()
        val v = vm(s)
        v.until { it.stage == ExportStage.PASSWORD }
        files.folderGone = true
        v.setWeekly(true)
        v.until { it.weeklySetup != null }
        v.setWeeklyPassword("correct horse"); v.confirmWeekly()
        v.until { it.message?.contains("still off") == true }
        assertNull(weekly(s).folder())
        assertNull(BackupLog(s.db).lastOffPhoneExport())
    }

    @Test fun aRunThatFailsIsShownInDataHealthUntilOneWorks() = runBlocking<Unit> {
        val s = ready()
        weekly(s).enable(files.folder!!, "correct horse")
        val before = clock.now
        clock.now += 1000
        files.folderGone = true
        weekly(s).run()
        assertEquals(before, BackupLog(s.db).lastOffPhoneExport())
        val health = vm(DataHealthViewModel::class) { DataHealthViewModel(s, zone = fixtureZone) }
        fun shown(ui: com.aditya.houseledger.ui.health.DataHealthUi) = ui.verdict?.reasons.orEmpty().any { "couldn't save to Backups" in it }
        withTimeout(20_000) { health.state.first { shown(it) } }

        files.folderGone = false
        weekly(s).run()
        withTimeout(20_000) { health.state.first { !it.loading && !shown(it) } }
        assertEquals(clock.now, BackupLog(s.db).lastOffPhoneExport())
    }

    @Test fun aMissingPasswordAsksForSetupAgain() = runBlocking<Unit> {
        val s = ready()
        weekly(s).enable(files.folder!!, "correct horse")
        files.saved.clear()
        secrets.values.clear() // a move to another phone
        weekly(s).run()
        assertTrue(files.saved.isEmpty())
        assertTrue("needs its password again" in assertNotNull(weekly(s).lastError()))
    }

    @Test fun offDoesNothingAndForgetsThePassword() = runBlocking<Unit> {
        val s = ready()
        weekly(s).run()
        assertTrue(files.saved.isEmpty())
        weekly(s).enable(files.folder!!, "correct horse")
        val v = vm(s)
        v.until { it.weeklyFolder != null }
        v.setWeekly(false)
        v.until { it.weeklyFolder == null }
        assertTrue(secrets.values.keys.none { it.startsWith("autoExport") })
        assertEquals(setOf(file), files.saved.keys) // files already made stay
        files.saved.clear()
        weekly(s).run()
        assertTrue(files.saved.isEmpty())
    }

    @Test fun aNewPasswordIsUsedByTheNextWeeklyBackup() = runBlocking<Unit> {
        val s = ready()
        weekly(s).enable(files.folder!!, "correct horse")
        val v = vm(s)
        v.until { it.stage == ExportStage.PASSWORD }
        v.changePassword()
        v.setPassword("another one"); v.setConfirm("another one"); v.submit()
        v.until { it.stage == ExportStage.DONE }
        files.saved.clear()
        weekly(s).run()
        s.backupFiles.decode(files.saved.getValue(file), "another one".toCharArray())
    }
}
