package com.aditya.houseledger.legacy

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.household.HouseholdBootstrap

enum class WalletOutcome { MATCHED, DEFAULT_BANK, DEFAULT_CASH, OTHER }

data class ResolvedWallet(val walletId: String, val outcome: WalletOutcome)

/**
 * Picks the wallet for a legacy payment-method text (spec 9.2): a recognised method uses the first live wallet
 * of that kind; blank text defaults to Bank for income and Cash otherwise; anything else goes to "Other".
 */
class WalletResolver(private val db: HouseLedgerDatabase, private val bootstrap: HouseholdBootstrap) {
    suspend fun resolve(text: String, kind: EntryKind): ResolvedWallet {
        if (text.isBlank()) {
            val (walletKind, outcome) =
                if (kind == EntryKind.INCOME) WalletKind.BANK to WalletOutcome.DEFAULT_BANK
                else WalletKind.CASH to WalletOutcome.DEFAULT_CASH
            return db.walletDao().firstOfKind(walletKind)?.let { ResolvedWallet(it.id, outcome) } ?: other()
        }
        val matched = PaymentTextMapper.walletKindFor(text)?.let { db.walletDao().firstOfKind(it) }
        return if (matched != null) ResolvedWallet(matched.id, WalletOutcome.MATCHED) else other()
    }

    private suspend fun other() = ResolvedWallet(bootstrap.ensureOtherWallet(), WalletOutcome.OTHER)
}
