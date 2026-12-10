package com.aditya.houseledger.backup.file

import com.aditya.houseledger.backup.snapshot.BackupManifest
import com.aditya.houseledger.backup.snapshot.BackupSnapshot
import com.aditya.houseledger.data.*
import com.aditya.houseledger.data.entities.*
import java.io.File
import kotlin.test.*

/**
 * Cross-platform test vector for the `.hlbackup` format. The committed file `shared/testfixtures/vector-v1.hlbackup`
 * is read by this test (desktop JVM) and by `CodecVectorOnDeviceTest` (Android), so both runtimes decode bytes that
 * were written once.
 *
 * Fixture parameters (also documented for the Windows reader):
 *  - password: "p\u00e4ssw\u00f6rd \u20b9" (UTF-8 bytes, no normalization)
 *  - recovery key: 7QXD-MK3P-0ZT9-HV2C-WN5E-4RGB
 *  - PBKDF2-HMAC-SHA256 iterations: 1000 (test only; production default is 310000)
 *
 * To regenerate (only if the snapshot below changes): set env HL_REGEN_FIXTURE=1 and run this test class.
 */
class BackupFixtureTest {
    private val fixture = File("testfixtures/vector-v1.hlbackup") // gradle runs tests with the module dir as cwd

    private fun tinySnapshot(): BackupSnapshot {
        val sync = SyncMeta(editedAt = 1_700_000_000_000L, editedBy = "u1", dirty = false, serverUpdatedAt = 1_700_000_000_500L)
        return BackupSnapshot(
            manifest = BackupManifest(
                schemaVersion = HouseLedgerDatabase.VERSION, appVersion = "vector-1", householdId = "hh-vector",
                createdAt = 1_700_000_100_000L,
                counts = mapOf("entries" to 2, "wallets" to 1, "categories" to 1),
            ),
            household = listOf(HouseholdEntity("hh-vector", "Vector Home", "u1", 1_700_000_000_000L)),
            members = listOf(MemberEntity("hh-vector", "u1", "Asha", 0xFF3366CC, MemberRole.OWNER, 1_700_000_000_000L)),
            wallets = listOf(WalletEntity("w-cash", "hh-vector", "Cash", WalletKind.CASH, 1_000_00, 0, false, sync)),
            categories = listOf(CategoryEntity("c-groc", "hh-vector", "Groceries", "\uD83D\uDED2", CategoryKind.EXPENSE, 0, false, sync)),
            tags = emptyList(), entryTags = emptyList(),
            entries = listOf(
                EntryEntity(
                    "e-1", "hh-vector", EntryKind.EXPENSE, 12_345L, "w-cash", null, "c-groc", "DMart", "weekly \u20b9 shop",
                    1_700_000_000_000L, "2023-11-15", "u1", 1_700_000_000_000L, null, null, sync,
                ),
                EntryEntity(
                    "e-2", "hh-vector", EntryKind.INCOME, 50_000_00L, "w-cash", null, null, "", "gone",
                    1_700_050_000_000L, "2023-11-15", "u1", 1_700_050_000_000L, null, null, sync.copy(deletedAt = 1_700_060_000_000L),
                ),
            ),
            budgets = emptyList(), recurringRules = emptyList(),
        )
    }

    @Test
    fun regenerateWhenRequested() {
        if (System.getenv("HL_REGEN_FIXTURE") != "1") return
        fixture.writeBytes(BackupCodec.encode(tinySnapshot(), PASSWORD.toCharArray(), RECOVERY, 1_000))
    }

    @Test
    fun decodesWithPassword() = assertVector(BackupCodec.decode(fixture.readBytes(), PASSWORD.toCharArray()))

    @Test
    fun decodesWithRecoveryKey() = assertVector(BackupCodec.decode(fixture.readBytes(), RECOVERY.toCharArray()))

    @Test
    fun decodesWithMessyRecoveryKey() =
        assertVector(BackupCodec.decode(fixture.readBytes(), "7qxd mk3p-0zt9 hv2c wn5e 4rgb".toCharArray()))

    @Test
    fun fixtureMatchesTinySnapshot() {
        assertEquals(tinySnapshot().copy(manifest = tinySnapshot().manifest.copy(sha256 = emptyMap())),
            BackupCodec.decode(fixture.readBytes(), PASSWORD.toCharArray()))
    }

    private fun assertVector(s: BackupSnapshot) {
        assertEquals("hh-vector", s.manifest.householdId)
        assertEquals("vector-1", s.manifest.appVersion)
        assertEquals("Vector Home", s.household.single().name)
        assertEquals(1_000_00L, s.wallets.single().openingBalancePaise)
        assertEquals(2, s.entries.size)
        val e1 = s.entries.single { it.id == "e-1" }
        assertEquals(12_345L, e1.amountPaise)
        assertEquals("weekly \u20b9 shop", e1.note)
        assertNull(e1.sync.deletedAt)
        assertEquals(1_700_060_000_000L, s.entries.single { it.id == "e-2" }.sync.deletedAt)
    }

    companion object {
        const val PASSWORD = "p\u00e4ssw\u00f6rd \u20b9"
        const val RECOVERY = "7QXD-MK3P-0ZT9-HV2C-WN5E-4RGB"
    }
}
