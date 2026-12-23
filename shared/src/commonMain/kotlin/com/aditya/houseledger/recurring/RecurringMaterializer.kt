package com.aditya.houseledger.recurring

import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.RecurringMode
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.data.entities.RecurringRuleEntity
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.platform.Notifier
import com.aditya.houseledger.session.AccountSession
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlin.time.ExperimentalTime

data class MaterializeReport(val added: Int, val asked: Int, val failed: Int = 0)

/**
 * Turns due rules into entries. The entry id is "<ruleId>:<period>", so running twice, late or on two phones gives one
 * entry per period, and a period whose entry exists in any state (deleted too) is never added again.
 *
 * What this writes must never beat something a person did on another phone that this one has not synced yet. So an
 * entry's edit time is the start of its due day, and moving a rule on adds a single millisecond to the rule's own.
 */
@OptIn(ExperimentalTime::class)
class RecurringMaterializer(
    private val session: AccountSession,
    private val notifier: Notifier,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    private val db get() = session.db
    private val rules get() = db.recurringRuleDao()

    /** One rule that can't be read never stops the others. */
    suspend fun run(today: LocalDate): MaterializeReport {
        var added = 0
        var asked = 0
        var failed = 0
        for (id in rules.getAll().filter { it.live() }.map { it.id }) {
            try {
                added += addDue(id, today)
                if (ask(id, today)) asked++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
            }
        }
        return MaterializeReport(added, asked, failed)
    }

    /** Adds the entry of a rule that asks first. False when that period is no longer the one waiting. */
    suspend fun confirm(ruleId: String, period: String): Boolean = settle(ruleId, period, add = true)

    /** Leaves the period out. False when it is no longer the one waiting. */
    suspend fun skip(ruleId: String, period: String): Boolean = settle(ruleId, period, add = false)

    private suspend fun settle(ruleId: String, period: String, add: Boolean): Boolean = db.writeTx {
        val rule = rules.getById(ruleId)?.takeIf { it.live() } ?: return@writeTx false
        val due = LocalDate.parse(rule.nextDueDate)
        if (RecurringSchedule.periodOf(rule, due) != period) return@writeTx false
        if (add) addEntry(rule, due)
        advance(rule, due)
        true
    }

    /** Adds every due period of an automatic rule; for one that asks, only passes periods that already have their entry. */
    private suspend fun addDue(id: String, today: LocalDate): Int = db.writeTx {
        var added = 0
        while (true) {
            val rule = rules.getById(id)?.takeIf { it.live() } ?: break
            val due = LocalDate.parse(rule.nextDueDate)
            if (due > today) break
            val exists = db.entryDao().getById(entryId(rule, due)) != null
            if (!exists && rule.mode == RecurringMode.ASK) break
            if (addEntry(rule, due)) added++
            advance(rule, due)
        }
        added
    }

    private suspend fun ask(id: String, today: LocalDate): Boolean {
        val rule = rules.getById(id)?.takeIf { it.live() && it.mode == RecurringMode.ASK } ?: return false
        val due = LocalDate.parse(rule.nextDueDate)
        if (due > today) return false
        val period = RecurringSchedule.periodOf(rule, due)
        val key = "recurring.asked.$id.$period"
        if (db.syncStateDao().getByKey(key) != null) return false
        notifier.recurringDue(rule, period)
        db.syncStateDao().upsert(SyncStateEntity(key, "1"))
        return true
    }

    private suspend fun addEntry(rule: RecurringRuleEntity, due: LocalDate): Boolean {
        val id = entryId(rule, due)
        if (db.entryDao().getById(id) != null) return false
        val dayStart = due.atStartOfDayIn(zone).toEpochMilliseconds()
        val me = session.user.uid
        session.entries.upsertAsLocalEdit(
            EntryEntity(
                id = id, householdId = rule.householdId, kind = rule.kind, amountPaise = rule.amountPaise, walletId = rule.walletId,
                toWalletId = rule.toWalletId, categoryId = rule.categoryId, payee = rule.payee, note = rule.note,
                occurredAt = due.atTime(12, 0).toInstant(zone).toEpochMilliseconds(), occurredDate = due.toString(),
                createdBy = me, createdAt = dayStart, recurringRuleId = rule.id, legacyPaymentText = null, sync = SyncMeta(dayStart, me),
            ),
            HistoryReason.EDIT, keepEditedAt = true,
        )
        return true
    }

    private suspend fun advance(rule: RecurringRuleEntity, due: LocalDate) = rules.upsert(
        rule.copy(
            nextDueDate = RecurringSchedule.next(rule, due).toString(),
            sync = rule.sync.copy(editedAt = rule.sync.editedAt + 1, dirty = true),
        ),
    )

    private fun entryId(rule: RecurringRuleEntity, due: LocalDate) = "${rule.id}:${RecurringSchedule.periodOf(rule, due)}"
    private fun RecurringRuleEntity.live() = active && sync.deletedAt == null
}
