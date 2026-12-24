package com.aditya.houseledger.platform

import com.aditya.houseledger.lock.LockTimeout
import kotlinx.coroutines.flow.Flow

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Device-level settings, shared by every account on this phone. */
interface DeviceSettings {
    val themeMode: Flow<ThemeMode>
    suspend fun setThemeMode(m: ThemeMode)

    /** Off unless the user turns it on. */
    val lockEnabled: Flow<Boolean>
    val lockTimeout: Flow<LockTimeout>
    suspend fun setLockEnabled(on: Boolean)
    suspend fun setLockTimeout(t: LockTimeout)
}
