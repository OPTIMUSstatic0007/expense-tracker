package com.aditya.houseledger.android.platform

import com.aditya.houseledger.lock.LockTimeout
import androidx.datastore.preferences.core.booleanPreferencesKey
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aditya.houseledger.platform.DeviceSettings
import com.aditya.houseledger.platform.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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

    override val lockEnabled: Flow<Boolean> = store.data.map { it[LOCK] ?: false }
    override val lockTimeout: Flow<LockTimeout> = store.data.map { prefs ->
        prefs[LOCK_AFTER]?.let { name -> LockTimeout.entries.firstOrNull { it.name == name } } ?: LockTimeout.ONE_MINUTE
    }

    override suspend fun setLockEnabled(on: Boolean) {
        store.edit { it[LOCK] = on }
    }

    override suspend fun setLockTimeout(t: LockTimeout) {
        store.edit { it[LOCK_AFTER] = t.name }
    }

    /** For small values that have no setting of their own, such as the last update check. */
    suspend fun getText(key: String): String? = store.data.first()[stringPreferencesKey(key)]
    suspend fun putText(key: String, value: String?) {
        store.edit { if (value == null) it.remove(stringPreferencesKey(key)) else it[stringPreferencesKey(key)] = value }
    }

    private companion object {
        val LOCK = booleanPreferencesKey("lock.enabled")
        val LOCK_AFTER = stringPreferencesKey("lock.timeout")
        val KEY = stringPreferencesKey("theme.mode")
    }
}
