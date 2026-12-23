package com.aditya.houseledger.backup.file

import com.aditya.houseledger.backup.points.RestorePoint
import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.backup.snapshot.BackupSnapshot
import com.aditya.houseledger.backup.snapshot.SnapshotExporter
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.data.HouseLedgerDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class JvmBackupFiles(
    private val db: HouseLedgerDatabase,
    private val points: RestorePointManager,
    private val clock: Clock,
    private val appVersion: String,
    private val iterations: Int = BackupCodec.DEFAULT_ITERATIONS,
) : BackupFiles {
    override suspend fun encode(password: CharArray, recoveryKey: String): ByteArray {
        val snapshot = SnapshotExporter(db).export(appVersion, clock)
        return withContext(Dispatchers.Default) { BackupCodec.encode(snapshot, password, recoveryKey, iterations) }
    }

    override suspend fun decode(bytes: ByteArray, secret: CharArray): BackupSnapshot = withContext(Dispatchers.Default) {
        try {
            BackupCodec.decode(bytes, secret)
        } catch (e: BackupError) {
            throw BackupFileException(
                when (e) {
                    BackupError.WrongSecret -> BackupProblem.WRONG_SECRET
                    BackupError.Corrupt -> BackupProblem.DAMAGED
                    BackupError.NotABackup -> BackupProblem.NOT_A_BACKUP
                    is BackupError.NewerSchema, is BackupError.NewerFormat -> BackupProblem.NEWER_APP
                },
                e,
            )
        }
    }

    override suspend fun snapshotOf(point: RestorePoint): BackupSnapshot = points.snapshotOf(point, appVersion)

    override fun newRecoveryKey(): String = RecoveryKey.generate()

    /** `iterations:salt:hash`, base64. */
    override suspend fun passwordCheck(password: CharArray): String = withContext(Dispatchers.Default) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val b64 = Base64.getEncoder()
        "$iterations:${b64.encodeToString(salt)}:${b64.encodeToString(hash(password, salt, iterations))}"
    }

    override suspend fun passwordMatches(password: CharArray, check: String): Boolean = withContext(Dispatchers.Default) {
        val parts = check.split(':')
        if (parts.size != 3 || password.isEmpty()) return@withContext false
        val b64 = Base64.getDecoder()
        MessageDigest.isEqual(hash(password, b64.decode(parts[1]), parts[0].toInt()), b64.decode(parts[2]))
    }

    private fun hash(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
