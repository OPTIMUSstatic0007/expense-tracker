package com.aditya.houseledger.ui.health

import androidx.compose.runtime.compositionLocalOf
import com.aditya.houseledger.platform.FileGateway
import com.aditya.houseledger.ui.backup.RestoreSource
import com.aditya.houseledger.ui.nav.Route

/** What Data health and Switching need from the file picker and the backup screens. The platform binds them later. */
enum class HealthFileAction { EXPORT_BACKUP, RESTORE_FROM_FILE, RESTORE_POINT, EXPORT_CSV, IMPORT_CSV }

/**
 * The seam to what only the phone can do: pick or create a file, and open the backup and restore screens. Until a
 * platform binds it ([UnboundHealthFileActions]) every action reports why it is unavailable, and the screens show the
 * button disabled with that reason. Nothing here ever does nothing silently.
 */
interface HealthFileActions {
    /** Null when [action] works; otherwise the plain reason it does not (shown next to the disabled button). */
    fun unavailableReason(action: HealthFileAction): String?

    /** Opens the backup export flow. */
    fun exportBackup()

    /** Opens the restore flow for a backup file the user picks. */
    fun restoreFromFile()

    /** Opens the restore flow for the restore point [pointId] on this phone. */
    fun restorePoint(pointId: String)

    /** Lets the user save [text] as a file called [fileName]. False when they cancelled. */
    suspend fun saveCsv(fileName: String, text: String): Boolean

    /** Lets the user pick a CSV file and returns its text; null when they cancelled. */
    suspend fun pickCsv(): String?
}

/** The state before a platform binds the picker: everything is unavailable, with a reason. */
object UnboundHealthFileActions : HealthFileActions {
    private const val REASON = "Needs the file picker, which this build doesn't have yet."
    override fun unavailableReason(action: HealthFileAction): String = REASON
    override fun exportBackup() = Unit
    override fun restoreFromFile() = Unit
    override fun restorePoint(pointId: String) = Unit
    override suspend fun saveCsv(fileName: String, text: String): Boolean = false
    override suspend fun pickCsv(): String? = null
}

/** The working actions: the picker is [gateway], and the backup flows are screens opened through [open]. */
class PickerHealthFileActions(private val gateway: FileGateway, private val open: (Route) -> Unit) : HealthFileActions {
    override fun unavailableReason(action: HealthFileAction): String? = null
    override fun exportBackup() = open(Route.BackupExport)
    override fun restoreFromFile() = open(Route.Restore(RestoreSource.File.encoded()))
    override fun restorePoint(pointId: String) = open(Route.Restore(RestoreSource.Point(pointId).encoded()))

    override suspend fun saveCsv(fileName: String, text: String): Boolean {
        val target = gateway.createDocument(fileName, "text/csv") ?: return false
        gateway.write(target, text.encodeToByteArray())
        return true
    }

    // Some file apps report a CSV as a spreadsheet or as plain bytes; the importer checks the content anyway.
    override suspend fun pickCsv(): String? =
        gateway.openDocument(listOf("text/*", "application/csv", "application/vnd.ms-excel", "application/octet-stream"))
            ?.let { gateway.read(it).decodeToString() }
}

/** Provided by the app's host; defaults to [UnboundHealthFileActions]. */
val LocalHealthFileActions = compositionLocalOf<HealthFileActions> { UnboundHealthFileActions }
