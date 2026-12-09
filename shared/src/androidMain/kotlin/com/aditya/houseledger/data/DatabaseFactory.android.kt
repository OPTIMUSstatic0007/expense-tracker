package com.aditya.houseledger.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase

actual class DatabaseFactory(private val context: Context) {
    actual fun builder(fileName: String): RoomDatabase.Builder<HouseLedgerDatabase> =
        Room.databaseBuilder<HouseLedgerDatabase>(context, pathOf(fileName))

    actual fun pathOf(fileName: String): String = context.getDatabasePath(fileName).absolutePath
}
