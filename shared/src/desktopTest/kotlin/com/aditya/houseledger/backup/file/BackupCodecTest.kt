package com.aditya.houseledger.backup.file

import com.aditya.houseledger.backup.snapshot.BackupSnapshot
import com.aditya.houseledger.backup.snapshot.SnapshotExporter
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class BackupCodecTest {
    private val password = "correct horse"
    private val iters = 1_000
    private lateinit var snapshot: BackupSnapshot
    private lateinit var recoveryKey: String

    @BeforeTest
    fun setUp() = runBlocking {
        val db = testDb()
        try {
            seedLedger(db)
            snapshot = SnapshotExporter(db).export("1.0-test", FixedClock(noonIst("2026-12-10")))
        } finally { db.close() }
        recoveryKey = RecoveryKey.generate()
    }

    private fun encode(s: BackupSnapshot = snapshot) =
        BackupCodec.encode(s, password.toCharArray(), recoveryKey, iters)

    private inline fun <reified E : BackupError> assertDecodeFails(bytes: ByteArray, secret: String = password): E =
        assertFailsWith<E> { BackupCodec.decode(bytes, secret.toCharArray()) }

    @Test
    fun roundTripWithPassword() {
        val out = BackupCodec.decode(encode(), password.toCharArray())
        assertEquals(snapshot, out)
        assertEquals(9, out.entries.size)
        assertEquals(1, out.entries.count { it.sync.deletedAt != null })
        assertEquals(9, out.manifest.counts["entries"])
    }

    @Test
    fun roundTripWithRecoveryKey() {
        val messy = recoveryKey.lowercase().replace("-", " ")
        val out = BackupCodec.decode(encode(), RecoveryKey.normalize(messy).toCharArray())
        assertEquals(snapshot, out)
    }

    @Test
    fun wrongPassword() {
        assertDecodeFails<BackupError.WrongSecret>(encode(), "nope")
    }

    @Test
    fun flippedCiphertextByte() {
        val bytes = encode()
        bytes[bytes.size - 20] = (bytes[bytes.size - 20].toInt() xor 1).toByte()
        assertDecodeFails<BackupError.Corrupt>(bytes)
    }

    @Test
    fun truncatedFile() {
        val bytes = encode()
        assertDecodeFails<BackupError.Corrupt>(bytes.copyOf(bytes.size - 10))
    }

    @Test
    fun headerTamperingIsDetected() {
        val bytes = encode()
        // flip a byte inside the header JSON region (iterations digit area): AAD or parse must reject it
        val idx = 9 + 5
        bytes[idx] = (bytes[idx].toInt() xor 1).toByte()
        assertFails { BackupCodec.decode(bytes, password.toCharArray()) }
    }

    @Test
    fun newerSchema() {
        val newer = snapshot.copy(manifest = snapshot.manifest.copy(schemaVersion = HouseLedgerDatabase.VERSION + 1))
        val e = assertDecodeFails<BackupError.NewerSchema>(encode(newer))
        assertEquals(HouseLedgerDatabase.VERSION + 1, e.fileSchema)
        assertEquals(HouseLedgerDatabase.VERSION, e.appSchema)
    }

    @Test
    fun notABackup() {
        assertDecodeFails<BackupError.NotABackup>(ByteArray(100) { (it * 7 + 3).toByte() })
        assertDecodeFails<BackupError.NotABackup>(ByteArray(0))
    }

    @Test
    fun checksumMismatch() {
        val bytes = BackupCodec.encodeForTest(snapshot, password.toCharArray(), recoveryKey, iters) { parts ->
            val manifest = parts.getValue("manifest.json").decodeToString()
            val real = Regex("\"wallets.json\":\"([0-9a-f]{64})\"").find(manifest)!!.groupValues[1]
            parts["manifest.json"] = manifest.replace(real, "0".repeat(64)).encodeToByteArray()
        }
        assertDecodeFails<BackupError.Corrupt>(bytes)
    }

    @Test
    fun defaultIterationsIs310k() {
        val bytes = BackupCodec.encode(snapshot, password.toCharArray(), recoveryKey)
        assertTrue(bytes.decodeToString(0, minOf(bytes.size, 600), throwOnInvalidSequence = false).contains("\"iterations\":310000"))
        assertEquals(snapshot, BackupCodec.decode(bytes, password.toCharArray()))
    }

    @Test
    fun layoutAndRandomness() {
        val a = encode(); val b = encode()
        assertEquals("HLBK", a.decodeToString(0, 4))
        assertEquals(1, a[4].toInt())
        assertFalse(a.contentEquals(b)) // fresh salts, ivs and data key every time
    }

    @Test
    fun passwordCharArrayIsWiped() {
        val pw = password.toCharArray()
        BackupCodec.encode(snapshot, pw, recoveryKey, iters)
        assertTrue(pw.all { it == '\u0000' })
    }
}
