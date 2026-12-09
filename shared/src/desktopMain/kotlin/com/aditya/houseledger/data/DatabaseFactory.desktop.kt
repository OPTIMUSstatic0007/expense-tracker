package com.aditya.houseledger.data

import androidx.room.Room
import androidx.room.RoomDatabase
import java.io.File

actual class DatabaseFactory(private val baseDir: File) {
    actual fun builder(fileName: String): RoomDatabase.Builder<HouseLedgerDatabase> {
        baseDir.mkdirs()
        return Room.databaseBuilder<HouseLedgerDatabase>(pathOf(fileName))
    }

    actual fun pathOf(fileName: String): String = File(baseDir, fileName).absolutePath
}
