package com.aditya.houseledger.lock

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How long the app may be away before it asks again. */
enum class LockTimeout(val ms: Long, val label: String) {
    IMMEDIATELY(0, "Straight away"),
    ONE_MINUTE(60_000, "After 1 minute"),
    FIVE_MINUTES(300_000, "After 5 minutes"),
}

data class LockPolicy(val enabled: Boolean, val timeout: LockTimeout) {
    fun shouldLock(backgroundedAt: Long?, now: Long, coldStart: Boolean): Boolean = when {
        !enabled -> false
        coldStart -> true
        backgroundedAt == null -> false
        else -> now - backgroundedAt >= timeout.ms
    }
}

/**
 * Whether the app is locked. Driven by the whole process going to the background and back, so a rotation never counts.
 * [elapsed] is time since boot: changing the phone's clock can't get past the lock. Call everything on the main thread.
 */
class LockState(private val elapsed: () -> Long) {
    private var policy: LockPolicy? = null
    private var backgroundedAt: Long? = null
    private var visitingPicker = false
    private val state = MutableStateFlow<Boolean?>(null)

    /** Null until the setting has been read; nothing may be shown before that. */
    val locked: StateFlow<Boolean?> = state.asStateFlow()

    /** The first policy after the process starts is a cold start. Turning the lock on later doesn't lock the open app. */
    fun setPolicy(new: LockPolicy) {
        val first = policy == null
        policy = new
        if (first) state.value = new.shouldLock(null, elapsed(), coldStart = true) else if (!new.enabled) state.value = false
    }

    fun onBackground() {
        if (state.value == false) backgroundedAt = elapsed()
    }

    fun onForeground() {
        val away = backgroundedAt
        val current = policy
        // Choosing where to save a backup leaves the app too; locking on the way back would lose that backup.
        val allowed = if (visitingPicker) current?.copy(timeout = LockTimeout.FIVE_MINUTES) else current
        backgroundedAt = null
        visitingPicker = false
        if (allowed?.shouldLock(away, elapsed(), coldStart = false) == true) state.value = true
    }

    /** The app itself is about to open the system's file picker. */
    fun visitingPicker() {
        visitingPicker = true
    }

    fun onUnlocked() {
        backgroundedAt = null
        state.value = false
    }
}
