package com.aditya.houseledger.ui.health

import androidx.compose.runtime.compositionLocalOf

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

/** Provided by the app's host; defaults to [UnboundHealthFileActions]. */
val LocalHealthFileActions = compositionLocalOf<HealthFileActions> { UnboundHealthFileActions }
