@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.settings

import com.aditya.houseledger.lock.LockTimeout
import com.aditya.houseledger.platform.BiometricGate
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.platform.DeviceSettings
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountDataRemover
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.BackupLog
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.addOneEntry
import com.aditya.houseledger.session.recoveryKeyName
import com.aditya.houseledger.ui.backup.FakeSecretStore
import com.aditya.houseledger.ui.health.HealthHarness
import com.aditya.houseledger.ui.health.QuietPlatform
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsScreenTest : HealthHarness() {
    private class FakeSettings : DeviceSettings {
        override val themeMode = MutableStateFlow(ThemeMode.SYSTEM)
        override suspend fun setThemeMode(m: ThemeMode) { themeMode.value = m }
        override val lockEnabled = MutableStateFlow(false)
        override val lockTimeout = MutableStateFlow(LockTimeout.ONE_MINUTE)
        override suspend fun setLockEnabled(on: Boolean) { lockEnabled.value = on }
        override suspend fun setLockTimeout(t: LockTimeout) { lockTimeout.value = t }
    }

    private class FakeGate(var secure: Boolean = true, var passes: Boolean = true) : BiometricGate {
        override fun canAuthenticate() = secure
        override suspend fun authenticate(title: String) = passes
    }

    private class FakeAuth(user: SignedInUser) : AuthGateway {
        override val user = MutableStateFlow<SignedInUser?>(user)
        override suspend fun signOut() {
            yield()
            user.value = null
        }
    }

    private val device = FakeSettings()
    private val gate = FakeGate()
    private val secrets = FakeSecretStore()
    private lateinit var auth: FakeAuth
    private var onDelete: () -> Unit = {}
    private var backups = 0
    private var health = 0

    private fun dbFile() = File(dir, "houseledger-uA.db")

    private fun vm(s: AccountSession): SettingsViewModel {
        auth = FakeAuth(s.user)
        val remover = AccountDataRemover(sessions, { uid -> onDelete(); listOf("", "-wal", "-shm").forEach { File(dir, "houseledger-$uid.db$it").delete() } }, clock)
        return vm(SettingsViewModel::class) { SettingsViewModel(s, SettingsHost(device, auth, remover, secrets, "2.0.0 (7)", gate)) }
    }

    private fun ComposeUiTest.show(v: SettingsViewModel) = setContent {
        HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { SettingsRoute(v, onBackUp = { backups++ }, onDataHealth = { health++ }) }
    }

    /** Uploaded and backed up just now, so removal is allowed. */
    private fun removable(): AccountSession = runBlocking {
        session().also { it.addOneEntry(); it.engine.syncOnce(); BackupLog(it.db).recordOffPhoneExport(clock.nowMs()) }
    }

    @Test fun themeSwitchPersists() = runComposeUiTest {
        show(vm(session()))
        onNodeWithTag("theme-system").assertIsSelected()
        onNodeWithTag("theme-dark").performClick()
        waitFor("dark to be selected") { runCatching { onNodeWithTag("theme-dark").assertIsSelected() }.isSuccess }
        assertEquals(ThemeMode.DARK, device.themeMode.value)
        onNodeWithTag("settings-version").assertTextContains("Gharly 2.0.0 (7)")
    }

    @Test fun appLockIsTurnedOnOnlyAfterTheCheck() = runComposeUiTest {
        gate.passes = false
        show(vm(session()))
        onNodeWithTag("app-lock").performScrollTo().performClick()
        waitForIdle()
        assertEquals(false, device.lockEnabled.value)
        gate.passes = true
        onNodeWithTag("app-lock").performClick()
        waitForTag("lock-one_minute")
        onNodeWithTag("lock-immediately").performScrollTo().performClick()
        waitFor("the timeout") { device.lockTimeout.value == LockTimeout.IMMEDIATELY }
        onNodeWithTag("app-lock").performScrollTo().performClick()
        waitFor("the lock to be off") { !device.lockEnabled.value }
    }

    @Test fun appLockNeedsAPhoneWithAScreenLock() = runComposeUiTest {
        gate.secure = false
        show(vm(session()))
        waitForTag("app-lock-unavailable")
        assertTrue(!has("app-lock"))
    }

    @Test fun signOutDialogSaysNothingIsDeleted() = runComposeUiTest {
        val s = session()
        show(vm(s))
        onNodeWithTag("sign-out").performScrollTo().performClick()
        onNodeWithText("Your data stays on this phone. Signing back in opens it again.").assertExists()
        onNodeWithTag("confirm-no").performClick()
        assertNotNull(auth.user.value)
        onNodeWithTag("sign-out").performScrollTo().performClick()
        onNodeWithTag("confirm-yes").performClick()
        waitFor("sign-out") { auth.user.value == null }
        assertTrue(dbFile().exists())
    }

    @Test fun removeShowsBlockedWhenDirty() = runComposeUiTest {
        val s = session(); runBlocking { s.addOneEntry(); BackupLog(s.db).recordOffPhoneExport(clock.nowMs()) }
        show(vm(s))
        onNodeWithTag("remove-data").performScrollTo().performClick()
        waitForTag("remove-blocked")
        onNodeWithTag("remove-blocked").assertTextContains("uploaded yet. Sync first.", substring = true)
        assertTrue(!has("remove-word"))
        onNodeWithTag("remove-open-health").performScrollTo().performClick()
        assertEquals(1, health)
    }

    @Test fun removeNeedsARecentBackupFirst() = runComposeUiTest {
        val s = session(); runBlocking { s.addOneEntry(); s.engine.syncOnce() }
        show(vm(s))
        onNodeWithTag("remove-data").performScrollTo().performClick()
        waitForTag("remove-needs-backup")
        onNodeWithTag("remove-open-backup").performScrollTo().performClick()
        assertEquals(1, backups)
        waitFor("the note to go away") { !has("remove-needs-backup") } // asked again after the backup, never stale
    }

    @Test fun removeNeedsTypedConfirmation() = runComposeUiTest {
        val s = removable()
        runBlocking { secrets.put(recoveryKeyName("uA"), "key".toCharArray()); secrets.put("someone-else", "x".toCharArray()) }
        show(vm(s))
        onNodeWithTag("remove-data").performScrollTo().performClick()
        waitForTag("remove-word")
        onNodeWithTag("remove-confirm").assertIsNotEnabled()
        onNodeWithTag("remove-word").performTextInput("remove")
        onNodeWithTag("remove-confirm").assertIsNotEnabled()
        onNodeWithTag("remove-word").performTextClearance()
        onNodeWithTag("remove-word").performTextInput("REMOVE")
        onNodeWithTag("remove-confirm").assertIsEnabled()
        assertTrue(dbFile().exists())
        onNodeWithTag("remove-confirm").performClick()
        waitFor("sign-out after the removal") { auth.user.value == null }
        assertTrue(!dbFile().exists())
        assertEquals(setOf("someone-else"), secrets.values.keys)
        assertTrue(File(dir, "restore_points/uA").listFiles()!!.isNotEmpty())
    }

    /** The app drops this account's screens the moment its session closes, which is in the middle of the removal. */
    @Test fun removalFinishesAlthoughItsScreenIsClosedHalfWay() = runBlocking<Unit> {
        val s = removable()
        val v = vm(s)
        v.askRemoval()
        withTimeout(10_000) { v.state.first { it.removal != null && !it.busy } }
        v.setTyped("REMOVE")
        secrets.put(recoveryKeyName("uA"), "key".toCharArray())
        onDelete = { vmStore.clear() } // the session is closed by now, so its screens are gone
        v.remove()
        withTimeout(20_000) { auth.user.first { it == null } }
        assertTrue(secrets.values.isEmpty())
        assertTrue(!dbFile().exists())
        assertNull(sessions.current.value)
    }

    @Test fun aChangeMadeAfterAskingStopsTheRemoval() = runBlocking<Unit> {
        val s = removable()
        val v = vm(s)
        v.askRemoval()
        withTimeout(10_000) { v.state.first { it.removal != null && !it.busy } }
        s.addExpense("just now")
        v.setTyped("REMOVE"); v.remove()
        withTimeout(20_000) { v.state.first { it.message != null } }
        assertNotNull(auth.user.value)
        assertNotNull(sessions.current.value)
        assertTrue(dbFile().exists())
    }
}
