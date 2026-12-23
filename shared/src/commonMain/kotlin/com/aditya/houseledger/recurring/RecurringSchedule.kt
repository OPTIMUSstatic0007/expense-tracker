package com.aditya.houseledger.recurring

import com.aditya.houseledger.data.RecurringFrequency
import com.aditya.houseledger.data.entities.RecurringRuleEntity
import com.aditya.houseledger.money.monthRange
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/** When a rule falls due. A period is "2026-12" for monthly rules and the ISO week "2026-W50" for weekly ones. */
object RecurringSchedule {
    fun periodOf(rule: RecurringRuleEntity, date: LocalDate): String = when (rule.frequency) {
        RecurringFrequency.MONTHLY -> date.toString().take(7)
        RecurringFrequency.WEEKLY -> {
            // An ISO week belongs to the year its Thursday is in.
            val thursday = monday(date).plus(DatePeriod(days = 3))
            "${thursday.year}-W${((thursday.dayOfYear - 1) / 7 + 1).toString().padStart(2, '0')}"
        }
    }

    /** The due day in the period [date] is in; day 31 becomes the last day of a shorter month. */
    private fun dueIn(rule: RecurringRuleEntity, date: LocalDate): LocalDate = when (rule.frequency) {
        RecurringFrequency.MONTHLY -> {
            val month = date.toString().take(7)
            val last = LocalDate.parse(monthRange(month).second)
            minOf(last, LocalDate.parse("$month-01").plus(DatePeriod(days = (rule.dayOfMonth ?: 1).coerceIn(1, 31) - 1)))
        }
        RecurringFrequency.WEEKLY -> monday(date).plus(DatePeriod(days = (rule.dayOfWeek ?: 1).coerceIn(1, 7) - 1))
    }

    /** The first due day strictly after [after]. */
    fun next(rule: RecurringRuleEntity, after: LocalDate): LocalDate {
        val here = dueIn(rule, after)
        if (here > after) return here
        return when (rule.frequency) {
            RecurringFrequency.MONTHLY -> dueIn(rule, LocalDate.parse("${after.toString().take(7)}-01").plus(DatePeriod(months = 1)))
            RecurringFrequency.WEEKLY -> here.plus(DatePeriod(days = 7))
        }
    }

    /** The first due day on or after [day]. */
    fun firstFrom(rule: RecurringRuleEntity, day: LocalDate): LocalDate = next(rule, day.minus(DatePeriod(days = 1)))

    private fun monday(date: LocalDate) = date.minus(DatePeriod(days = date.dayOfWeek.isoDayNumber - 1))
}
