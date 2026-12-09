package com.aditya.houseledger.backup.snapshot

import com.aditya.houseledger.data.entities.*
import kotlinx.serialization.Serializable

/**
 * Everything the owner's ledger consists of, as plain data. Includes deleted rows (tombstones).
 * Excludes `entry_history`, `sync_state` and `sync_failures`: those are device-local.
 */
@Serializable
data class BackupSnapshot(
    val manifest: BackupManifest,
    val household: List<HouseholdEntity>,
    val members: List<MemberEntity>,
    val wallets: List<WalletEntity>,
    val categories: List<CategoryEntity>,
    val tags: List<TagEntity>,
    val entryTags: List<EntryTagEntity>,
    val entries: List<EntryEntity>,
    val budgets: List<BudgetEntity>,
    val recurringRules: List<RecurringRuleEntity>,
)

/**
 * [sha256] maps each part file name to the hex SHA-256 of its bytes. It is filled in when a file is written and
 * verified when it is read; a decoded snapshot carries an empty map (the check has already been done).
 */
@Serializable
data class BackupManifest(
    val formatVersion: Int = 1,
    val schemaVersion: Int,
    val appVersion: String,
    val householdId: String,
    val createdAt: Long,
    val counts: Map<String, Int>,
    val sha256: Map<String, String> = emptyMap(),
)
