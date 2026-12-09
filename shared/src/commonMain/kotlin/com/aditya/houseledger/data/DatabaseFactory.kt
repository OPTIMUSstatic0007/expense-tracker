package com.aditya.houseledger.data

import androidx.room.RoomDatabase

expect class DatabaseFactory {
    fun builder(fileName: String): RoomDatabase.Builder<HouseLedgerDatabase>
    fun pathOf(fileName: String): String
}
