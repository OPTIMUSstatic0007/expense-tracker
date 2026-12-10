package com.aditya.houseledger.backup.file

import com.aditya.houseledger.backup.snapshot.BackupSnapshot
import com.aditya.houseledger.backup.snapshot.SnapshotExporter
import com.aditya.houseledger.data.*
import com.aditya.houseledger.data.entities.*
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
            val ids = seedLedger(db)
            val sync = SyncMeta(editedAt = 5L, editedBy = "u1")
            db.tagDao().insert(TagEntity("tag1", ids.householdId, "Weekly", sync))
            db.entryTagDao().insert(EntryTagEntity(ids.dmartExpense, "tag1"))
            db.budgetDao().insert(BudgetEntity("bud1", ids.householdId, ids.groceries, 8_000_00, "2026-12", sync))
            db.recurringRuleDao().insert(
                RecurringRuleEntity(
                    "rr1", ids.householdId, EntryKind.EXPENSE, 499_00, ids.upi, null, ids.groceries, "Netflix", "",
                    RecurringFrequency.MONTHLY, 5, null, RecurringMode.ASK, "2027-01-05", true, sync,
                ),
            )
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
        // every table travels, none is trivially empty
        assertTrue(out.household.isNotEmpty() && out.members.isNotEmpty() && out.wallets.isNotEmpty())
        assertTrue(out.categories.isNotEmpty() && out.tags.isNotEmpty() && out.entryTags.isNotEmpty())
        assertTrue(out.budgets.isNotEmpty() && out.recurringRules.isNotEmpty())
        assertEquals("tag1", out.entryTags.single().tagId)
        assertEquals("bud1", out.budgets.single().id)
        assertEquals("rr1", out.recurringRules.single().id)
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
    fun headerIsCoveredByAad() {
        // Change one base64 char of the RECOVERY slot salt: header still parses, password slot still unwraps,
        // so only the AAD can notice. Length unchanged, so headerLen is unchanged.
        val bytes = encode()
        val headerLen = java.nio.ByteBuffer.wrap(bytes, 5, 4).int
        val header = String(bytes, 9, headerLen, Charsets.UTF_8)
        val recoveryAt = header.indexOf("\"type\":\"recovery\"")
        val saltAt = header.indexOf("\"salt\":\"", recoveryAt) + "\"salt\":\"".length
        val tampered = header.toCharArray()
        tampered[saltAt] = if (tampered[saltAt] == 'A') 'B' else 'A'
        val out = bytes.copyOf()
        tampered.concatToString().encodeToByteArray().copyInto(out, 9)
        assertDecodeFails<BackupError.Corrupt>(out)
    }

    @Test
    fun newerFormatVersionIsReportedAsNewerApp() {
        val bytes = encode()
        bytes[4] = 2
        val e = assertDecodeFails<BackupError.NewerFormat>(bytes)
        assertEquals(2, e.fileFormat)
        bytes[4] = 0xFF.toByte()
        assertEquals(255, assertDecodeFails<BackupError.NewerFormat>(bytes).fileFormat)
    }

    @Test
    fun formatVersionZeroIsNotABackup() {
        val bytes = encode()
        bytes[4] = 0
        assertDecodeFails<BackupError.NotABackup>(bytes)
    }

    @Test
    fun tooManyKeySlotsIsCorrupt() {
        val bytes = encode()
        val headerLen = java.nio.ByteBuffer.wrap(bytes, 5, 4).int
        val header = String(bytes, 9, headerLen, Charsets.UTF_8)
        val slots = Regex("\\{\"type\":[^}]*\\}").findAll(header).map { it.value }.toList()
        assertEquals(2, slots.size)
        val bigger = header.replace(slots.last(), (slots + slots + slots).joinToString(","))
            .let { it.substring(0, it.indexOf("\"keys\":[") + 8) + (slots + slots + slots.take(1)).joinToString(",") + "]}" }
        val hb = bigger.encodeToByteArray()
        val out = bytes.copyOfRange(0, 5) + java.nio.ByteBuffer.allocate(4).putInt(hb.size).array() + hb + bytes.copyOfRange(9 + headerLen, bytes.size)
        assertDecodeFails<BackupError.Corrupt>(out)
    }

    @Test
    fun emptySecretIsWrongSecret() {
        val bytes = encode()
        assertDecodeFails<BackupError.WrongSecret>(bytes, "")
        assertDecodeFails<BackupError.WrongSecret>(bytes, "---- ----") // normalizes to an empty recovery key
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
