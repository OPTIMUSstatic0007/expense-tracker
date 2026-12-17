package com.aditya.houseledger.ui.home

import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.ledger.DayTotal
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.datetime.minus

/** One day of the Home list. [total] always comes from SQL over the whole day, never from [entries]. */
data class DaySection(val date: String, val label: String, val entries: List<EntryEntity>, val total: DayTotal)

internal val DAY_NAMES = mapOf(
    DayOfWeek.MONDAY to "Mon", DayOfWeek.TUESDAY to "Tue", DayOfWeek.WEDNESDAY to "Wed", DayOfWeek.THURSDAY to "Thu",
    DayOfWeek.FRIDAY to "Fri", DayOfWeek.SATURDAY to "Sat", DayOfWeek.SUNDAY to "Sun",
)
internal val MONTH_NAMES = Month.entries.associateWith { it.name.take(1) + it.name.drop(1).take(2).lowercase() }

/** Groups [entries] (already in display order) by occurredDate. [today] is the device-local date, passed in. */
fun groupByDay(entries: List<EntryEntity>, totals: Map<String, DayTotal>, today: String): List<DaySection> {
    val todayDate = LocalDate.parse(today)
    val yesterday = todayDate.minus(DatePeriod(days = 1)).toString()
    return entries.groupBy { it.occurredDate }.map { (date, rows) ->
        DaySection(
            date = date,
            label = when (date) {
                today -> "Today"
                yesterday -> "Yesterday"
                else -> LocalDate.parse(date).let { "${DAY_NAMES.getValue(it.dayOfWeek)}, ${it.day} ${MONTH_NAMES.getValue(it.month)}" }
            },
            entries = rows,
            total = totals[date] ?: DayTotal(date, 0, 0),
        )
    }
}
