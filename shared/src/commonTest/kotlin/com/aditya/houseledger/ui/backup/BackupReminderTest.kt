package com.aditya.houseledger.ui.backup

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackupReminderTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val now = 100 * day

    @Test fun reminderAfterSevenDays() {
        assertFalse(backupReminderDue(now - (7 * day - hour), now)) // 6 days 23 h
        assertTrue(backupReminderDue(now - (7 * day + 60_000), now)) // 7 days 1 min
        assertTrue(backupReminderDue(null, now))
    }
}
