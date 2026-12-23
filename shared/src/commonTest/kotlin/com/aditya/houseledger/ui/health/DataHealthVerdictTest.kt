package com.aditya.houseledger.ui.health

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DataHealthVerdictTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 100 * day

    private fun inputs(
        dirty: Int = 0, failures: Int = 0, lastSyncAt: Long? = now - 1000, lastOffPhoneAt: Long? = now - 2 * day,
        healthy: Boolean? = true,
    ) = HealthInputs(dirty, failures, lastSyncAt, lastOffPhoneAt, healthy, now)

    @Test fun verdictTable() {
        assertEquals(HealthVerdict(HealthLevel.SAFE, emptyList()), verdict(inputs()))

        val dirty = verdict(inputs(dirty = 1))
        assertEquals(HealthLevel.ATTENTION, dirty.level)
        assertEquals(listOf("1 change waiting to upload"), dirty.reasons)
        assertEquals(listOf("3 changes waiting to upload"), verdict(inputs(dirty = 3)).reasons)

        val failed = verdict(inputs(failures = 1))
        assertEquals(HealthLevel.AT_RISK, failed.level)
        assertEquals("1 change couldn't upload", failed.reasons.first())

        val old = verdict(inputs(lastOffPhoneAt = now - 8 * day))
        assertEquals(HealthLevel.ATTENTION, old.level)
        assertEquals(listOf("Last backup off this phone was 8 days ago"), old.reasons)

        assertEquals(HealthLevel.AT_RISK, verdict(inputs(healthy = false)).level)
        assertEquals(HealthLevel.AT_RISK, verdict(inputs(healthy = null)).level)
    }

    @Test fun uploadsAndDownloadsThatFailedAreCountedApart() {
        val both = HealthInputs(0, 3, now - 1000, now - 2 * day, true, now, downloadFailures = 1)
        assertEquals(listOf("2 changes couldn't upload", "1 item in the cloud couldn't be read"), verdict(both).reasons)
        val downloads = verdict(both.copy(failures = 2, downloadFailures = 2))
        assertEquals(HealthVerdict(HealthLevel.AT_RISK, listOf("2 items in the cloud couldn't be read")), downloads)
    }

    @Test fun boundariesAreInclusive() {
        assertEquals(HealthLevel.SAFE, verdict(inputs(lastOffPhoneAt = now - 7 * day)).level)
        assertEquals(HealthLevel.ATTENTION, verdict(inputs(lastOffPhoneAt = now - 7 * day - 1)).level)
        assertEquals(HealthLevel.SAFE, verdict(inputs(lastSyncAt = now - day)).level)
        assertEquals(HealthLevel.ATTENTION, verdict(inputs(lastSyncAt = now - day - 1)).level)
    }

    @Test fun neverSyncedOrBackedUpNeedsAttention() {
        assertEquals(listOf("Not synced yet"), verdict(inputs(lastSyncAt = null)).reasons)
        assertEquals(listOf("No backup saved off this phone yet"), verdict(inputs(lastOffPhoneAt = null)).reasons)
    }

    @Test fun worstReasonComesFirstAndAtRiskWinsOverAttention() {
        val v = verdict(inputs(dirty = 2, failures = 2, lastOffPhoneAt = now - 9 * day, healthy = false))
        assertEquals(HealthLevel.AT_RISK, v.level)
        assertEquals("2 changes couldn't upload", v.reasons[0])
        assertEquals("The newest restore point on this phone failed its check", v.reasons[1])
        assertTrue(v.reasons.size == 4)
    }

    @Test fun agoLabels() {
        assertEquals("just now", agoLabel(59 * 60 * 1000))
        assertEquals("1 hour ago", agoLabel(60 * 60 * 1000))
        assertEquals("5 hours ago", agoLabel(5 * 60 * 60 * 1000))
        assertEquals("1 day ago", agoLabel(day))
        assertEquals("just now", agoLabel(-5))
    }
}
