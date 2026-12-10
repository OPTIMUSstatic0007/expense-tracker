package com.aditya.houseledger.ui.backup

private const val SEVEN_DAYS_MS = 7L * 24 * 60 * 60 * 1000

/** True when no off-phone backup was ever exported, or the last one is more than 7 days old. */
fun backupReminderDue(lastOffPhoneAt: Long?, now: Long): Boolean =
    lastOffPhoneAt == null || now - lastOffPhoneAt > SEVEN_DAYS_MS
