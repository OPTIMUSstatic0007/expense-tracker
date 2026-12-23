package com.aditya.houseledger.legacy

import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.backup.points.RestorePoints
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.CurrentUser
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.money.legacyRupeesToPaise
import com.aditya.houseledger.money.toOccurredDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val LEGACY_FIRST_IMPORT_KEY = "legacy.firstImportDone"

@Serializable
data class ImportReport(
    val created: Int,
    val updated: Int,
    val unchanged: Int,
    val tombstoned: Int,
    val rejected: Int,
    val clashes: List<String>,
    val unmatchedPaymentTexts: Map<String, Int>,
    val incomeDefaultedToBank: Int,
    val expenseDefaultedToCash: Int,
    val beforeImportPointId: String,
)

/**
 * Maps the old app's Firestore transactions into the new database (spec 9.2), first time and on every re-import
 * during the side-by-side period. A restore point is taken first; all writes then share one transaction.
 */
class LegacyImporter(
    private val db: HouseLedgerDatabase,
    private val entries: EntryRepository,
    private val bootstrap: HouseholdBootstrap,
    private val points: RestorePoints,
    private val householdId: String,
    private val ownerUid: String,
    private val zone: TimeZone,
    private val clock: Clock,
    private val ids: IdGenerator,
    private val user: CurrentUser,
) {
    private val wallets = WalletResolver(db, bootstrap)

    private class Counters {
        var created = 0; var updated = 0; var unchanged = 0; var tombstoned = 0; var rejected = 0
        var incomeToBank = 0; var expenseToCash = 0
        val clashes = ArrayList<String>()
        val unmatched = LinkedHashMap<String, Int>()
    }

    suspend fun import(legacy: List<LegacyTransaction>): ImportReport {
        val point = points.create(PointKind.BEFORE_ACTION, "before import") // outside the transaction: VACUUM INTO cannot run in one
        val c = Counters()
        db.writeTx {
            val firstImport = db.syncStateDao().getByKey(LEGACY_FIRST_IMPORT_KEY) == null
            val matcher = CategoryMatcher(db.categoryDao().getAll().filter { it.sync.deletedAt == null })
            for (row in legacy) {
                if (row.deleted && firstImport) continue
                val plan = map(row, matcher)
                if (plan == null) c.rejected++ else apply(row, plan, matcher, c)
            }
            db.syncStateDao().upsert(SyncStateEntity(LEGACY_FIRST_IMPORT_KEY, "true"))
        }
        return ImportReport(
            c.created, c.updated, c.unchanged, c.tombstoned, c.rejected, c.clashes, c.unmatched,
            c.incomeToBank, c.expenseToCash, point.id,
        )
    }

    /** Moves every entry whose legacy payment text is [text] and that still sits in the Other wallet to [walletId]. */
    suspend fun remapPaymentText(text: String, walletId: String): Int = db.writeTx {
        val other = db.walletDao().firstOfKind(WalletKind.OTHER) ?: return@writeTx 0
        val targets = db.entryDao().getAll().filter { it.legacyPaymentText == text && it.walletId == other.id }
        targets.forEach { entries.upsertAsLocalEdit(it.copy(walletId = walletId), HistoryReason.EDIT) }
        targets.size
    }

    /** A mapped row plus what must happen only if it is actually written (new category, report counters). */
    private class Plan(val entity: EntryEntity, val newCategoryName: String?, val outcome: WalletOutcome, val paymentText: String)

    private suspend fun apply(row: LegacyTransaction, plan: Plan, matcher: CategoryMatcher, c: Counters) {
        val mapped = plan.entity
        val local = db.entryDao().getById(row.id)
        val localNewer = local != null && local.sync.editedAt > row.updatedAt
        suspend fun write(counted: Boolean) {
            val withCategory = plan.newCategoryName
                ?.let { mapped.copy(categoryId = createCategory(it, mapped.kind, matcher).id) } ?: mapped
            entries.upsertAsLocalEdit(withCategory, HistoryReason.LEGACY_IMPORT, keepEditedAt = true)
            if (counted) count(plan, c)
        }
        when {
            row.deleted -> when {
                local == null -> { write(counted = false); c.tombstoned++ }
                local.sync.deletedAt != null -> c.unchanged++
                localNewer -> clash(mapped, c)
                else -> { entries.softDelete(row.id); c.tombstoned++ }
            }
            local == null -> { write(counted = true); c.created++ }
            sameContent(local, mapped) -> c.unchanged++
            localNewer -> clash(mapped, c)
            else -> { write(counted = true); c.updated++ }
        }
    }

    private fun count(plan: Plan, c: Counters) {
        when (plan.outcome) {
            WalletOutcome.DEFAULT_BANK -> c.incomeToBank++
            WalletOutcome.DEFAULT_CASH -> c.expenseToCash++
            WalletOutcome.OTHER -> if (plan.paymentText.isNotBlank()) c.unmatched.merge(plan.paymentText, 1, Int::plus)
            WalletOutcome.MATCHED -> Unit
        }
    }

    /** Keeps the local row; records and reports each distinct legacy version once. */
    private suspend fun clash(mapped: EntryEntity, c: Counters) {
        val seen = entries.latestHistorySnapshot(mapped.id, HistoryReason.IMPORT_CLASH)
        if (seen != null && sameContent(seen, mapped)) return
        entries.recordHistory(mapped.id, HistoryReason.IMPORT_CLASH, mapped)
        c.clashes += mapped.id
    }

    /** Same mapped fields; sync bookkeeping is ignored. */
    private fun sameContent(a: EntryEntity, b: EntryEntity) = a.kind == b.kind && a.amountPaise == b.amountPaise &&
        a.walletId == b.walletId && a.categoryId == b.categoryId && a.payee == b.payee && a.note == b.note &&
        a.occurredAt == b.occurredAt && a.occurredDate == b.occurredDate &&
        a.legacyPaymentText == b.legacyPaymentText && a.sync.deletedAt == b.sync.deletedAt

    /** The plan for [row], or null when it cannot be imported. No writes except a missing Other wallet. */
    private suspend fun map(row: LegacyTransaction, matcher: CategoryMatcher): Plan? {
        val kind = when (row.type) {
            "Debit" -> EntryKind.EXPENSE
            "Credit" -> EntryKind.INCOME
            else -> return null
        }
        if (!row.amount.isFinite()) return null
        val paise = legacyRupeesToPaise(row.amount)
        if (paise <= 0) return null

        val (notes, payee, paymentText) = parseNote(row.note)
        val category = matcher.find(row.category)
        var wallet = wallets.resolve(paymentText, kind)
        if (wallet.outcome != WalletOutcome.MATCHED) {
            // The user moved this entry out of Other or a default wallet: respect that. "Moved" means it is not where
            // an import would have put it as it was, so an untouched default still follows a kind change in the old app.
            val local = db.entryDao().getById(row.id)
            if (local != null && local.legacyPaymentText == paymentText.ifBlank { null } &&
                local.walletId != wallets.resolve(paymentText, local.kind).walletId
            ) {
                wallet = ResolvedWallet(local.walletId, WalletOutcome.MATCHED)
            }
        }
        val entity = EntryEntity(
            id = row.id, householdId = householdId, kind = kind, amountPaise = paise, walletId = wallet.walletId,
            toWalletId = null, categoryId = category?.id, payee = payee, note = notes, occurredAt = row.createdAt,
            occurredDate = toOccurredDate(row.createdAt, zone), createdBy = ownerUid, createdAt = row.createdAt,
            recurringRuleId = null, legacyPaymentText = paymentText.ifBlank { null },
            sync = SyncMeta(
                editedAt = row.updatedAt, editedBy = ownerUid, deletedAt = if (row.deleted) row.updatedAt else null, dirty = true,
            ),
        )
        return Plan(entity, row.category.takeIf { category == null }, wallet.outcome, paymentText)
    }

    private data class ParsedNote(val note: String, val payee: String, val paymentText: String)

    private fun parseNote(raw: String): ParsedNote {
        val obj = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: return ParsedNote(raw, "", "")
        fun text(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        return ParsedNote(text("notes"), text("paidTo"), text("expenseType"))
    }

    private suspend fun createCategory(name: String, kind: EntryKind, matcher: CategoryMatcher): CategoryEntity {
        val category = CategoryEntity(
            id = ids.newId(), householdId = householdId, name = name.trim(), emoji = DEFAULT_NEW_CATEGORY_EMOJI,
            kind = if (kind == EntryKind.INCOME) CategoryKind.INCOME else CategoryKind.EXPENSE,
            sortOrder = (db.categoryDao().getAll().maxOfOrNull { it.sortOrder } ?: -1) + 1, archived = false,
            sync = SyncMeta(editedAt = clock.nowMs(), editedBy = user.uid, dirty = true),
        )
        db.categoryDao().insert(category)
        matcher.add(category)
        return category
    }
}
