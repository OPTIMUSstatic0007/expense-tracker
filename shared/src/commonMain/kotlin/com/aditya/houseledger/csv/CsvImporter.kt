@file:OptIn(ExperimentalTime::class)

package com.aditya.houseledger.csv

import com.aditya.houseledger.manage.TagNames
import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.backup.points.RestorePoints
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.CurrentUser
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.TagEntity
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.legacy.CategoryMatcher
import com.aditya.houseledger.legacy.DEFAULT_NEW_CATEGORY_EMOJI
import com.aditya.houseledger.legacy.WalletOutcome
import com.aditya.houseledger.legacy.WalletResolver
import com.aditya.houseledger.money.parseRupeesToPaise
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlin.time.ExperimentalTime

/** [rowsRejected] holds the 1-based line of every row that could not be imported. */
data class CsvImportReport(
    val imported: Int,
    val duplicatesSkipped: Int,
    val unmatchedPaymentTexts: Map<String, Int>,
    val rowsRejected: List<Int>,
)

class UnrecognisedCsvFormat : IllegalArgumentException("This file is not a HouseLedger or old-app CSV export")

private val OLD_HEADER = listOf("Date", "Entry Type", "Category", "Expense Type", "Paid To", "Notes", "Debit", "Credit", "Balance")
private val TIME = Regex("""(\d{1,2}):(\d{2})""")

/**
 * Imports the HouseLedger CSV format (deduped by Id) and the old app's CSV export (deduped by date, amount,
 * category and payee). A restore point is taken first; all writes then happen in one transaction. Bad rows are
 * reported, not fatal.
 */
class CsvImporter(
    private val db: HouseLedgerDatabase,
    private val entries: EntryRepository,
    private val bootstrap: HouseholdBootstrap,
    private val points: RestorePoints,
    private val householdId: String,
    private val zone: TimeZone,
    private val clock: Clock,
    private val ids: IdGenerator,
    private val user: CurrentUser,
) {
    private val wallets = WalletResolver(db, bootstrap)

    suspend fun import(text: String): CsvImportReport {
        val records = CsvCodec.readRecords(text)
        val first = records.firstOrNull { it.fields.any(String::isNotBlank) }
        val oldHeaderAt = records.indexOfFirst { r -> r.fields.map { it.trim() }.take(OLD_HEADER.size) == OLD_HEADER }
        val newFormat = first != null && first.fields.map { it.trim() }.dropLastWhile { it.isEmpty() } == EXPORT_COLUMNS // Excel re-save may pad blanks
        if (!newFormat && oldHeaderAt < 0) throw UnrecognisedCsvFormat()

        points.create(PointKind.BEFORE_ACTION, "before import") // outside the transaction: VACUUM INTO cannot run in one
        return db.writeTx {
            if (newFormat) importNew(records.drop(records.indexOf(first) + 1))
            else importOld(records.drop(oldHeaderAt + 1))
        }
    }

    // ---- new format -------------------------------------------------------------------------------------------

    private suspend fun importNew(rows: List<CsvRecord>): CsvImportReport {
        val seen = db.entryDao().getAll().filter { it.sync.deletedAt == null }.mapTo(HashSet()) { it.id }
        val walletByName = db.walletDao().getAll().filter { it.sync.deletedAt == null }
            .associateBy { it.name.trim().lowercase() }
        val matcher = categoryMatcher()
        val tagByName = HashMap<String, String>().apply {
            db.tagDao().getAll().filter { it.sync.deletedAt == null }.forEach { putIfAbsent(TagNames.normalise(it.name) ?: it.name.lowercase(), it.id) }
        }
        var imported = 0
        var duplicates = 0
        val rejected = ArrayList<Int>()
        for (row in rows) {
            val f = row.fields
            if (f.all(String::isBlank)) continue
            try {
                val id = f.col(11).trim()
                if (id.isNotEmpty() && !seen.add(id)) { duplicates++; continue }
                val kind = EntryKind.entries.firstOrNull { it.name == f.col(2).trim() } ?: throw InvalidEntry("kind")
                val amount = parseSigned(f.col(3)) ?: throw InvalidEntry("amount")
                val wallet = walletByName[csvTextIn(f.col(4)).trim().lowercase()] ?: throw InvalidEntry("wallet")
                val toWallet = csvTextIn(f.col(5)).trim().takeIf { it.isNotEmpty() }
                    ?.let { walletByName[it.lowercase()] ?: throw InvalidEntry("to wallet") }
                val categoryName = csvTextIn(f.col(6)).trim()
                val category = when {
                    categoryName.isNotEmpty() -> matcher.find(categoryName)
                        ?: createCategory(categoryName, if (kind == EntryKind.INCOME) CategoryKind.INCOME else CategoryKind.EXPENSE, matcher)
                    else -> null
                }
                val tagIds = csvTextIn(f.col(9)).split(' ').mapNotNull { TagNames.normalise(it) }.distinct().map { name ->
                    tagByName.getOrPut(name) { createTag(name) }
                }
                entries.add(
                    EntryDraft(
                        kind = kind, amountPaise = amount, walletId = wallet.id, toWalletId = toWallet?.id,
                        categoryId = category?.id, payee = csvTextIn(f.col(7)), note = csvTextIn(f.col(8)),
                        occurredAt = occurredAt(f.col(0).trim(), f.col(1).trim()), tagIds = tagIds,
                        id = id.ifEmpty { null },
                    ),
                )
                imported++
            } catch (e: Exception) {
                if (e is IllegalArgumentException) rejected += row.line else throw e
            }
        }
        return CsvImportReport(imported, duplicates, emptyMap(), rejected)
    }

    private fun occurredAt(date: String, time: String): Long {
        val (h, m) = if (time.isEmpty()) 12 to 0 else {
            val t = TIME.matchEntire(time) ?: throw InvalidEntry("time")
            t.groupValues[1].toInt() to t.groupValues[2].toInt()
        }
        if (h > 23 || m > 59) throw InvalidEntry("time")
        return LocalDate.parse(date).atTime(h, m).toInstant(zone).toEpochMilliseconds()
    }

    private fun parseSigned(text: String): Long? {
        val t = text.trim()
        val negative = t.startsWith("-")
        return parseRupeesToPaise(t.removePrefix("-"))?.let { if (negative) -it else it }
    }

    // ---- old app format ---------------------------------------------------------------------------------------

    private suspend fun importOld(rows: List<CsvRecord>): CsvImportReport {
        val matcher = categoryMatcher()
        val categoryNames = db.categoryDao().getAll().associate { it.id to it.name.trim().lowercase() }
        val existing = db.entryDao().getAll().filter { it.sync.deletedAt == null }.mapTo(HashSet()) {
            DupKey(it.occurredDate, it.amountPaise, categoryNames[it.categoryId].orEmpty(), it.payee.trim().lowercase())
        }
        var imported = 0
        var duplicates = 0
        val rejected = ArrayList<Int>()
        val unmatched = LinkedHashMap<String, Int>()
        for (row in rows) {
            val f = row.fields
            if (f.all(String::isBlank)) continue
            val date = f.col(0).trim()
            // Footer lines (totals etc.) have no date and no entry type: not data, not an error.
            if (!DATE.matches(date) && f.col(1).isBlank()) continue
            try {
                val kind = when (f.col(1).trim().lowercase()) {
                    "debit" -> EntryKind.EXPENSE
                    "credit" -> EntryKind.INCOME
                    else -> throw InvalidEntry("entry type")
                }
                val amount = parseRupeesToPaise(f.col(if (kind == EntryKind.EXPENSE) 6 else 7)) ?: throw InvalidEntry("amount")
                val occurredAt = LocalDate.parse(date).atTime(12, 0).toInstant(zone).toEpochMilliseconds()
                val categoryName = f.col(2).trim()
                if (categoryName.isEmpty()) throw InvalidEntry("category")
                val payee = f.col(4).trim()
                // Compared with what existed before this import only, so two identical rows in one file both import.
                if (DupKey(date, amount, categoryName.lowercase(), payee.lowercase()) in existing) { duplicates++; continue }
                val category = matcher.find(categoryName)
                    ?: createCategory(categoryName, if (kind == EntryKind.INCOME) CategoryKind.INCOME else CategoryKind.EXPENSE, matcher)
                val paymentText = f.col(3).trim()
                val wallet = wallets.resolve(paymentText, kind)
                entries.add(
                    EntryDraft(
                        kind = kind, amountPaise = amount, walletId = wallet.walletId, categoryId = category.id,
                        payee = payee, note = f.col(5).trim(), occurredAt = occurredAt,
                        legacyPaymentText = paymentText.ifEmpty { null },
                    ),
                )
                if (wallet.outcome == WalletOutcome.OTHER && paymentText.isNotEmpty()) unmatched.merge(paymentText, 1, Int::plus)
                imported++
            } catch (e: Exception) {
                if (e is IllegalArgumentException) rejected += row.line else throw e
            }
        }
        return CsvImportReport(imported, duplicates, unmatched, rejected)
    }

    // ---- shared helpers ---------------------------------------------------------------------------------------

    private data class DupKey(val date: String, val paise: Long, val category: String, val payee: String)

    private suspend fun categoryMatcher() =
        CategoryMatcher(db.categoryDao().getAll().filter { it.sync.deletedAt == null })

    private suspend fun createCategory(name: String, kind: CategoryKind, matcher: CategoryMatcher): CategoryEntity {
        val category = CategoryEntity(
            id = ids.newId(), householdId = householdId, name = name, emoji = DEFAULT_NEW_CATEGORY_EMOJI, kind = kind,
            sortOrder = (db.categoryDao().getAll().maxOfOrNull { it.sortOrder } ?: -1) + 1, archived = false,
            sync = SyncMeta(editedAt = clock.nowMs(), editedBy = user.uid, dirty = true),
        )
        db.categoryDao().insert(category)
        matcher.add(category)
        return category
    }

    private suspend fun createTag(name: String): String {
        val tag = TagEntity(ids.newId(), householdId, name, SyncMeta(editedAt = clock.nowMs(), editedBy = user.uid, dirty = true))
        db.tagDao().insert(tag)
        return tag.id
    }

    private fun List<String>.col(i: Int) = getOrElse(i) { "" }

    private companion object {
        val DATE = Regex("""\d{4}-\d{2}-\d{2}""")
    }
}
