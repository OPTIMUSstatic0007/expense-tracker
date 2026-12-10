package com.aditya.houseledger.platform

import kotlinx.coroutines.flow.Flow

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Device-level settings, shared by every account on this phone. */
interface DeviceSettings {
    val themeMode: Flow<ThemeMode>
    suspend fun setThemeMode(m: ThemeMode)
}
