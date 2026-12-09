package com.aditya.houseledger.entries

import com.aditya.houseledger.data.EntryKind

/** What the UI (or an importer) hands the repository to create a new entry. */
data class EntryDraft(
    val kind: EntryKind,
    val amountPaise: Long,
    val walletId: String,
    val toWalletId: String? = null,
    val categoryId: String? = null,
    val payee: String = "",
    val note: String = "",
    val occurredAt: Long,
    val tagIds: List<String> = emptyList(),
    val recurringRuleId: String? = null,
    val legacyPaymentText: String? = null,
    val id: String? = null,
)

class InvalidEntry(val reason: String) : IllegalArgumentException(reason)
