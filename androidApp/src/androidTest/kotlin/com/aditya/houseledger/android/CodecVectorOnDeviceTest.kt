package com.aditya.houseledger.android

import androidx.test.platform.app.InstrumentationRegistry
import com.aditya.houseledger.backup.file.BackupCodec
import com.aditya.houseledger.backup.file.BackupError
import com.aditya.houseledger.backup.snapshot.BackupSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Runs the committed cross-platform vector (shared/testfixtures/vector-v1.hlbackup, written by the desktop JVM)
 * through Android's crypto providers. Values are pinned literals, matching BackupFixtureTest on desktop.
 * Password "p\u00e4ssw\u00f6rd \u20b9" (UTF-8, no normalization), recovery key 7QXD-MK3P-0ZT9-HV2C-WN5E-4RGB, 1000 iterations.
 */
class CodecVectorOnDeviceTest {
    private val password = "p\u00e4ssw\u00f6rd \u20b9"
    private val recovery = "7QXD-MK3P-0ZT9-HV2C-WN5E-4RGB"

    private fun fixture(): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("vector-v1.hlbackup").use { it.readBytes() }

    private fun assertVector(s: BackupSnapshot) {
        assertEquals("hh-vector", s.manifest.householdId)
        assertEquals("vector-1", s.manifest.appVersion)
        assertEquals("Vector Home", s.household.single().name)
        assertEquals(100_000L, s.wallets.single().openingBalancePaise)
        assertEquals(2, s.entries.size)
        val e1 = s.entries.single { it.id == "e-1" }
        assertEquals(12_345L, e1.amountPaise)
        assertEquals("weekly \u20b9 shop", e1.note)
        assertNull(e1.sync.deletedAt)
        assertEquals(1_700_060_000_000L, s.entries.single { it.id == "e-2" }.sync.deletedAt)
    }

    @Test
    fun decodesFixtureWithPassword() = assertVector(BackupCodec.decode(fixture(), password.toCharArray()))

    @Test
    fun decodesFixtureWithRecoveryKey() = assertVector(BackupCodec.decode(fixture(), recovery.toCharArray()))

    @Test
    fun wrongAndEmptySecretsAreWrongSecret() {
        assertThrows(BackupError.WrongSecret::class.java) { BackupCodec.decode(fixture(), "nope".toCharArray()) }
        assertThrows(BackupError.WrongSecret::class.java) { BackupCodec.decode(fixture(), CharArray(0)) }
    }

    @Test
    fun encodeDecodeRoundTripOnDevice() {
        val snapshot = BackupCodec.decode(fixture(), password.toCharArray())
        val bytes = BackupCodec.encode(snapshot, "round trip \u20b9".toCharArray(), recovery, 1_000)
        assertEquals(snapshot, BackupCodec.decode(bytes, "round trip \u20b9".toCharArray()))
        assertEquals(snapshot, BackupCodec.decode(bytes, recovery.toCharArray()))
    }
}
