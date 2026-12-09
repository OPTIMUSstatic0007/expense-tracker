@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.aditya.houseledger.backup.points

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals

class RestorePointPolicyTest {
    private val utc = TimeZone.UTC
    private val day = 24L * 3600 * 1000

    private fun at(date: String, h: Int = 12): Long =
        LocalDate.parse(date).atTime(h, 0).toInstant(utc).toEpochMilliseconds()

    private fun point(
        id: String, ms: Long, kind: PointKind = PointKind.SCHEDULED, healthy: Boolean = true,
    ) = RestorePoint(id, kind, "l", ms, "$id.db", healthy, 1)

    private val now = at("2026-12-10", 13)

    @Test
    fun yearOfDailyPoints() {
        val points = generateSequence(LocalDate(2026, 1, 1)) { it.plus(DatePeriod(days = 1)) }
            .takeWhile { it <= LocalDate(2026, 12, 10) }
            .map { point(it.toString(), at(it.toString())) }.toList()
        val kept = RestorePolicyKept(points)
        val expected = listOf(
            "2026-12-04", "2026-12-05", "2026-12-06", "2026-12-07", "2026-12-08", "2026-12-09", "2026-12-10",
            "2026-11-22", "2026-11-29",
            "2026-11-30", "2026-10-31", "2026-09-30", "2026-08-31", "2026-07-31", "2026-06-30",
            "2026-05-31", "2026-04-30", "2026-03-31", "2026-02-28", "2026-01-31",
        ).toSet()
        assertEquals(20, kept.size)
        assertEquals(expected, kept)
    }

    private fun RestorePolicyKept(points: List<RestorePoint>) = RestorePointPolicy.idsToKeep(points, now, utc)

    @Test
    fun corruptNewestDoesNotCount() {
        val prev = point("prev", at("2026-12-09"))
        val newest = point("new", at("2026-12-10"), healthy = false)
        val kept = RestorePolicyKept(listOf(newest, prev))
        assertEquals(setOf("prev", "new"), kept) // prev kept; unhealthy kept 30 days for inspection
        // far older unhealthy newest: dropped, healthy kept
        val oldBad = point("bad", now - 40 * day, healthy = false)
        assertEquals(setOf("prev"), RestorePolicyKept(listOf(oldBad, prev)))
    }

    @Test
    fun allCorruptExceptOldOne() {
        val old = point("old", now - 200 * day)
        val bad = (1..5).map { point("bad$it", now - it * day, healthy = false) }
        val kept = RestorePolicyKept(bad + old)
        assert("old" in kept)
    }

    @Test
    fun beforeActionLimits() {
        val recent = (1..12).map { point("b$it", now - it * 1000L * 3600, PointKind.BEFORE_ACTION) }
        val tooOld = point("b31", now - 31 * day, PointKind.BEFORE_ACTION)
        val kept = RestorePolicyKept(recent + tooOld)
        assertEquals((1..10).map { "b$it" }.toSet(), kept)
    }
}
