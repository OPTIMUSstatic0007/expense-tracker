package com.aditya.houseledger.backup.file

import com.aditya.houseledger.backup.points.RestorePoint
import com.aditya.houseledger.backup.snapshot.BackupSnapshot

/** Why a backup could not be opened. */
enum class BackupProblem { WRONG_SECRET, DAMAGED, NOT_A_BACKUP, NEWER_APP }

class BackupFileException(val problem: BackupProblem, cause: Throwable? = null) : Exception("backup file: $problem", cause)

/** Makes and opens `.hlbackup` files for one account. The crypto is platform code, so shared screens go through this. */
interface BackupFiles {
    /** The whole ledger as an encrypted file. Wipes [password]. */
    suspend fun encode(password: CharArray, recoveryKey: String): ByteArray

    /** Opens a file with its password or recovery key; throws [BackupFileException]. Wipes [secret]. */
    suspend fun decode(bytes: ByteArray, secret: CharArray): BackupSnapshot

    /** Reads a restore point kept on this device. */
    suspend fun snapshotOf(point: RestorePoint): BackupSnapshot
    fun newRecoveryKey(): String

    /** A salted hash to recognise [password] later without keeping it. Neither call wipes the password. */
    suspend fun passwordCheck(password: CharArray): String
    suspend fun passwordMatches(password: CharArray, check: String): Boolean
}

/** For sessions built without file support. */
object NoBackupFiles : BackupFiles {
    private fun no(): Nothing = throw UnsupportedOperationException("backup files are not available here")
    override suspend fun encode(password: CharArray, recoveryKey: String) = no()
    override suspend fun decode(bytes: ByteArray, secret: CharArray) = no()
    override suspend fun snapshotOf(point: RestorePoint) = no()
    override fun newRecoveryKey() = no()
    override suspend fun passwordCheck(password: CharArray) = no()
    override suspend fun passwordMatches(password: CharArray, check: String) = no()
}
