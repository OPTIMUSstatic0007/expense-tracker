package com.aditya.houseledger.testing

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.configured
import kotlinx.coroutines.Dispatchers
import java.io.File

/** In-memory database when [file] is null, otherwise a real file database (same driver and settings). */
fun testDb(file: File? = null): HouseLedgerDatabase =
    if (file == null) {
        Room.inMemoryDatabaseBuilder<HouseLedgerDatabase>()
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .addMigrations(*HouseLedgerDatabase.ALL_MIGRATIONS.toTypedArray())
            .build()
    } else {
        val factory = DatabaseFactory(file.absoluteFile.parentFile)
        factory.builder(file.name).configured()
    }
