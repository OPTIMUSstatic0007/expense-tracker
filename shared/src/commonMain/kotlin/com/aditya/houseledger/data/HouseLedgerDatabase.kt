package com.aditya.houseledger.data

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.aditya.houseledger.data.dao.*
import com.aditya.houseledger.data.entities.*
import kotlinx.coroutines.Dispatchers

@Database(
    entities = [
        EntryEntity::class, WalletEntity::class, CategoryEntity::class, TagEntity::class,
        EntryTagEntity::class, BudgetEntity::class, RecurringRuleEntity::class,
        HouseholdEntity::class, MemberEntity::class, EntryHistoryEntity::class,
        SyncStateEntity::class, SyncFailureEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
@ConstructedBy(HouseLedgerDatabaseConstructor::class)
@TypeConverters(Converters::class)
abstract class HouseLedgerDatabase : RoomDatabase() {
    abstract fun entryDao(): EntryDao
    abstract fun walletDao(): WalletDao
    abstract fun categoryDao(): CategoryDao
    abstract fun tagDao(): TagDao
    abstract fun entryTagDao(): EntryTagDao
    abstract fun budgetDao(): BudgetDao
    abstract fun recurringRuleDao(): RecurringRuleDao
    abstract fun householdDao(): HouseholdDao
    abstract fun memberDao(): MemberDao
    abstract fun entryHistoryDao(): EntryHistoryDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun syncFailureDao(): SyncFailureDao
    abstract fun ledgerDao(): LedgerDao
    abstract fun householdMoveDao(): HouseholdMoveDao

    companion object {
        const val VERSION = 1

        /** One entry per schema bump, contiguous. Destructive fallback is deliberately never used. */
        val ALL_MIGRATIONS: List<Migration> = emptyList()
    }
}

// Room generates the actual implementations.
@Suppress("KotlinNoActualForExpect", "EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
expect object HouseLedgerDatabaseConstructor : RoomDatabaseConstructor<HouseLedgerDatabase> {
    override fun initialize(): HouseLedgerDatabase
}

fun RoomDatabase.Builder<HouseLedgerDatabase>.configured(): HouseLedgerDatabase =
    setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .addMigrations(*HouseLedgerDatabase.ALL_MIGRATIONS.toTypedArray())
        .build()
