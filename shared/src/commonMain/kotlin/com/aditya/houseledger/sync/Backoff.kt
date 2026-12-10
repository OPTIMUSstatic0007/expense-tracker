package com.aditya.houseledger.sync

/** Push retry delays: 30 s, 2 min, 10 min, 1 h, then hourly. */
object Backoff {
    fun delayAfter(attempts: Int): Long = when (attempts) {
        1 -> 30_000L
        2 -> 120_000L
        3 -> 600_000L
        else -> 3_600_000L
    }
}
