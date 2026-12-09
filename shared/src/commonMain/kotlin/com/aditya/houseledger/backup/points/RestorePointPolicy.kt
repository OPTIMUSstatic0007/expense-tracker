package com.aditya.houseledger.backup.points

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

enum class PointKind { SCHEDULED, BEFORE_ACTION }

@Serializable
data class RestorePoint(
    val id: String,
    val kind: PointKind,
    val label: String,
    val createdAt: Long,
    val fileName: String,
    val healthy: Boolean,
    val sizeBytes: Long,
)

/** Grandfather-father-son retention. Pure function so the rules can be tested exhaustively. */
object RestorePointPolicy {
    private const val DAY_MS = 24L * 3600 * 1000
    private const val KEEP_DAYS = 7
    private const val KEEP_WEEKS = 4
    private const val KEEP_MONTHS = 12
    private const val BEFORE_ACTION_MAX = 10

    @OptIn(ExperimentalTime::class)
    fun idsToKeep(points: List<RestorePoint>, nowMs: Long, zone: TimeZone): Set<String> {
        val keep = HashSet<String>()
        val cutoff = nowMs - 30 * DAY_MS
        val newestFirst = points.sortedByDescending { it.createdAt }

        // 1. Unhealthy points are only kept for inspection, and never fill a bucket.
        newestFirst.filter { !it.healthy && it.createdAt >= cutoff }.forEach { keep += it.id }
        val healthy = newestFirst.filter { it.healthy }

        // 2. The newest healthy point is always kept.
        healthy.firstOrNull()?.let { keep += it.id }

        // 3. Safety points taken before a restore/import/migration.
        healthy.filter { it.kind == PointKind.BEFORE_ACTION && it.createdAt >= cutoff }
            .take(BEFORE_ACTION_MAX).forEach { keep += it.id }

        // 4. Scheduled points: newest per day / ISO week / month, most recent buckets that have a point.
        val scheduled = healthy.filter { it.kind == PointKind.SCHEDULED }
            .map { it to Instant.fromEpochMilliseconds(it.createdAt).toLocalDateTime(zone).date }

        fun <K> newestPerBucket(limit: Int, key: (LocalDate) -> K) {
            val seen = LinkedHashSet<K>()
            for ((p, date) in scheduled) { // newest first, so the first hit per bucket is its newest point
                val k = key(date)
                if (seen.add(k)) {
                    if (seen.size > limit) break
                    keep += p.id
                }
            }
        }
        newestPerBucket(KEEP_DAYS) { it }
        newestPerBucket(KEEP_WEEKS) { isoWeek(it) }
        newestPerBucket(KEEP_MONTHS) { it.year * 100 + (it.month.ordinal + 1) }
        return keep
    }

    /** ISO-8601 week-year * 100 + week number (Monday-based; week 1 holds the year's first Thursday). */
    internal fun isoWeek(date: LocalDate): Int {
        val offsetToThursday = DayOfWeek.THURSDAY.ordinal - date.dayOfWeek.ordinal
        val thursday = LocalDate.fromEpochDays(date.toEpochDays() + offsetToThursday)
        val week = (thursday.dayOfYear - 1) / 7 + 1
        return thursday.year * 100 + week
    }
}
