package com.aditya.houseledger.manage

import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.data.entities.WalletEntity
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.session.AccountSession

const val MAX_WALLET_NAME = 40

/** What the user fills in for a wallet. [kind] is only used for a new one. */
data class WalletDraft(val name: String = "", val kind: WalletKind = WalletKind.CASH, val openingBalancePaise: Long = 0)

/**
 * Adds and changes wallets. Nothing is ever deleted: a hidden (archived) wallet keeps its entries and still counts in
 * the total balance, because the money is still there. Every write is marked dirty, so it syncs like an entry.
 * Input that can't be used throws [InvalidEntry] with a sentence for the user.
 */
class WalletRepository(private val session: AccountSession) {
    private val db get() = session.db

    suspend fun add(draft: WalletDraft): String = db.writeTx {
        val name = checkedName(draft.name, exceptId = null)
        val household = db.householdDao().firstId() ?: error("No household yet")
        val row = WalletEntity(
            session.ids.newId(), household, name, draft.kind, draft.openingBalancePaise, db.walletDao().maxSortOrder() + 1, false,
            SyncMeta(editedAt = session.clock.nowMs(), editedBy = session.user.uid, dirty = true),
        )
        db.walletDao().insert(row)
        row.id
    }

    suspend fun update(id: String, draft: WalletDraft) = change(id) {
        it.copy(name = checkedName(draft.name, exceptId = id), openingBalancePaise = draft.openingBalancePaise)
    }

    /** Leaves the wallet out of Home and the add sheet. At least one wallet stays, or nothing could be added. */
    suspend fun archive(id: String) = change(id) {
        if (shown().none { w -> w.id != id }) throw InvalidEntry("Keep at least one wallet, so you can add entries.")
        it.copy(archived = true)
    }

    suspend fun unarchive(id: String) = change(id) { it.copy(archived = false) }

    /** Swaps the wallet with its neighbour in the shown list. Does nothing at either end. */
    suspend fun move(id: String, up: Boolean) = db.writeTx {
        val order = moved(shown().map { it.id }, id, up) ?: return@writeTx
        order.forEachIndexed { i, wallet -> change(wallet) { it.copy(sortOrder = i) } }
    }

    private suspend fun shown() = db.walletDao().getAll()
        .filter { it.sync.deletedAt == null && !it.archived }.sortedWith(compareBy({ it.sortOrder }, { it.name }))

    private suspend fun change(id: String, edit: suspend (WalletEntity) -> WalletEntity) = db.writeTx {
        val old = db.walletDao().getById(id)?.takeIf { it.sync.deletedAt == null } ?: throw InvalidEntry("That wallet no longer exists.")
        val new = edit(old)
        if (new != old) {
            db.walletDao().upsert(new.copy(sync = old.sync.copy(editedAt = session.clock.nowMs(), editedBy = session.user.uid, dirty = true)))
        }
    }

    private suspend fun checkedName(raw: String, exceptId: String?): String {
        val name = raw.trim().replace(Regex("\\s+"), " ")
        if (name.isEmpty()) throw InvalidEntry("Give the wallet a name.")
        if (name.length > MAX_WALLET_NAME) throw InvalidEntry("Use a shorter name, up to $MAX_WALLET_NAME letters.")
        val same = db.walletDao().getAll()
            .firstOrNull { it.id != exceptId && it.sync.deletedAt == null && it.name.trim().equals(name, ignoreCase = true) }
        if (same != null) {
            throw InvalidEntry(
                if (same.archived) "You have a hidden wallet called ${same.name}. Show it again in More, Wallets."
                else "You already have a wallet called ${same.name}.",
            )
        }
        return name
    }
}

/** [ids] with [id] swapped with its neighbour, or null when there is nothing to swap. */
internal fun moved(ids: List<String>, id: String, up: Boolean): List<String>? {
    val from = ids.indexOf(id)
    val to = if (up) from - 1 else from + 1
    if (from < 0 || to !in ids.indices) return null
    return ids.toMutableList().also { it[from] = ids[to]; it[to] = id }
}
