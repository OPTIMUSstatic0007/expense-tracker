package com.aditya.houseledger.backup.snapshot

import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.entries.writeTx

/**
 * Reads every backed-up table, tombstones included, inside ONE transaction (the shared `writeTx`, which DAO calls
 * join), so all parts come from the same point in time. Writers wait briefly.
 */
class SnapshotExporter(private val db: HouseLedgerDatabase) {
    suspend fun export(appVersion: String, clock: Clock): BackupSnapshot = db.writeTx {
        val household = db.householdDao().getAll()
        val members = db.memberDao().getAll()
        val wallets = db.walletDao().getAll()
        val categories = db.categoryDao().getAll()
        val tags = db.tagDao().getAll()
        val entryTags = db.entryTagDao().getAll()
        val entries = db.entryDao().getAll()
        val budgets = db.budgetDao().getAll()
        val rules = db.recurringRuleDao().getAll()
        val manifest = BackupManifest(
            schemaVersion = HouseLedgerDatabase.VERSION,
            appVersion = appVersion,
            householdId = household.minByOrNull { it.createdAt }?.id.orEmpty(),
            createdAt = clock.nowMs(),
            counts = linkedMapOf(
                "household" to household.size, "members" to members.size, "wallets" to wallets.size,
                "categories" to categories.size, "tags" to tags.size, "entry_tags" to entryTags.size,
                "entries" to entries.size, "budgets" to budgets.size, "recurring_rules" to rules.size,
            ),
        )
        BackupSnapshot(manifest, household, members, wallets, categories, tags, entryTags, entries, budgets, rules)
    }
}
