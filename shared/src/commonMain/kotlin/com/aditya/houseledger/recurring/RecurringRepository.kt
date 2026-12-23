package com.aditya.houseledger.recurring

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.RecurringFrequency
import com.aditya.houseledger.data.RecurringMode
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.RecurringRuleEntity
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.session.AccountSession
import kotlinx.datetime.LocalDate

/** What the user fills in. [day] is 1..31 for monthly rules, 1 (Monday) to 7 for weekly ones; [amountPaise] 0 means not entered. */
data class RecurringDraft(
    val kind: EntryKind = EntryKind.EXPENSE,
    val amountPaise: Long = 0,
    val walletId: String = "",
    val toWalletId: String? = null,
    val categoryId: String? = null,
    val payee: String = "",
    val note: String = "",
    val frequency: RecurringFrequency = RecurringFrequency.MONTHLY,
    val day: Int = 1,
    val mode: RecurringMode = RecurringMode.AUTO,
)

/** Adds and changes recurring rules. Bad input throws [InvalidEntry] with a sentence for the user. */
class RecurringRepository(private val session: AccountSession) {
    private val db get() = session.db

    /** The first entry falls on the next due day, [today] included; nothing is ever added for the past. */
    suspend fun add(draft: RecurringDraft, today: LocalDate): String = db.writeTx {
        check(draft)
        val household = db.householdDao().firstId() ?: error("No household yet")
        val transfer = draft.kind == EntryKind.TRANSFER
        val rule = RecurringRuleEntity(
            session.ids.newId(), household, draft.kind, draft.amountPaise, draft.walletId, draft.toWalletId.takeIf { transfer },
            draft.categoryId.takeIf { !transfer }, draft.payee.trim(), draft.note.trim(), draft.frequency, draft.monthDay(), draft.weekDay(),
            draft.mode, nextDueDate = "", active = true, sync = SyncMeta(session.clock.nowMs(), session.user.uid, dirty = true),
        )
        db.recurringRuleDao().insert(rule.copy(nextDueDate = RecurringSchedule.firstFrom(rule, today).toString()))
        rule.id
    }

    /** A new day or frequency starts from [today]; otherwise a period still waiting stays due. */
    suspend fun update(id: String, draft: RecurringDraft, today: LocalDate) = change(id) { old ->
        check(draft)
        val transfer = draft.kind == EntryKind.TRANSFER
        val new = old.copy(
            kind = draft.kind, amountPaise = draft.amountPaise, walletId = draft.walletId, toWalletId = draft.toWalletId.takeIf { transfer },
            categoryId = draft.categoryId.takeIf { !transfer }, payee = draft.payee.trim(), note = draft.note.trim(),
            frequency = draft.frequency, dayOfMonth = draft.monthDay(), dayOfWeek = draft.weekDay(), mode = draft.mode,
        )
        val moved = new.frequency != old.frequency || new.dayOfMonth != old.dayOfMonth || new.dayOfWeek != old.dayOfWeek
        if (moved) new.copy(nextDueDate = RecurringSchedule.firstFrom(new, today).toString()) else new
    }

    suspend fun pause(id: String) = change(id) { it.copy(active = false) }

    /** Carries on from [today]; what fell due while paused is not added. */
    suspend fun resume(id: String, today: LocalDate) = change(id) {
        if (it.active) it else it.copy(active = true, nextDueDate = maxOf(it.nextDueDate, RecurringSchedule.firstFrom(it, today).toString()))
    }

    /** Stops the rule for good (a soft delete, so it syncs). Entries it already added stay. */
    suspend fun remove(id: String) = change(id) { it.copy(active = false, sync = it.sync.copy(deletedAt = session.clock.nowMs())) }

    private suspend fun change(id: String, edit: suspend (RecurringRuleEntity) -> RecurringRuleEntity) = db.writeTx {
        val old = db.recurringRuleDao().getById(id)?.takeIf { it.sync.deletedAt == null } ?: throw InvalidEntry("That recurring entry no longer exists.")
        val new = edit(old)
        if (new != old) {
            // Never earlier than the version it replaces, or the change would lose to it when syncing.
            val at = maxOf(session.clock.nowMs(), old.sync.editedAt + 1)
            db.recurringRuleDao().upsert(new.copy(sync = new.sync.copy(editedAt = at, editedBy = session.user.uid, dirty = true)))
        }
    }

    private suspend fun check(d: RecurringDraft) {
        if (d.kind == EntryKind.ADJUSTMENT) throw InvalidEntry("Choose expense, income or transfer.")
        if (d.amountPaise <= 0) throw InvalidEntry("Enter an amount, like 1500 or 1500.50.")
        if (db.walletDao().getById(d.walletId)?.sync?.deletedAt != null || d.walletId.isBlank()) throw InvalidEntry("Choose a wallet.")
        if (d.kind == EntryKind.TRANSFER) {
            if (d.toWalletId.isNullOrBlank() || d.toWalletId == d.walletId) throw InvalidEntry("Choose a different wallet to move the money to.")
        } else if (d.categoryId.isNullOrBlank()) throw InvalidEntry("Choose a category.")
        if (d.frequency == RecurringFrequency.MONTHLY && d.day !in 1..31) throw InvalidEntry("The day of the month is a number from 1 to 31.")
        if (d.frequency == RecurringFrequency.WEEKLY && d.day !in 1..7) throw InvalidEntry("Choose a day of the week.")
    }

    private fun RecurringDraft.monthDay() = day.takeIf { frequency == RecurringFrequency.MONTHLY }
    private fun RecurringDraft.weekDay() = day.takeIf { frequency == RecurringFrequency.WEEKLY }
}
