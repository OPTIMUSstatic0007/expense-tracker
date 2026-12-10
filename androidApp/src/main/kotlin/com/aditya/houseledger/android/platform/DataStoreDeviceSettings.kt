package com.aditya.houseledger.android.platform

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aditya.houseledger.platform.DeviceSettings
import com.aditya.houseledger.platform.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.deviceStore by preferencesDataStore(name = "device_settings")

class DataStoreDeviceSettings(context: Context) : DeviceSettings {
    private val store = context.applicationContext.deviceStore

    override val themeMode: Flow<ThemeMode> = store.data.map { prefs ->
        prefs[KEY]?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } } ?: ThemeMode.SYSTEM
    }

    override suspend fun setThemeMode(m: ThemeMode) {
        store.edit { it[KEY] = m.name }
    }

    private companion object {
        val KEY = stringPreferencesKey("theme.mode")
    }
}
