package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Query

/**
 * The one place rows are really deleted: when the user moves to another household, the old one's rows leave this phone
 * (they stay in the cloud and in the restore point taken just before). Call only inside a write transaction.
 */
@Dao
interface HouseholdMoveDao {
    @Query("DELETE FROM entry_tags") suspend fun clearEntryTags()
    @Query("DELETE FROM entry_history") suspend fun clearHistory()
    @Query("DELETE FROM entries") suspend fun clearEntries()
    @Query("DELETE FROM recurring_rules") suspend fun clearRecurring()
    @Query("DELETE FROM budgets") suspend fun clearBudgets()
    @Query("DELETE FROM tags") suspend fun clearTags()
    @Query("DELETE FROM categories") suspend fun clearCategories()
    @Query("DELETE FROM wallets") suspend fun clearWallets()
    @Query("DELETE FROM members") suspend fun clearMembers()
    @Query("DELETE FROM households") suspend fun clearHouseholds()
    @Query("DELETE FROM sync_failures") suspend fun clearFailures()
}
