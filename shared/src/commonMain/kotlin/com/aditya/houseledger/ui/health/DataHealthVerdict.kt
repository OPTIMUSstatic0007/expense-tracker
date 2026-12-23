package com.aditya.houseledger.ui.health

private const val HOUR_MS = 60L * 60 * 1000
private const val DAY_MS = 24 * HOUR_MS

/** How safe the data is, from worst to best reading: [AT_RISK] first. */
enum class HealthLevel { SAFE, ATTENTION, AT_RISK }

/**
 * What the Data health screen knows. [newestPointHealthy] is true when the newest restore point on this phone passed
 * its integrity check, false when it did not, and null when the phone has no restore point at all. [failures] counts
 * every failed row; [downloadFailures] says how many of them are cloud items this phone could not read.
 */
data class HealthInputs(
    val dirty: Int,
    val failures: Int,
    val lastSyncAt: Long?,
    val lastOffPhoneAt: Long?,
    val newestPointHealthy: Boolean?,
    val now: Long,
    val downloadFailures: Int = 0,
    /** Why the last automatic weekly backup failed, in plain words. */
    val weeklyExportError: String? = null,
)

/** The verdict and, for anything but [HealthLevel.SAFE], the plain reasons for it (worst first). */
data class HealthVerdict(val level: HealthLevel, val reasons: List<String>)

/**
 * SAFE: nothing waiting, nothing failed, synced within 24 hours, a backup off the phone within 7 days and a healthy
 * newest restore point. AT_RISK: a failure, or no healthy restore point. ATTENTION: anything else that is not SAFE.
 */
fun verdict(i: HealthInputs): HealthVerdict {
    val risk = mutableListOf<String>()
    val attention = mutableListOf<String>()

    val uploads = i.failures - i.downloadFailures
    if (uploads > 0) risk += if (uploads == 1) "1 change couldn't upload" else "$uploads changes couldn't upload"
    if (i.downloadFailures > 0) {
        risk += if (i.downloadFailures == 1) "1 item in the cloud couldn't be read" else "${i.downloadFailures} items in the cloud couldn't be read"
    }
    when (i.newestPointHealthy) {
        true -> Unit
        false -> risk += "The newest restore point on this phone failed its check"
        null -> risk += "No restore point on this phone yet"
    }

    if (i.dirty > 0) attention += if (i.dirty == 1) "1 change waiting to upload" else "${i.dirty} changes waiting to upload"
    val sync = i.lastSyncAt
    if (sync == null) attention += "Not synced yet"
    else if (i.now - sync > DAY_MS) attention += "Last synced ${agoLabel(i.now - sync)}"
    val backup = i.lastOffPhoneAt
    if (backup == null) attention += "No backup saved off this phone yet"
    else if (i.now - backup > 7 * DAY_MS) attention += "Last backup off this phone was ${agoLabel(i.now - backup)}"

    i.weeklyExportError?.let { attention += it.removeSuffix(".") }

    val level = when {
        risk.isNotEmpty() -> HealthLevel.AT_RISK
        attention.isNotEmpty() -> HealthLevel.ATTENTION
        else -> HealthLevel.SAFE
    }
    return HealthVerdict(level, risk + attention)
}

/** "3 days ago", "5 hours ago", "just now". A time in the future reads as just now. */
fun agoLabel(elapsedMs: Long): String {
    val days = elapsedMs / DAY_MS
    val hours = elapsedMs / HOUR_MS
    return when {
        days >= 1 -> if (days == 1L) "1 day ago" else "$days days ago"
        hours >= 1 -> if (hours == 1L) "1 hour ago" else "$hours hours ago"
        else -> "just now"
    }
}
