package com.aditya.houseledger.money

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Local calendar date (YYYY-MM-DD) of [epochMs] in [zone]; defaults to the device zone. */
@OptIn(ExperimentalTime::class)
fun toOccurredDate(epochMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()): String =
    Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(zone).date.toString()

/** "2026-12-10" -> "2026-12". */
fun yearMonthOf(occurredDate: String): String = occurredDate.take(7)

/** First and last date (inclusive) of a "YYYY-MM" month. */
fun monthRange(yearMonth: String): Pair<String, String> {
    val first = LocalDate.parse("$yearMonth-01")
    val last = first.plus(DatePeriod(months = 1)).minus(DatePeriod(days = 1))
    return first.toString() to last.toString()
}
