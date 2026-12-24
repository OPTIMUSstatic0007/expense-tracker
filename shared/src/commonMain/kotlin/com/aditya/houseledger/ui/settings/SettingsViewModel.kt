package com.aditya.houseledger.ui.settings

import com.aditya.houseledger.lock.LockTimeout
import com.aditya.houseledger.platform.BiometricGate
import com.aditya.houseledger.platform.NoBiometricGate
import kotlinx.coroutines.flow.combine
import androidx.compose.runtime.compositionLocalOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.platform.DeviceSettings
import com.aditya.houseledger.platform.SecretStore
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountDataRemover
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.RemovalCheck
import com.aditya.houseledger.session.backupSecretNames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Settings screen needs from the app's host. [version] is the name and code, for people to read out. */
class SettingsHost(
    val device: DeviceSettings,
    val auth: AuthGateway,
    val remover: AccountDataRemover,
    val secrets: SecretStore,
    val version: String,
    val gate: BiometricGate = NoBiometricGate,
)

val LocalSettingsHost = compositionLocalOf<SettingsHost?> { null }

internal const val REMOVE_WORD = "REMOVE"

data class SettingsUi(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val accountName: String = "",
    val accountEmail: String? = null,
    val version: String = "",
    val lockEnabled: Boolean = false,
    val lockTimeout: LockTimeout = LockTimeout.ONE_MINUTE,
    /** False when the phone has no screen lock to check against. */
    val canLock: Boolean = false,
    /** The answer to the last tap on "Remove this account's data"; null when not asked. */
    val removal: RemovalCheck? = null,
    val typed: String = "",
    val busy: Boolean = false,
    val message: String? = null,
) {
    val canRemove: Boolean get() = typed.trim() == REMOVE_WORD
}

/**
 * Settings. Signing out and removing data close this account's screens, this one included, part of the way through;
 * both therefore run to their end once started, whether or not the screen is still there.
 */
class SettingsViewModel(private val session: AccountSession, private val host: SettingsHost) : ViewModel() {
    private val _state = MutableStateFlow(
        SettingsUi(accountName = session.user.displayName, accountEmail = session.user.email, version = host.version, canLock = host.gate.canAuthenticate()),
    )
    val state: StateFlow<SettingsUi> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            host.device.themeMode
                .catch { e -> if (e is CancellationException) throw e else _state.update { it.copy(message = "Couldn't read the theme setting.") } }
                .collect { mode -> _state.update { it.copy(theme = mode) } }
        }
        viewModelScope.launch {
            combine(host.device.lockEnabled, host.device.lockTimeout) { on, timeout -> on to timeout }
                .catch { e -> if (e is CancellationException) throw e else _state.update { it.copy(message = "Couldn't read the app lock setting.") } }
                .collect { (on, timeout) -> _state.update { it.copy(lockEnabled = on, lockTimeout = timeout) } }
        }
    }

    fun setTheme(mode: ThemeMode) = work("Couldn't save the theme. Try again.") { host.device.setThemeMode(mode) }

    /** Turning it on asks for the fingerprint or screen lock first, so it can't be turned on by someone who couldn't open it again. */
    fun setLock(on: Boolean) = work("Couldn't change the app lock. Try again.") {
        if (!on || (host.gate.canAuthenticate() && host.gate.authenticate("Turn on app lock"))) host.device.setLockEnabled(on)
        _state.update { it.copy(canLock = host.gate.canAuthenticate()) }
    }

    fun setLockTimeout(timeout: LockTimeout) = work("Couldn't change the app lock. Try again.") { host.device.setLockTimeout(timeout) }

    fun signOut() = work("Couldn't sign out. Try again.") {
        withContext(NonCancellable) { host.auth.signOut() }
    }

    /** Asks whether the data may be removed right now; the answer decides what the screen offers next. */
    fun askRemoval() = work("Couldn't check your data. Try again.") {
        val check = host.remover.check()
        _state.update { it.copy(removal = check, typed = "") }
    }

    fun setTyped(text: String) = _state.update { it.copy(typed = text) }
    fun dismissRemoval() = _state.update { if (it.busy) it else it.copy(removal = null, typed = "") }

    fun remove() {
        val s = _state.value
        if (s.removal != RemovalCheck.Ready || !s.canRemove) return
        work("Couldn't remove the data. Check that everything is synced and backed up, then try again.") {
            withContext(NonCancellable) {
                try {
                    host.remover.remove()
                    backupSecretNames(session.user.uid).forEach { host.secrets.remove(it) }
                } finally {
                    // Refused: the account is still open and stays signed in. Otherwise its session is closed already.
                    if (host.remover.isClosed()) host.auth.signOut()
                }
            }
        }
    }

    private fun work(failure: String, block: suspend () -> Unit) {
        var claimed = false
        _state.update { claimed = !it.busy; if (it.busy) it else it.copy(busy = true, message = null) }
        if (!claimed) return
        viewModelScope.launch {
            try {
                block()
                _state.update { it.copy(busy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, removal = null, typed = "", message = failure) }
            }
        }
    }
}
