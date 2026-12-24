package com.aditya.houseledger.lock

import kotlin.test.Test
import kotlin.test.assertEquals

class LockStateTest {
    private var now = 1_000_000L
    private fun state(timeout: LockTimeout = LockTimeout.ONE_MINUTE, enabled: Boolean = true) = LockState { now }.also { it.setPolicy(LockPolicy(enabled, timeout)) }
    private fun LockState.away(ms: Long): Boolean? { onBackground(); now += ms; onForeground(); return locked.value }

    @Test fun lockPolicyTimings() {
        val minute = LockPolicy(true, LockTimeout.ONE_MINUTE)
        assertEquals(listOf(false, true, true), listOf(59_000L, 60_000L, 61_000L).map { minute.shouldLock(0, it, coldStart = false) })
        assertEquals(true, LockPolicy(true, LockTimeout.IMMEDIATELY).shouldLock(5, 5, coldStart = false))
        assertEquals(false, LockPolicy(false, LockTimeout.IMMEDIATELY).shouldLock(0, 900_000, coldStart = true))
        assertEquals(true, minute.shouldLock(null, 0, coldStart = true))
    }

    @Test fun everyColdStartIsLockedAndNothingIsKnownBeforeTheSettingIsRead() {
        assertEquals(null, LockState { now }.locked.value)
        assertEquals(true, state().locked.value)
        assertEquals(false, state(enabled = false).locked.value)
    }

    @Test fun locksOnlyAfterTheTimeAway() {
        val s = state().apply { onUnlocked() }
        assertEquals(false, s.away(59_000))
        assertEquals(true, s.away(61_000))
        assertEquals(true, s.away(1)) // still locked: leaving and returning is no way in
        s.onUnlocked()
        assertEquals(false, s.locked.value)
        s.onForeground() // a rotation or a second start without having been away
        assertEquals(false, s.locked.value)
    }

    @Test fun theUnlockPageItselfDoesNotLockAgain() {
        val s = state(LockTimeout.IMMEDIATELY)
        s.onBackground(); s.onUnlocked(); s.onForeground() // older phones show the check as a page of its own
        assertEquals(false, s.locked.value)
    }

    @Test fun choosingAFileDoesNotLockForAFewMinutes() {
        val s = state(LockTimeout.IMMEDIATELY).apply { onUnlocked(); visitingPicker() }
        assertEquals(false, s.away(120_000))
        assertEquals(true, s.away(1)) // only that one visit
        s.onUnlocked(); s.visitingPicker()
        assertEquals(true, s.away(300_000))
    }

    @Test fun changingTheSetting() {
        val s = state(enabled = false)
        s.setPolicy(LockPolicy(true, LockTimeout.IMMEDIATELY))
        assertEquals(false, s.locked.value)
        assertEquals(true, s.away(0))
        s.setPolicy(LockPolicy(false, LockTimeout.IMMEDIATELY))
        assertEquals(false, s.locked.value)
    }
}
