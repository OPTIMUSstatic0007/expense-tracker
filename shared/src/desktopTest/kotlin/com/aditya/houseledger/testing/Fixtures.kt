@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.aditya.houseledger.testing

import com.aditya.houseledger.core.CurrentUser
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.household.HouseholdBootstrap
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant

val fixtureUser = object : CurrentUser {
    override val uid = "u1"
    override val displayName = "Aditya"
}

class SeqIds(private val prefix: String = "id") : IdGenerator {
    private var n = 0
    override fun newId() = "$prefix${++n}"
}

/** Ids of the rows created by [seedLedger]; later tasks' tests reference these. */
data class Ids(
    val householdId: String,
    val cash: String,
    val bank: String,
    val upi: String,
    val card: String,
    val groceries: String,
    val electricity: String,
    val medical: String,
    val salary: String,
    val salaryEntry: String,
    val dmartExpense: String,
    val milkExpense: String,
    val electricityExpense: String,
    val transferEntry: String,
    val adjustmentEntry: String,
    val oldMedicalExpense: String,
    val futureGroceryExpense: String,
    val deletedEntry: String,
)

val fixtureZone: TimeZone = TimeZone.of("Asia/Kolkata")

fun noonIst(date: String): Long =
    LocalDate.parse(date).atTime(12, 0).toInstant(fixtureZone).toEpochMilliseconds()

/** Bootstraps a household through the real code, then writes the standard entries through [EntryRepository]. */
suspend fun seedLedger(db: HouseLedgerDatabase, clock: FixedClock = FixedClock(noonIst("2026-12-10"))): Ids {
    val ids = SeqIds()
    val householdId = HouseholdBootstrap(db, clock, ids).ensure(fixtureUser)
    val wallets = db.walletDao().observeAll().first().associateBy { it.name }
    val cats = db.categoryDao().observeAll().first().associateBy { it.name }
    val bank = wallets.getValue("Bank")
    db.walletDao().upsert(bank.copy(openingBalancePaise = 5_000_00))
    val cash = wallets.getValue("Cash").id
    val upi = wallets.getValue("UPI").id
    val repo = EntryRepository(db, clock, ids, fixtureUser, { householdId }, fixtureZone)

    suspend fun add(
        kind: EntryKind, paise: Long, wallet: String, date: String, cat: String? = null,
        to: String? = null, payee: String = "", note: String = "",
    ) = repo.add(
        EntryDraft(
            kind = kind, amountPaise = paise, walletId = wallet, toWalletId = to,
            categoryId = cat?.let { cats.getValue(it).id }, payee = payee, note = note, occurredAt = noonIst(date),
        ),
    )

    val salaryEntry = add(EntryKind.INCOME, 42_000_00, bank.id, "2026-12-09", "Salary")
    val dmart = add(EntryKind.EXPENSE, 845_00, upi, "2026-12-10", "Groceries", payee = "DMart")
    val milk = add(EntryKind.EXPENSE, 62_00, cash, "2026-12-10", "Groceries", note = "Milk")
    val electricity = add(EntryKind.EXPENSE, 1_340_00, bank.id, "2026-12-09", "Electricity", payee = "MSEB")
    val transfer = add(EntryKind.TRANSFER, 2_000_00, bank.id, "2026-12-05", to = cash)
    val adjustment = add(EntryKind.ADJUSTMENT, -50_00, cash, "2026-12-01")
    val oldMedical = add(EntryKind.EXPENSE, 100_00, cash, "2023-11-15", "Medical")
    val future = add(EntryKind.EXPENSE, 20_00, upi, "2027-01-02", "Groceries")
    val deleted = add(EntryKind.EXPENSE, 999_99, cash, "2026-12-08", "Miscellaneous")
    repo.softDelete(deleted)

    return Ids(
        householdId = householdId, cash = cash, bank = bank.id, upi = upi, card = wallets.getValue("Card").id,
        groceries = cats.getValue("Groceries").id, electricity = cats.getValue("Electricity").id,
        medical = cats.getValue("Medical").id, salary = cats.getValue("Salary").id,
        salaryEntry = salaryEntry, dmartExpense = dmart, milkExpense = milk, electricityExpense = electricity,
        transferEntry = transfer, adjustmentEntry = adjustment, oldMedicalExpense = oldMedical,
        futureGroceryExpense = future, deletedEntry = deleted,
    )
}
