package com.aditya.houseledger.household

import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.data.entities.BudgetEntity
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.data.entities.TagEntity
import com.aditya.houseledger.data.entities.WalletEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HouseholdMergeTest {
    private val now = 1_000_000L
    private var n = 0
    private val to = MergeTarget("H", "b", now, "2026-12-10") { "new${++n}" }

    private fun meta(at: Long = 10, deleted: Long? = null) = SyncMeta(at, "x", deletedAt = deleted)
    private fun wallet(id: String, name: String, kind: WalletKind = WalletKind.CASH, opening: Long = 0, deleted: Long? = null) =
        WalletEntity(id, "old", name, kind, opening, 0, false, meta(deleted = deleted))
    private fun category(id: String, name: String, kind: CategoryKind = CategoryKind.EXPENSE) = CategoryEntity(id, "old", name, "x", kind, 0, false, meta())
    private fun entry(id: String, wallet: String, category: String? = "c", toWallet: String? = null, at: Long = 10, deleted: Long? = null) = EntryEntity(
        id, "old", if (toWallet == null) EntryKind.EXPENSE else EntryKind.TRANSFER, 100, wallet, toWallet, category, occurredAt = 500, occurredDate = "2026-11-02",
        createdBy = "b", createdAt = 1, recurringRuleId = null, legacyPaymentText = null, sync = meta(at, deleted),
    )

    @Test
    fun matchesByNameAndKindAndAddsTheRest() {
        val plan = HouseholdMerge.plan(
            HouseholdData(
                entries = listOf(entry("e1", "w1", "c1"), entry("e2", "w2", "c2"), entry("gone", "w1", "c1", deleted = 5)),
                tagsOf = mapOf("e1" to listOf("t1", "t2")),
                wallets = listOf(wallet("w1", "cash "), wallet("w2", "Cash", WalletKind.BANK)),
                categories = listOf(category("c1", "groceries"), category("c2", "Groceries", CategoryKind.INCOME)),
                tags = listOf(TagEntity("t1", "old", "trip", meta()), TagEntity("t2", "old", "pets", meta())),
            ),
            HouseholdData(wallets = listOf(wallet("W", "Cash")), categories = listOf(category("C", "Groceries")), tags = listOf(TagEntity("T", "H", "Trip", meta()))),
            to,
        )
        assertEquals(listOf("w2"), plan.wallets.map { it.id })
        assertEquals(listOf("c2"), plan.categories.map { it.id })
        assertEquals(listOf("t2"), plan.tags.map { it.id })
        assertEquals(listOf(Triple("e1", "W", "C"), Triple("e2", "w2", "c2")), plan.entries.map { Triple(it.id, it.walletId, it.categoryId!!) })
        assertEquals(listOf("T", "t2"), plan.tagsOf["e1"])
        assertTrue((plan.wallets.map { it.sync } + plan.categories.map { it.sync } + plan.entries.map { it.sync }).all { it.dirty && it.editedBy == "b" && it.editedAt >= now })
        assertTrue(plan.entries.all { it.householdId == "H" })
    }

    @Test
    fun aTransferBetweenTwoWalletsNeverEndsInOne() {
        val plan = HouseholdMerge.plan(
            HouseholdData(entries = listOf(entry("e", "a", null, "b")), wallets = listOf(wallet("a", "Cash"), wallet("b", "CASH"))),
            HouseholdData(wallets = listOf(wallet("W", "Cash"))), to,
        )
        val e = plan.entries.single()
        assertEquals("W", e.walletId)
        assertEquals("b", e.toWalletId)
        assertEquals(listOf("b"), plan.wallets.map { it.id })
    }

    @Test
    fun theStartingBalanceOfAMatchedWalletBecomesAnEntry() {
        val plan = HouseholdMerge.plan(
            HouseholdData(entries = listOf(entry("e", "a")), wallets = listOf(wallet("a", "Cash", opening = 700), wallet("b", "HDFC", WalletKind.BANK, opening = 900)), categories = listOf(category("c", "Pets"))),
            HouseholdData(wallets = listOf(wallet("W", "Cash", opening = 50))), to,
        )
        val opening = plan.entries.single { it.kind == EntryKind.ADJUSTMENT }
        assertEquals(700, opening.amountPaise)
        assertEquals("W", opening.walletId)
        assertEquals("2026-11-02", opening.occurredDate)
        // An added wallet simply keeps its own.
        assertEquals(900, plan.wallets.single().openingBalancePaise)
    }

    @Test
    fun comingBackBringsNothingTwice() {
        val home = HouseholdData(
            entries = listOf(entry("same", "a", at = 20), entry("deletedThere", "a", at = 30, deleted = 30), entry("older", "a", at = 5)),
            wallets = listOf(wallet("a", "Cash", opening = 700)), categories = listOf(category("c", "Pets")),
        )
        val mine = home.copy(entries = listOf(entry("same", "a", at = 20), entry("deletedThere", "a", at = 10), entry("older", "a", at = 40), entry("fresh", "a", at = 50)))
        val plan = HouseholdMerge.plan(mine, home, to)
        assertEquals(listOf("older", "fresh"), plan.entries.map { it.id })
        assertEquals(emptyList(), plan.wallets)
        assertEquals(emptyList(), plan.categories)
    }

    @Test
    fun aDeletedWalletThatEntriesStillUseComesAlongHidden() {
        val plan = HouseholdMerge.plan(HouseholdData(entries = listOf(entry("e", "a")), wallets = listOf(wallet("a", "Old card", deleted = 5), wallet("z", "Unused", deleted = 5))), HouseholdData(), to)
        val w = plan.wallets.single()
        assertEquals("a", w.id)
        assertTrue(w.archived && w.sync.deletedAt == null)
    }

    @Test
    fun theirBudgetForACategoryStands() {
        fun budget(category: String, limit: Long) = BudgetEntity("budget:$category", "old", category, limit, "2026-11", meta())
        val plan = HouseholdMerge.plan(
            HouseholdData(categories = listOf(category("c1", "Groceries"), category("c2", "Rent")), budgets = listOf(budget("c1", 100), budget("c2", 200))),
            HouseholdData(categories = listOf(category("C1", "Groceries"), category("C2", "Rent")), budgets = listOf(budget("C1", 999))), to,
        )
        assertEquals(listOf("budget:C2" to 200L), plan.budgets.map { it.id to it.monthlyLimitPaise })
        assertEquals("C2", plan.budgets.single().categoryId)
    }
}
