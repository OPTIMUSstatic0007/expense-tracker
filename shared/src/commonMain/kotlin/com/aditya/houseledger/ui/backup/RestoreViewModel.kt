package com.aditya.houseledger.ui.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.backup.file.BackupFileException
import com.aditya.houseledger.backup.file.BackupProblem
import com.aditya.houseledger.backup.restore.RestoreEngine
import com.aditya.houseledger.backup.restore.RestoreMode
import com.aditya.houseledger.backup.restore.RestorePreview
import com.aditya.houseledger.backup.restore.RestoreResult
import com.aditya.houseledger.backup.snapshot.BackupSnapshot
import com.aditya.houseledger.platform.FileGateway
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.APP_NAME
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where a restore reads from: a file the user picks, or a restore point on this phone. */
sealed interface RestoreSource {
    data object File : RestoreSource
    data class Point(val id: String) : RestoreSource

    fun encoded(): String = when (this) { File -> "file"; is Point -> "point:$id" }

    companion object {
        fun decode(text: String): RestoreSource = if (text.startsWith("point:")) Point(text.removePrefix("point:")) else File
    }
}

enum class RestoreStage { LOADING, PICK_FILE, SECRET, PREVIEW, DONE }

data class RestoreUi(
    val stage: RestoreStage = RestoreStage.LOADING,
    val sourceName: String = "",
    val secret: String = "",
    val previews: Map<RestoreMode, RestorePreview> = emptyMap(),
    val mode: RestoreMode = RestoreMode.MERGE,
    val result: RestoreResult? = null,
    val busy: Boolean = false,
    val error: String? = null,
) {
    val preview: RestorePreview? get() = previews[mode]
}

/**
 * Opens a backup, shows what it holds, and restores it once the user says so. Nothing is written before [restore]: a
 * file that can't be opened or belongs to another household leaves the database and the restore points untouched.
 */
class RestoreViewModel(
    private val session: AccountSession,
    private val source: RestoreSource,
    private val files: FileGateway?,
) : ViewModel() {
    private val _state = MutableStateFlow(RestoreUi(stage = if (source is RestoreSource.File) RestoreStage.PICK_FILE else RestoreStage.LOADING))
    val state: StateFlow<RestoreUi> = _state.asStateFlow()

    private val engine = RestoreEngine(session.db, session.entries, session.points, session.clock, session.user)
    private var fileBytes: ByteArray? = null
    private var snapshot: BackupSnapshot? = null

    init {
        if (source is RestoreSource.Point) work("This restore point couldn't be read. Try another one.") {
            val point = session.points.list().firstOrNull { it.id == source.id }
            if (point == null) {
                _state.update { it.copy(error = "That restore point is no longer on this phone.") }
            } else {
                _state.update { it.copy(sourceName = point.label) }
                accept(session.backupFiles.snapshotOf(point))
            }
        }
    }

    fun pickFile() {
        val gateway = files ?: return
        work("Couldn't read that file. Pick it again.") {
            // Backup files have no registered type, so every file is offered and the content decides.
            val ref = gateway.openDocument(listOf("*/*")) ?: return@work
            fileBytes = gateway.read(ref)
            snapshot = null
            _state.update { it.copy(stage = RestoreStage.SECRET, sourceName = ref.displayName, secret = "", previews = emptyMap()) }
        }
    }

    fun setSecret(text: String) = _state.update { it.copy(secret = text, error = null) }

    fun openFile() {
        val bytes = fileBytes ?: return
        val secret = _state.value.secret
        if (secret.isEmpty()) {
            _state.update { it.copy(error = "Enter the password or recovery key") }
            return
        }
        work("Couldn't open this backup. Try again.") {
            try {
                accept(session.backupFiles.decode(bytes, secret.toCharArray()))
            } catch (e: BackupFileException) {
                _state.update { it.copy(error = messageFor(e.problem)) }
            }
        }
    }

    private suspend fun accept(opened: BackupSnapshot) {
        if (opened.manifest.householdId != session.db.householdDao().firstId()) {
            _state.update { it.copy(error = "This backup belongs to another household. Sign in with the account that made it.") }
            return
        }
        val previews = RestoreMode.entries.associateWith { engine.preview(opened, it) }
        snapshot = opened
        fileBytes = null
        _state.update { it.copy(stage = RestoreStage.PREVIEW, previews = previews, mode = RestoreMode.MERGE, secret = "") }
    }

    fun setMode(mode: RestoreMode) = _state.update { if (it.busy) it else it.copy(mode = mode) }

    fun restore() {
        val s = _state.value
        val chosen = snapshot ?: return
        if (s.stage != RestoreStage.PREVIEW) return
        work("Couldn't restore. Your entries were not changed. Try again.") {
            val result = engine.apply(chosen, s.mode)
            snapshot = null
            _state.update { it.copy(stage = RestoreStage.DONE, result = result) }
        }
    }

    private fun work(failure: String, block: suspend () -> Unit) {
        var claimed = false
        _state.update { claimed = !it.busy; if (it.busy) it else it.copy(busy = true, error = null) }
        if (!claimed) return
        viewModelScope.launch {
            try {
                block()
                _state.update { it.copy(busy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = failure) }
            }
        }
    }

    private fun messageFor(p: BackupProblem) = when (p) {
        BackupProblem.WRONG_SECRET -> "That password or recovery key doesn't open this backup"
        BackupProblem.DAMAGED -> "This file is damaged"
        BackupProblem.NOT_A_BACKUP -> "This isn't a $APP_NAME backup"
        BackupProblem.NEWER_APP -> "This backup was made by a newer version of $APP_NAME. Update the app first."
    }
}
