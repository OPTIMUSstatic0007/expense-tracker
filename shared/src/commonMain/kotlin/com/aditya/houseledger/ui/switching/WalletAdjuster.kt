package com.aditya.houseledger.ui.switching

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.money.parseRupeesToPaise
import com.aditya.houseledger.session.AccountSession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What was typed for one wallet's real balance. An empty field means "leave this wallet alone", never zero. */
sealed interface TypedAmount {
    data object NotEntered : TypedAmount
    data class Valid(val paise: Long) : TypedAmount
    data object Invalid : TypedAmount
}

/**
 * Parses a typed balance into exact paise with Long arithmetic only. A balance may be negative ("-300" or "\u2212300").
 * Commas and spaces are ignored; more than two decimals, letters or a sign anywhere but the front are [TypedAmount.Invalid].
 */
fun parseTypedAmount(text: String): TypedAmount {
    val t = text.trim()
    if (t.isEmpty()) return TypedAmount.NotEntered
    val negative = t.startsWith("-") || t.startsWith("\u2212")
    val digits = if (negative) t.substring(1) else t
    val paise = parseRupeesToPaise(digits) ?: return TypedAmount.Invalid
    return TypedAmount.Valid(if (negative) -paise else paise)
}

/** One wallet whose real balance differs from the app's: [differencePaise] is what an adjustment would add (signed). */
data class WalletDifference(val walletId: String, val name: String, val currentPaise: Long, val actualPaise: Long) {
    val differencePaise: Long get() = actualPaise - currentPaise
}

/**
 * Sets wallet balances to what is really there today (spec 9.2) by adding one ADJUSTMENT entry per wallet for the
 * difference. The difference is always worked out from the SQL balance at that moment, inside a lock, so a double tap
 * or a retry after a partial run finds the difference already closed and adds nothing twice. Adjustments never count as
 * spending or income.
 */
class WalletAdjuster(private val session: AccountSession) {
    private val lock = Mutex()

    /** The wallets in [actual] (wallet id to paise) whose SQL balance is not that amount. Ids that are not live wallets are ignored. */
    suspend fun differences(actual: Map<String, Long>): List<WalletDifference> {
        val balances = session.ledger.walletBalances()
        return balances.mapNotNull { b ->
            val wanted = actual[b.walletId] ?: return@mapNotNull null
            if (wanted == b.balancePaise) null else WalletDifference(b.walletId, b.name, b.balancePaise, wanted)
        }
    }

    /** Adds the adjustments and returns how many were added; wallets that already match get none. */
    suspend fun adjust(actual: Map<String, Long>): Int = lock.withLock { session.db.writeTx { adjustNow(actual) } }

    /** In one transaction: nothing (a sync, say) can change a balance between reading it and closing its difference. */
    private suspend fun adjustNow(actual: Map<String, Long>): Int {
        var added = 0
        for (d in differences(actual)) {
            session.entries.add(
                EntryDraft(
                    kind = EntryKind.ADJUSTMENT, amountPaise = d.differencePaise, walletId = d.walletId,
                    note = "Balance set to ${formatInr(d.actualPaise)}", occurredAt = session.clock.nowMs(),
                ),
            )
            added++
        }
        return added
    }
}
