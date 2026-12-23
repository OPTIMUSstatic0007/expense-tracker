package com.aditya.houseledger.ui.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.platform.BackupPlatform
import com.aditya.houseledger.platform.FolderRef
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.BackupLog
import com.aditya.houseledger.session.WeeklyExport
import com.aditya.houseledger.session.passwordCheckName
import com.aditya.houseledger.session.recoveryKeyName
import com.aditya.houseledger.ui.APP_NAME
import com.aditya.houseledger.ui.detail.formatWhen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

const val RECOVERY_KEY_SHOWN_KEY = "backup.recoveryKeyShownAt"
internal const val MIN_PASSWORD = 8

/** [SETUP] sets a password (typed twice), [PASSWORD] asks for it, [RECOVERY_KEY] shows a new key until it is stored. */
enum class ExportStage { LOADING, SETUP, PASSWORD, RECOVERY_KEY, DONE }

data class BackupExportUi(
    val stage: ExportStage = ExportStage.LOADING,
    val password: String = "",
    val confirm: String = "",
    val passwordError: String? = null,
    val confirmError: String? = null,
    /** Shown only in [ExportStage.RECOVERY_KEY], and never again after the owner confirms storing it. */
    val recoveryKey: String? = null,
    /** A key was shown before, but this phone no longer has it. */
    val replacesOldKey: Boolean = false,
    val lastBackupLabel: String = "Never",
    val savedAs: String? = null,
    val busy: Boolean = false,
    val message: String? = null,
    /** Where the weekly backup goes; null when it is off. */
    val weeklyFolder: String? = null,
    val weeklyError: String? = null,
    /** Folder picked, password still to be entered. */
    val weeklySetup: WeeklySetup? = null,
)

data class WeeklySetup(val folder: FolderRef, val password: String = "", val error: String? = null)

/**
 * Exports an encrypted backup to a file the user picks. The recovery key is kept only once the owner says they stored it,
 * so backing out half way leaves nothing behind. A later password is compared with the first one: a typo would otherwise
 * make a backup that only the recovery key can open.
 */
class BackupExportViewModel(
    private val session: AccountSession,
    private val platform: BackupPlatform,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) : ViewModel() {
    private val _state = MutableStateFlow(BackupExportUi())
    val state: StateFlow<BackupExportUi> = _state.asStateFlow()

    private val weekly = WeeklyExport(session, platform, zone)
    private val keyName = recoveryKeyName(session.user.uid)
    private val checkName = passwordCheckName(session.user.uid)

    init {
        work("Couldn't open Backup. Close it and open it again.") {
            val ready = platform.secrets.get(keyName) != null && platform.secrets.get(checkName) != null
            val last = BackupLog(session.db).lastOffPhoneExport()
            showWeekly()
            _state.update {
                it.copy(
                    stage = if (ready) ExportStage.PASSWORD else ExportStage.SETUP,
                    lastBackupLabel = last?.let { at -> formatWhen(at, zone) } ?: "Never",
                )
            }
        }
    }

    fun setPassword(text: String) = _state.update { it.copy(password = text, passwordError = null, message = null) }
    fun setConfirm(text: String) = _state.update { it.copy(confirm = text, confirmError = null, message = null) }

    /** Sets a new password; the recovery key stays the same. */
    fun changePassword() = _state.update {
        if (it.busy) it else it.copy(stage = ExportStage.SETUP, password = "", confirm = "", passwordError = null, confirmError = null, message = null)
    }

    fun submit() {
        val s = _state.value
        when (s.stage) {
            ExportStage.SETUP -> {
                val short = s.password.length < MIN_PASSWORD
                val differs = !short && s.password != s.confirm
                if (short || differs) {
                    _state.update {
                        it.copy(
                            passwordError = if (short) "Use at least $MIN_PASSWORD characters" else null,
                            confirmError = if (differs) "The passwords don't match" else null,
                        )
                    }
                    return
                }
                work(EXPORT_FAILED) {
                    val stored = platform.secrets.get(keyName)
                    if (stored != null) {
                        platform.secrets.put(checkName, session.backupFiles.passwordCheck(s.password.toCharArray()).toCharArray())
                        weekly.passwordChanged(s.password)
                        export(s.password, stored.concatToString())
                    } else {
                        val shownBefore = session.db.syncStateDao().getByKey(RECOVERY_KEY_SHOWN_KEY) != null
                        val key = session.backupFiles.newRecoveryKey()
                        _state.update { it.copy(stage = ExportStage.RECOVERY_KEY, recoveryKey = key, replacesOldKey = shownBefore) }
                    }
                }
            }
            ExportStage.PASSWORD -> {
                if (s.password.isEmpty()) {
                    _state.update { it.copy(passwordError = "Enter your backup password") }
                    return
                }
                work(EXPORT_FAILED) {
                    val key = platform.secrets.get(keyName)
                    val check = platform.secrets.get(checkName)
                    when {
                        key == null || check == null -> _state.update { it.copy(stage = ExportStage.SETUP, confirm = "") }
                        !session.backupFiles.passwordMatches(s.password.toCharArray(), check.concatToString()) ->
                            _state.update { it.copy(passwordError = "That isn't the password you set for backups") }
                        else -> export(s.password, key.concatToString())
                    }
                }
            }
            else -> Unit
        }
    }

    /** "I've stored it": keeps the key on this phone for later exports, then goes on with this one. */
    fun recoveryKeyStored() {
        val s = _state.value
        val key = s.recoveryKey ?: return
        work(EXPORT_FAILED) {
            platform.secrets.put(keyName, key.toCharArray())
            platform.secrets.put(checkName, session.backupFiles.passwordCheck(s.password.toCharArray()).toCharArray())
            session.db.syncStateDao().upsert(SyncStateEntity(RECOVERY_KEY_SHOWN_KEY, session.clock.nowMs().toString()))
            weekly.passwordChanged(s.password)
            _state.update { it.copy(stage = ExportStage.PASSWORD, recoveryKey = null) }
            export(s.password, key)
        }
    }

    private suspend fun showWeekly() {
        val folder = weekly.folder()?.displayName
        val error = weekly.lastError()
        _state.update { it.copy(weeklyFolder = folder, weeklyError = error) }
    }

    /** The switch: on asks for a folder and then the password, off stops it and keeps the files already made. */
    fun setWeekly(on: Boolean) {
        if (on) {
            work("Couldn't use that folder. Choose another one.") {
                val folder = platform.files.pickFolder() ?: return@work
                _state.update { it.copy(weeklySetup = WeeklySetup(folder)) }
            }
        } else {
            work("Couldn't turn off the weekly backup. Try again.") {
                weekly.disable()
                _state.update { it.copy(weeklySetup = null) }
                showWeekly()
            }
        }
    }

    fun setWeeklyPassword(text: String) = _state.update { it.copy(weeklySetup = it.weeklySetup?.copy(password = text, error = null)) }
    fun cancelWeeklySetup() = _state.update { if (it.busy) it else it.copy(weeklySetup = null) }

    /** Checks the password, makes the first backup in the folder, and only then turns the weekly one on. */
    fun confirmWeekly() {
        val setup = _state.value.weeklySetup ?: return
        work("Couldn't save a backup in ${setup.folder.displayName}. The weekly backup is still off. Choose another folder.") {
            val check = platform.secrets.get(checkName)
            if (check == null || !session.backupFiles.passwordMatches(setup.password.toCharArray(), check.concatToString())) {
                _state.update { it.copy(weeklySetup = setup.copy(error = "That isn't the password you set for backups")) }
                return@work
            }
            _state.update { it.copy(weeklySetup = null) }
            weekly.enable(setup.folder, setup.password)
            showWeekly()
            _state.update { it.copy(lastBackupLabel = formatWhen(session.clock.nowMs(), zone), message = "Saved the first one in ${setup.folder.displayName}.") }
        }
    }

    private suspend fun export(password: String, recoveryKey: String) {
        _state.update { it.copy(stage = ExportStage.PASSWORD) }
        // Encoded first, so a failure here never leaves an empty file where the user keeps backups.
        val bytes = session.backupFiles.encode(password.toCharArray(), recoveryKey)
        val name = "$APP_NAME-${toOccurredDate(session.clock.nowMs(), zone)}.hlbackup"
        val target = platform.files.createDocument(name, "application/octet-stream")
        if (target == null) {
            _state.update { it.copy(message = "Nothing was saved.") }
            return
        }
        try {
            // Together, so leaving the screen can't save a file that is never recorded.
            withContext(NonCancellable) {
                platform.files.write(target, bytes)
                BackupLog(session.db).recordOffPhoneExport(session.clock.nowMs())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(message = "Couldn't finish saving ${target.displayName}. Delete that file and try again.") }
            return
        }
        _state.update {
            it.copy(
                stage = ExportStage.DONE, savedAs = target.displayName, password = "", confirm = "",
                lastBackupLabel = formatWhen(session.clock.nowMs(), zone),
            )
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
                _state.update { it.copy(busy = false, message = failure) }
            }
        }
    }

    private companion object {
        const val EXPORT_FAILED = "Couldn't make the backup. Nothing was saved. Try again."
    }
}
