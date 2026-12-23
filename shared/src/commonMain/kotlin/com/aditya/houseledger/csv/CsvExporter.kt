@file:OptIn(ExperimentalTime::class)

package com.aditya.houseledger.csv

import com.aditya.houseledger.manage.TagNames
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.entities.EntryEntity
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

internal val EXPORT_COLUMNS = listOf(
    "Date", "Time", "Kind", "Amount", "Wallet", "To wallet", "Category", "Payee", "Note", "Tags", "Added by", "Id",
)

/** Rupees with exactly two decimals, e.g. 84500 -> "845.00", -5000 -> "-50.00". Long arithmetic only. */
internal fun paiseToPlainRupees(paise: Long): String {
    val digits = paise.toString().removePrefix("-").padStart(3, '0')
    return (if (paise < 0) "-" else "") + digits.dropLast(2) + "." + digits.takeLast(2)
}

private const val FORMULA_TRIGGERS = "=+-@\t\r"

/**
 * Spreadsheet formula-injection guard for free-text columns: a value Excel/Sheets would read as a formula gets a
 * leading `'`. A value that already starts with `'`s followed by a trigger is escaped too, so [csvTextIn] (which
 * strips exactly one such `'`) always restores the original. Never applied to Amount/Date/Time/Kind/Id.
 */
internal fun csvTextOut(value: String): String = if (startsLikeFormula(value)) "'$value" else value

/** Inverse of [csvTextOut]: strips one leading `'` only when what follows the run of quotes is a formula start. */
internal fun csvTextIn(value: String): String =
    if (value.startsWith("'") && startsLikeFormula(value)) value.substring(1) else value

/** True if, after any leading `'` characters, the text starts with a formula trigger. */
private fun startsLikeFormula(value: String): Boolean = value.trimStart('\'').firstOrNull()?.let { it in FORMULA_TRIGGERS } == true

/** Writes the ledger (live entries only) in the HouseLedger CSV format that [CsvImporter] reads back. */
class CsvExporter(
    private val db: HouseLedgerDatabase,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    suspend fun export(fromDate: String?, toDate: String?): String {
        val wallets = db.walletDao().getAll().associate { it.id to it.name }
        val categories = db.categoryDao().getAll().associate { it.id to it.name }
        val tagNames = db.tagDao().getAll().associate { it.id to (TagNames.normalise(it.name) ?: it.name) }
        val tagsByEntry = db.entryTagDao().getAll().groupBy({ it.entryId }, { it.tagId })
        val members = db.memberDao().getAll().associate { it.uid to it.displayName }

        fun row(e: EntryEntity) = listOf(
            e.occurredDate,
            Instant.fromEpochMilliseconds(e.occurredAt).toLocalDateTime(zone).let {
                it.hour.toString().padStart(2, '0') + ":" + it.minute.toString().padStart(2, '0')
            },
            e.kind.name,
            paiseToPlainRupees(e.amountPaise),
            csvTextOut(wallets[e.walletId].orEmpty()),
            csvTextOut(e.toWalletId?.let { wallets[it] }.orEmpty()),
            csvTextOut(e.categoryId?.let { categories[it] }.orEmpty()),
            csvTextOut(e.payee),
            csvTextOut(e.note),
            csvTextOut(tagsByEntry[e.id].orEmpty().mapNotNull { tagNames[it] }.sorted().joinToString(" ") { "#$it" }),
            csvTextOut(members[e.createdBy] ?: e.createdBy),
            e.id,
        )
        return CsvCodec.write(listOf(EXPORT_COLUMNS) + db.entryDao().getAliveBetween(fromDate, toDate).map(::row))
    }
}
