package com.aditya.houseledger.platform

import androidx.compose.runtime.compositionLocalOf

/** Small secrets kept encrypted on this device. [get] is null when the value is missing or can no longer be read. */
interface SecretStore {
    suspend fun get(key: String): CharArray?
    suspend fun put(key: String, value: CharArray)
    suspend fun remove(key: String)
}

/** What the backup screens need from the device. */
class BackupPlatform(val files: FileGateway, val secrets: SecretStore)

/** Provided by the app's host; null where there is no file picker, and the screens then say so. */
val LocalBackupPlatform = compositionLocalOf<BackupPlatform?> { null }
