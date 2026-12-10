package com.aditya.houseledger.ui.add

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.money.formatInr

enum class Field { AMOUNT, CATEGORY, TO_WALLET }

/** Everything the add/edit sheet holds, changed only through the pure reducers below. */
data class AddEntryState(
    val kind: EntryKind = EntryKind.EXPENSE,
    val amount: AmountInput = AmountInput(),
    val categoryId: String? = null,
    val walletId: String = "",
    val toWalletId: String? = null,
    val note: String = "",
    val occurredAt: Long = 0L,
    val payee: String = "",
    val tagNames: List<String> = emptyList(),
    val errors: Map<Field, String> = emptyMap(),
    val editingId: String? = null,
) {
    fun press(key: PadKey) = copy(amount = amount.press(key), errors = errors - Field.AMOUNT)

    /** Switching type drops a category or destination that no longer fits the new type. */
    fun withKind(k: EntryKind): AddEntryState =
        if (k == kind) this else copy(
            kind = k,
            categoryId = null,
            toWalletId = if (k == EntryKind.TRANSFER) toWalletId else null,
            errors = errors - Field.CATEGORY - Field.TO_WALLET,
        )

    fun withCategory(id: String?) = copy(categoryId = id, errors = errors - Field.CATEGORY)
    fun withWallet(id: String) = copy(walletId = id, errors = errors - Field.TO_WALLET)
    fun withToWallet(id: String?) = copy(toWalletId = id, errors = errors - Field.TO_WALLET)
    fun withNote(text: String) = copy(note = text)
    fun withPayee(text: String) = copy(payee = text)
    fun withDate(epochMs: Long) = copy(occurredAt = epochMs)

    /** Adds a tag by name (a leading # and surrounding spaces are dropped); a name already present in any case is ignored. */
    fun addTag(name: String): AddEntryState {
        val clean = name.trim().trimStart('#').trim()
        if (clean.isEmpty() || tagNames.any { it.equals(clean, ignoreCase = true) }) return this
        return copy(tagNames = tagNames + clean)
    }

    fun removeTag(name: String) = copy(tagNames = tagNames.filterNot { it.equals(name, ignoreCase = true) })

    fun validate(): Map<Field, String> = buildMap {
        if (amount.paise <= 0) put(Field.AMOUNT, "Enter an amount")
        when (kind) {
            EntryKind.EXPENSE, EntryKind.INCOME -> if (categoryId == null) put(Field.CATEGORY, "Pick a category")
            EntryKind.TRANSFER -> if (toWalletId == null || toWalletId == walletId) put(Field.TO_WALLET, "Pick a different wallet")
            EntryKind.ADJUSTMENT -> Unit
        }
    }

    fun withErrors(e: Map<Field, String>) = copy(errors = e)

    val saveLabel: String get() = amount.paise.let { if (it > 0) "Save ${formatInr(it)}" else "Save" }
}
