package com.aditya.houseledger.budgets

import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.BudgetEntity
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.money.monthRange
import com.aditya.houseledger.session.AccountSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

data class BudgetProgress(
    val budgetId: String,
    val categoryId: String,
    val categoryName: String,
    val emoji: String,
    val limitPaise: Long,
    val spentPaise: Long,
) {
    /** Rounded down, so 100 means the limit is really reached. */
    val percent: Int get() = if (limitPaise <= 0) 0 else (spentPaise * 100 / limitPaise).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/** Monthly limits per category. Spending always comes from SQL over the month's expenses. */
class BudgetRepository(private val session: AccountSession) {
    private val db get() = session.db

    /**
     * Sets the limit for a category, or changes it. The id comes from the category, so two phones that set a budget for
     * the same category while offline end up with one budget, not two.
     */
    suspend fun set(categoryId: String, monthlyLimitPaise: Long, startMonth: String): String = db.writeTx {
        if (monthlyLimitPaise <= 0) throw InvalidEntry("Enter an amount, like 5000.")
        if (db.categoryDao().getById(categoryId)?.takeIf { it.sync.deletedAt == null } == null) throw InvalidEntry("Choose a category.")
        val household = db.householdDao().firstId() ?: error("No household yet")
        val id = "budget:$categoryId"
        val old = db.budgetDao().getById(id)
        val start = old?.takeIf { it.sync.deletedAt == null }?.startMonth ?: startMonth
        if (old == null || old.sync.deletedAt != null || old.monthlyLimitPaise != monthlyLimitPaise) {
            db.budgetDao().upsert(BudgetEntity(id, household, categoryId, monthlyLimitPaise, start, edited(old?.sync)))
        }
        id
    }

    /** A soft delete, so it syncs. Entries are not touched. */
    suspend fun remove(id: String) = db.writeTx {
        val old = db.budgetDao().getById(id)?.takeIf { it.sync.deletedAt == null } ?: return@writeTx
        db.budgetDao().upsert(old.copy(sync = edited(old.sync).copy(deletedAt = session.clock.nowMs())))
    }

    /** Never earlier than the version it replaces, or the change would lose to it when syncing. */
    private fun edited(old: SyncMeta?) =
        SyncMeta(maxOf(session.clock.nowMs(), (old?.editedAt ?: 0) + 1), session.user.uid, dirty = true)

    /** The budgets of [month] ("2026-12"), the fullest first. */
    suspend fun progress(month: String): List<BudgetProgress> {
        val budgets = db.budgetDao().getAll().filter { it.sync.deletedAt == null && it.startMonth <= month }
        if (budgets.isEmpty()) return emptyList()
        val categories = db.categoryDao().getAll().associateBy { it.id }
        val (from, to) = monthRange(month)
        val spent = session.ledger.categorySpend(from, to).associate { it.categoryId to it.totalPaise }
        return budgets.mapNotNull { b ->
            val category = categories[b.categoryId] ?: return@mapNotNull null
            BudgetProgress(b.id, b.categoryId, category.name, category.emoji, b.monthlyLimitPaise, spent[b.categoryId] ?: 0)
        }.sortedWith(compareByDescending<BudgetProgress> { it.percent }.thenBy { it.categoryName.lowercase() })
    }

    suspend fun topBudget(month: String): BudgetProgress? = progress(month).firstOrNull()

    /** Emits whenever a budget, a category or an entry changes; the value means nothing. */
    fun observeChanges(): Flow<Unit> =
        combine(db.budgetDao().observeAll(), db.categoryDao().observeAll(), session.ledger.observeChanges()) { _, _, _ -> }
}
