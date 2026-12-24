package com.aditya.houseledger.household

import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.CurrentUser
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.HouseholdEntity
import com.aditya.houseledger.data.entities.MemberEntity
import com.aditya.houseledger.data.entities.WalletEntity
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.sync.RemoteHousehold

private const val OWNER_COLOUR = 0xFF1E88E5L

private val DEFAULT_WALLETS = listOf(
    "Cash" to WalletKind.CASH, "Bank" to WalletKind.BANK, "UPI" to WalletKind.UPI, "Card" to WalletKind.CARD,
)

private val DEFAULT_CATEGORIES = listOf(
    Triple("Groceries", "\uD83D\uDED2", CategoryKind.EXPENSE),
    Triple("Electricity", "\u26A1", CategoryKind.EXPENSE),
    Triple("Water", "\uD83D\uDCA7", CategoryKind.EXPENSE),
    Triple("Gas", "\uD83D\uDD25", CategoryKind.EXPENSE),
    Triple("Maintenance", "\uD83D\uDD27", CategoryKind.EXPENSE),
    Triple("Medical", "\uD83D\uDC8A", CategoryKind.EXPENSE),
    Triple("Rent", "\uD83C\uDFE0", CategoryKind.EXPENSE),
    Triple("Miscellaneous", "\uD83D\uDCE6", CategoryKind.EXPENSE),
    Triple("Salary", "\uD83D\uDCBC", CategoryKind.INCOME),
    Triple("Deposit", "\uD83C\uDFE6", CategoryKind.INCOME),
)

class HouseholdBootstrap(
    private val db: HouseLedgerDatabase,
    private val clock: Clock,
    private val ids: IdGenerator,
) {
    /** Returns the household id, creating the household with default wallets and categories if none exists. All-or-nothing. Without [defaults] it starts empty. */
    suspend fun ensure(user: CurrentUser, defaults: Boolean = true): String = db.writeTx {
        db.householdDao().firstId()?.let { return@writeTx it }
        val now = clock.nowMs()
        val householdId = ids.newId()
        val meta = SyncMeta(editedAt = now, editedBy = user.uid, dirty = true)
        db.householdDao().insert(
            HouseholdEntity(householdId, "${user.displayName}'s home", user.uid, now),
        )
        db.memberDao().insert(
            MemberEntity(householdId, user.uid, user.displayName, OWNER_COLOUR, MemberRole.OWNER, now),
        )
        if (!defaults) return@writeTx householdId
        DEFAULT_WALLETS.forEachIndexed { i, (name, kind) ->
            db.walletDao().insert(WalletEntity(ids.newId(), householdId, name, kind, 0, i, false, meta))
        }
        DEFAULT_CATEGORIES.forEachIndexed { i, (name, emoji, kind) ->
            db.categoryDao().insert(CategoryEntity(ids.newId(), householdId, name, emoji, kind, i, false, meta))
        }
        householdId
    }

    /**
     * Stores a household that already exists in the cloud: the household and member rows only. Its wallets and
     * categories arrive by pull, so no defaults are created here.
     */
    suspend fun adopt(h: RemoteHousehold) = db.writeTx {
        db.householdDao().upsert(HouseholdEntity(h.id, h.name, h.ownerUid, h.createdAt))
        h.members.forEach { db.memberDao().upsert(MemberEntity(h.id, it.uid, it.name, it.colour, it.role, it.joinedAt)) }
    }

    /**
     * Id of the household's live "Other" wallet (kind OTHER), created on first need. Used for payment methods
     * that match no wallet kind; shared by the CSV and legacy importers.
     */
    suspend fun ensureOtherWallet(): String = db.writeTx {
        db.walletDao().firstOfKind(WalletKind.OTHER)?.let { return@writeTx it.id }
        val household = db.householdDao().getAll().minWithOrNull(compareBy({ it.createdAt }, { it.id }))
            ?: error("No household yet: call ensure() first")
        val meta = SyncMeta(editedAt = clock.nowMs(), editedBy = household.ownerUid, dirty = true)
        val wallet = WalletEntity(
            ids.newId(), household.id, "Other", WalletKind.OTHER, 0, db.walletDao().maxSortOrder() + 1, false, meta,
        )
        db.walletDao().insert(wallet)
        wallet.id
    }
}
