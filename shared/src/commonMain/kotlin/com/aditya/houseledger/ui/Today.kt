package com.aditya.houseledger.ui

import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.money.toOccurredDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.datetime.TimeZone

const val DAY_CHECK_MS = 30_000L

/** Today's date ("YYYY-MM-DD") now and again whenever it changes, for screens that stay open past midnight. */
fun todayFlow(clock: Clock, zone: TimeZone, everyMs: Long = DAY_CHECK_MS): Flow<String> = flow {
    while (true) {
        emit(toOccurredDate(clock.nowMs(), zone))
        delay(everyMs)
    }
}.distinctUntilChanged()
