package com.aditya.houseledger.platform

import androidx.compose.runtime.staticCompositionLocalOf
import com.aditya.houseledger.data.entities.RecurringRuleEntity

/** Notifications the app sends. Everything they say is also visible in the app, so a refused permission loses nothing. */
interface Notifier {
    fun recurringDue(rule: RecurringRuleEntity, period: String)
    fun budgetThreshold(category: String, percent: Int, spentPaise: Long, limitPaise: Long)

    /** Asks for the permission where the system needs it. Called when a rule or budget is first saved, never at launch. */
    fun askPermission()
}

object NoNotifier : Notifier {
    override fun recurringDue(rule: RecurringRuleEntity, period: String) = Unit
    override fun budgetThreshold(category: String, percent: Int, spentPaise: Long, limitPaise: Long) = Unit
    override fun askPermission() = Unit
}

val LocalNotifier = staticCompositionLocalOf<Notifier> { NoNotifier }
