package com.aditya.houseledger.budgets

/** The two points at which a budget notifies: nearly used, and used up. */
object BudgetThresholds {
    const val NEARLY = 80
    const val FULL = 100

    /** The highest threshold [percent] has reached above [previousNotified], or null when there is nothing new to say. */
    fun crossed(previousNotified: Int, percent: Int): Int? = listOf(FULL, NEARLY).firstOrNull { percent >= it && it > previousNotified }
}
