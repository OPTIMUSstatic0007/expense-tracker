package com.aditya.houseledger.session

import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.money.toOccurredDate
import com.aditya.houseledger.platform.BackupPlatform
import com.aditya.houseledger.platform.FolderRef
import com.aditya.houseledger.ui.APP_NAME
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** SecretStore key of the recovery key that every later backup of [uid] is also locked with. */
fun recoveryKeyName(uid: String) = "backup.recoveryKey.$uid"
fun passwordCheckName(uid: String) = "backup.passwordCheck.$uid"
private fun weeklyPasswordName(uid: String) = "autoExport.password.$uid"

/** Everything this device keeps in its secret store for [uid]'s backups. */
fun backupSecretNames(uid: String) = listOf(recoveryKeyName(uid), passwordCheckName(uid), weeklyPasswordName(uid))

/**
 * The weekly automatic backup of one account. The folder and the last error live in the account's database, the password
 * in the device's [BackupPlatform.secrets]: after a move to another phone the folder is still known but the password is
 * not, so the backup reports that it needs setting up again instead of quietly being off.
 */
class WeeklyExport(
    private val session: AccountSession,
    private val platform: BackupPlatform,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    private val passwordName = weeklyPasswordName(session.user.uid)

    /** The chosen folder; null when the weekly backup is off. */
    suspend fun folder(): FolderRef? {
        val uri = read(FOLDER_KEY) ?: return null
        return FolderRef(uri, read(FOLDER_NAME_KEY) ?: "the chosen folder")
    }

    suspend fun lastError(): String? = read(WEEKLY_EXPORT_ERROR_KEY)

    /** Makes the first backup right away, and turns the weekly one on only if that worked. */
    suspend fun enable(folder: FolderRef, password: String) {
        export(folder, password)
        platform.secrets.put(passwordName, password.toCharArray())
        write(FOLDER_NAME_KEY, folder.displayName)
        write(FOLDER_KEY, folder.uri)
        write(WEEKLY_EXPORT_ERROR_KEY, "")
    }

    /** Files already in the folder stay. */
    suspend fun disable() {
        write(FOLDER_KEY, "")
        write(WEEKLY_EXPORT_ERROR_KEY, "")
        platform.secrets.remove(passwordName)
    }

    /** Later weekly backups use the new password. */
    suspend fun passwordChanged(password: String) {
        if (folder() != null) platform.secrets.put(passwordName, password.toCharArray())
    }

    /** One scheduled run. Does nothing when off; a failure is recorded in plain words for Data health, never thrown. */
    suspend fun run() {
        val folder = folder() ?: return
        val password = platform.secrets.get(passwordName)
        if (password == null || platform.secrets.get(recoveryKeyName(session.user.uid)) == null) {
            write(WEEKLY_EXPORT_ERROR_KEY, "The weekly backup needs its password again. Open Backup, turn it off and on.")
            return
        }
        try {
            export(folder, password.concatToString())
            write(WEEKLY_EXPORT_ERROR_KEY, "")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            write(WEEKLY_EXPORT_ERROR_KEY, "The weekly backup couldn't save to ${folder.displayName}. Open Backup, turn it off and on, and choose the folder again.")
        }
    }

    private suspend fun export(folder: FolderRef, password: String) {
        val recoveryKey = platform.secrets.get(recoveryKeyName(session.user.uid)) ?: error("no recovery key on this device")
        val bytes = session.backupFiles.encode(password.toCharArray(), recoveryKey.concatToString())
        val name = "$APP_NAME-${toOccurredDate(session.clock.nowMs(), zone)}.hlbackup"
        // Together, so a stopped worker can't leave a saved file that is never recorded.
        withContext(NonCancellable) {
            platform.files.writeInFolder(folder, name, bytes)
            BackupLog(session.db).recordOffPhoneExport(session.clock.nowMs())
        }
    }

    private suspend fun read(key: String) = session.db.syncStateDao().getByKey(key)?.value?.ifEmpty { null }
    private suspend fun write(key: String, value: String) = session.db.syncStateDao().upsert(SyncStateEntity(key, value))

    private companion object {
        const val FOLDER_KEY = "autoExport.folder"
        const val FOLDER_NAME_KEY = "autoExport.folderName"
    }
}

/** sync_state key: why the last weekly backup failed; empty or missing when it did not. */
const val WEEKLY_EXPORT_ERROR_KEY = "autoExport.lastError"
