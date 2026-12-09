package com.aditya.houseledger.testing

import com.aditya.houseledger.core.Clock

class FixedClock(var now: Long) : Clock {
    override fun nowMs(): Long = now
}
