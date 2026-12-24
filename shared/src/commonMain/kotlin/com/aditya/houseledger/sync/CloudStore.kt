package com.aditya.houseledger.sync

import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.legacy.LegacyTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

/** A cloud document. [fields] never contains `updatedAt`; that is carried as [updatedAtMs] (server time). */
data class RemoteDoc(val id: String, val fields: JsonObject, val updatedAtMs: Long?)

sealed interface PushOutcome {
    data class Written(val serverUpdatedAtMs: Long) : PushOutcome
    data class RemoteWon(val remote: RemoteDoc) : PushOutcome
}

data class RemoteMember(val uid: String, val name: String, val colour: Long, val role: MemberRole, val joinedAt: Long)

data class RemoteHousehold(
    val id: String,
    val name: String,
    val ownerUid: String,
    val members: List<RemoteMember>,
    val createdAt: Long,
)

data class UserProfile(val uid: String, val displayName: String, val householdId: String?, val createdAt: Long)

/**
 * An invite to a household. It carries the names to show, because someone who has not joined yet may read the invite but
 * not the household.
 */
data class Invite(
    val code: String,
    val hid: String,
    val createdBy: String,
    val expiresAt: Long,
    val householdName: String,
    val ownerName: String,
)

/**
 * The cloud boundary. No Firebase or Android types, so a Windows client can implement it too.
 *
 * Calls on a household the user is no longer in throw [CloudError.NotAMember].
 */
interface CloudStore {
    /** One transaction: read the remote doc, ask [remoteWins], otherwise write [fields] with `updatedAt` = server time. */
    suspend fun push(
        hid: String,
        collection: CloudCollection,
        id: String,
        fields: JsonObject,
        remoteWins: (RemoteDoc) -> Boolean,
    ): PushOutcome

    /** Docs with `updatedAt > sinceMs`, ordered by `updatedAt`, tombstones included. */
    suspend fun pullSince(hid: String, collection: CloudCollection, sinceMs: Long): List<RemoteDoc>

    /** Emits when any of the household's collections or its household doc changes. */
    fun changes(hid: String): Flow<Unit>

    suspend fun readHousehold(hid: String): RemoteHousehold?
    /**
     * Creates the household doc, or, when it exists already, merges these fields into it (members it does not name
     * stay). Safe to repeat for the owner finishing an interrupted registration.
     */
    suspend fun createHousehold(h: RemoteHousehold)
    suspend fun readUserProfile(uid: String): UserProfile?
    suspend fun writeUserProfile(p: UserProfile)

    /** Number of documents with `deletedAt == null`. */
    suspend fun countLive(hid: String, collection: CloudCollection): Long

    /** False when the code is taken already; the caller tries another. */
    suspend fun createInvite(invite: Invite): Boolean
    suspend fun readInvite(code: String): Invite?
    suspend fun deleteInvite(code: String)

    /** Adds [me] to the household of the invite; fine to repeat. Throws [CloudError.InviteNotFound] or [CloudError.InviteExpired]. */
    suspend fun joinHousehold(hid: String, code: String, me: RemoteMember)

    /** Owner only. The invite this member used goes too, so it can't let them back in. */
    suspend fun removeMember(hid: String, uid: String)
    suspend fun renameHousehold(hid: String, name: String)

    /** Read-only access to the old app's `users/{uid}/transactions`. */
    suspend fun readLegacyTransactions(uid: String): List<LegacyTransaction>
}
