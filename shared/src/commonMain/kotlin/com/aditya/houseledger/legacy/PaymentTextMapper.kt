package com.aditya.houseledger.legacy

import com.aditya.houseledger.data.WalletKind

/** Maps the old app's free-text "Expense Type" to a wallet kind. Unknown or blank text maps to null. */
object PaymentTextMapper {
    private val table: Map<String, WalletKind> = buildMap {
        put("cash", WalletKind.CASH)
        listOf("upi", "gpay", "google pay", "phonepe", "phone pe", "paytm", "bhim").forEach { put(it, WalletKind.UPI) }
        listOf("card", "debit", "credit", "debit card", "credit card").forEach { put(it, WalletKind.CARD) }
        listOf("bank", "neft", "imps", "rtgs", "transfer", "bank transfer", "net banking")
            .forEach { put(it, WalletKind.BANK) }
    }

    fun walletKindFor(text: String): WalletKind? = table[text.trim().lowercase()]
}
