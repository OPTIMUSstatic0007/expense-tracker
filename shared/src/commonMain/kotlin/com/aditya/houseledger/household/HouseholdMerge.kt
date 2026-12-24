package com.aditya.houseledger.household

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.BudgetEntity
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.data.entities.RecurringRuleEntity
import com.aditya.houseledger.data.entities.TagEntity
import com.aditya.houseledger.data.entities.WalletEntity

/** Everything a household holds. [tagsOf] gives the tag ids of an entry. */
data class HouseholdData(
    val entries: List<EntryEntity> = emptyList(),
    val tagsOf: Map<String, List<String>> = emptyMap(),
    val wallets: List<WalletEntity> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val tags: List<TagEntity> = emptyList(),
    val budgets: List<BudgetEntity> = emptyList(),
    val rules: List<RecurringRuleEntity> = emptyList(),
)

/** Where merged rows go and who brings them. [newId] names the starting-balance entries. */
class MergeTarget(val householdId: String, val uid: String, val now: Long, val today: String, val newId: () -> String)

/**
 * Works out what to add to a household so that it also holds everything in another one. Pure: nothing is written here.
 *
 * Wallets, categories and tags are the same when their id is the same, or else their name and kind; the others are added.
 * Rows keep their ids, so someone who leaves and comes back doesn't bring their entries twice.
 */
object HouseholdMerge {
    fun plan(mine: HouseholdData, theirs: HouseholdData, to: MergeTarget): HouseholdData {
        val live = mine.entries.filter { it.sync.deletedAt == null }
        val rules = mine.rules.filter { it.sync.deletedAt == null }
        val budgets = mine.budgets.filter { it.sync.deletedAt == null }
        fun meta(old: SyncMeta, other: SyncMeta?) = SyncMeta(
            editedAt = maxOf(to.now, old.editedAt + 1, (other?.editedAt ?: 0L) + 1), editedBy = to.uid, dirty = true,
        )

        // Wallets. Each of theirs stands for one of mine at most, or a transfer between two of mine would go nowhere.
        val usedWallets = buildSet {
            live.forEach { add(it.walletId); it.toWalletId?.let(::add) }
            rules.forEach { add(it.walletId); it.toWalletId?.let(::add) }
        }
        val myWallets = mine.wallets.filter { it.sync.deletedAt == null || it.id in usedWallets }.sortedBy { it.sortOrder }
        val free = theirs.wallets.filter { it.sync.deletedAt == null }.sortedWith(compareBy({ it.archived }, { it.sortOrder })).toMutableList()
        val walletTo = mutableMapOf<String, WalletEntity>()
        myWallets.forEach { w -> free.firstOrNull { it.id == w.id }?.let { walletTo[w.id] = it; free.remove(it) } }
        myWallets.filter { it.id !in walletTo }.forEach { w ->
            free.firstOrNull { it.kind == w.kind && it.name.sameAs(w.name) }?.let { walletTo[w.id] = it; free.remove(it) }
        }
        var order = theirs.wallets.maxOfOrNull { it.sortOrder } ?: -1
        val newWallets = myWallets.filter { it.id !in walletTo }.map { w ->
            w.copy(
                householdId = to.householdId, sortOrder = ++order, archived = w.archived || w.sync.deletedAt != null,
                sync = meta(w.sync, theirs.wallets.firstOrNull { it.id == w.id }?.sync),
            )
        }
        fun wallet(id: String) = walletTo[id]?.id ?: id

        // Categories.
        val usedCategories = buildSet {
            live.forEach { it.categoryId?.let(::add) }
            rules.forEach { it.categoryId?.let(::add) }
        }
        val theirCategories = theirs.categories.filter { it.sync.deletedAt == null }
        val myCategories = mine.categories.filter { it.sync.deletedAt == null || it.id in usedCategories }.sortedBy { it.sortOrder }
        val categoryTo = myCategories.mapNotNull { c ->
            (theirCategories.firstOrNull { it.id == c.id } ?: theirCategories.firstOrNull { it.kind == c.kind && it.name.sameAs(c.name) })
                ?.let { c.id to it.id }
        }.toMap()
        order = theirs.categories.maxOfOrNull { it.sortOrder } ?: -1
        val newCategories = myCategories.filter { it.id !in categoryTo }.map { c ->
            c.copy(
                householdId = to.householdId, sortOrder = ++order, archived = c.archived || c.sync.deletedAt != null,
                sync = meta(c.sync, theirs.categories.firstOrNull { it.id == c.id }?.sync),
            )
        }
        fun category(id: String) = categoryTo[id] ?: id

        // Tags.
        val theirTags = theirs.tags.filter { it.sync.deletedAt == null }
        val myTags = mine.tags.filter { it.sync.deletedAt == null }
        val tagTo = myTags.mapNotNull { t ->
            (theirTags.firstOrNull { it.id == t.id } ?: theirTags.firstOrNull { it.name.sameAs(t.name) })?.let { t.id to it.id }
        }.toMap()
        val newTags = myTags.filter { it.id !in tagTo }
            .map { t -> t.copy(householdId = to.householdId, sync = meta(t.sync, theirs.tags.firstOrNull { it.id == t.id }?.sync)) }
        val liveTagIds = myTags.map { it.id }.toSet()

        // Entries. One that is there already, in a version at least as new (deleted or not), stays as it is there.
        val theirEntries = theirs.entries.associateBy { it.id }
        val entries = live.filter { e -> theirEntries[e.id].let { it == null || it.sync.editedAt < e.sync.editedAt } }.map { e ->
            e.copy(
                householdId = to.householdId, walletId = wallet(e.walletId), toWalletId = e.toWalletId?.let(::wallet),
                categoryId = e.categoryId?.let(::category), sync = meta(e.sync, theirEntries[e.id]?.sync),
            )
        }
        // The money that was in my wallet before its first entry would be lost with the wallet: it becomes an entry.
        val opening = myWallets.filter { w -> w.sync.deletedAt == null && w.openingBalancePaise != 0L && walletTo[w.id].let { it != null && it.id != w.id } }.map { w ->
            val first = live.filter { it.walletId == w.id || it.toWalletId == w.id }.minByOrNull { it.occurredAt }
            EntryEntity(
                id = to.newId(), householdId = to.householdId, kind = EntryKind.ADJUSTMENT, amountPaise = w.openingBalancePaise,
                walletId = wallet(w.id), toWalletId = null, categoryId = null, note = "Starting balance of ${w.name}",
                occurredAt = first?.occurredAt ?: to.now, occurredDate = first?.occurredDate ?: to.today,
                createdBy = to.uid, createdAt = to.now, recurringRuleId = null, legacyPaymentText = null,
                sync = SyncMeta(to.now, to.uid, dirty = true),
            )
        }

        val theirRules = theirs.rules.associateBy { it.id }
        val newRules = rules.filter { r -> theirRules[r.id].let { it == null || it.sync.editedAt < r.sync.editedAt } }.map { r ->
            r.copy(
                householdId = to.householdId, walletId = wallet(r.walletId), toWalletId = r.toWalletId?.let(::wallet),
                categoryId = r.categoryId?.let(::category), sync = meta(r.sync, theirRules[r.id]?.sync),
            )
        }
        // Their limit for a category stands; mine is added only where they have none.
        val theirBudgets = theirs.budgets.associateBy { it.id }
        val newBudgets = budgets.map { b -> b.copy(id = "budget:${category(b.categoryId)}", householdId = to.householdId, categoryId = category(b.categoryId)) }
            .distinctBy { it.id }
            .filter { b -> theirBudgets[b.id].let { it == null || it.sync.deletedAt != null } }
            .map { b -> b.copy(sync = meta(b.sync, theirBudgets[b.id]?.sync)) }

        return HouseholdData(
            entries = entries + opening,
            tagsOf = entries.associate { e -> e.id to mine.tagsOf[e.id].orEmpty().filter { it in liveTagIds }.map { tagTo[it] ?: it }.distinct() },
            wallets = newWallets, categories = newCategories, tags = newTags, budgets = newBudgets, rules = newRules,
        )
    }

    private fun String.sameAs(other: String) = trim().equals(other.trim(), ignoreCase = true)
}
