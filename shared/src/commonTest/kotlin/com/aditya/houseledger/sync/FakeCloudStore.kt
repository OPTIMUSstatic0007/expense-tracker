package com.aditya.houseledger.sync

import com.aditya.houseledger.legacy.LegacyTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.JsonObject

/** Non-push calls that [FakeCloudStore.failNextOp] can make fail once. */
enum class FakeOp { READ_PROFILE, WRITE_PROFILE, CREATE_HOUSEHOLD, READ_HOUSEHOLD, JOIN }

/** One successful push, for assertions. */
data class FakeWrite(val hid: String, val collection: CloudCollection, val id: String, val fields: JsonObject, val updatedAtMs: Long)

/**
 * In-memory [CloudStore]. [serverClock] is the fake server time; every stamp is forced strictly greater than
 * the previous one so ordering is deterministic even when the clock does not move.
 */
class FakeCloudStore(private val serverClock: () -> Long) : CloudStore {
    private val docs = mutableMapOf<Triple<String, CloudCollection, String>, RemoteDoc>()
    private val failures = mutableMapOf<Pair<CloudCollection, String>, Throwable>()
    private val opFailures = mutableMapOf<FakeOp, Throwable>()
    private val households = mutableMapOf<String, RemoteHousehold>()
    private val invites = mutableMapOf<String, Invite>()
    /** The code each member joined with, by household and uid. */
    private val joinedWith = mutableMapOf<Pair<String, String>, String>()
    private val profiles = mutableMapOf<String, UserProfile>()
    private val changeFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    private var lastStamp = Long.MIN_VALUE

    /** While true every cloud call throws, like a dead connection. */
    var offline = false

    /** Test hook run at the start of every push, e.g. to suspend a push mid-flight. */
    var beforePush: (suspend () -> Unit)? = null

    val writes = mutableListOf<FakeWrite>()
    val legacy = mutableMapOf<String, List<LegacyTransaction>>()

    private fun stamp(): Long {
        lastStamp = maxOf(serverClock(), lastStamp + 1)
        return lastStamp
    }

    fun failNext(collection: CloudCollection, id: String, error: Throwable) {
        failures[collection to id] = error
    }

    /** The next [op] call throws [error] (once), like a dropped connection or a rejected write. */
    fun failNextOp(op: FakeOp, error: Throwable) {
        opFailures[op] = error
    }

    private fun gate(op: FakeOp) {
        if (offline) throw RuntimeException("offline")
        opFailures.remove(op)?.let { throw it }
    }

    fun setRemote(hid: String, collection: CloudCollection, doc: RemoteDoc) {
        docs[Triple(hid, collection, doc.id)] = doc.copy(updatedAtMs = doc.updatedAtMs ?: stamp())
        changeFlow.tryEmit(Unit)
    }

    fun remote(hid: String, collection: CloudCollection, id: String): RemoteDoc? = docs[Triple(hid, collection, id)]

    override suspend fun push(
        hid: String,
        collection: CloudCollection,
        id: String,
        fields: JsonObject,
        remoteWins: (RemoteDoc) -> Boolean,
    ): PushOutcome {
        beforePush?.invoke()
        if (offline) throw RuntimeException("offline")
        failures.remove(collection to id)?.let { throw it }
        val key = Triple(hid, collection, id)
        docs[key]?.let { if (remoteWins(it)) return PushOutcome.RemoteWon(it) }
        val at = stamp()
        docs[key] = RemoteDoc(id, fields, at)
        writes += FakeWrite(hid, collection, id, fields, at)
        changeFlow.tryEmit(Unit)
        return PushOutcome.Written(at)
    }

    override suspend fun pullSince(hid: String, collection: CloudCollection, sinceMs: Long): List<RemoteDoc> {
        if (offline) throw RuntimeException("offline")
        return pullSinceOnline(hid, collection, sinceMs)
    }

    private fun pullSinceOnline(hid: String, collection: CloudCollection, sinceMs: Long): List<RemoteDoc> =
        docs.filterKeys { it.first == hid && it.second == collection }.values
            .filter { (it.updatedAtMs ?: 0L) > sinceMs }
            .sortedBy { it.updatedAtMs }

    override fun changes(hid: String): Flow<Unit> = changeFlow.asSharedFlow()

    override suspend fun readHousehold(hid: String): RemoteHousehold? {
        gate(FakeOp.READ_HOUSEHOLD)
        return households[hid]
    }

    /** Like the Firestore merge-set: a repeat by the owner merges, keeping members it does not name. */
    override suspend fun createHousehold(h: RemoteHousehold) {
        gate(FakeOp.CREATE_HOUSEHOLD)
        val existing = households[h.id]
        if (existing != null && existing.ownerUid != h.ownerUid) throw IllegalStateException("PERMISSION_DENIED")
        households[h.id] = if (existing == null) h else h.copy(
            members = (existing.members.filter { old -> h.members.none { it.uid == old.uid } } + h.members)
                .sortedBy { it.joinedAt },
        )
        changeFlow.tryEmit(Unit)
    }

    override suspend fun readUserProfile(uid: String): UserProfile? {
        gate(FakeOp.READ_PROFILE)
        return profiles[uid]
    }

    override suspend fun writeUserProfile(p: UserProfile) {
        gate(FakeOp.WRITE_PROFILE)
        profiles[p.uid] = p
    }

    /** Test inspection that ignores [offline] and pending failures. */
    fun household(hid: String): RemoteHousehold? = households[hid]

    /** Test inspection that ignores [offline] and pending failures. */
    fun profile(uid: String): UserProfile? = profiles[uid]

    override suspend fun countLive(hid: String, collection: CloudCollection): Long {
        if (offline) throw RuntimeException("offline")
        return countLiveOnline(hid, collection)
    }

    private fun countLiveOnline(hid: String, collection: CloudCollection): Long =
        docs.filterKeys { it.first == hid && it.second == collection }.values
            .count { it.fields["deletedAt"].let { d -> d == null || d is kotlinx.serialization.json.JsonNull } }
            .toLong()

    override suspend fun createInvite(invite: Invite): Boolean {
        if (offline) throw RuntimeException("offline")
        if (invite.code in invites) return false
        invites[invite.code] = invite
        return true
    }

    override suspend fun readInvite(code: String): Invite? {
        if (offline) throw RuntimeException("offline")
        return invites[code]
    }

    override suspend fun deleteInvite(code: String) {
        if (offline) throw RuntimeException("offline")
        invites.remove(code)
    }

    override suspend fun joinHousehold(hid: String, code: String, me: RemoteMember) {
        gate(FakeOp.JOIN)
        val home = households[hid]
        if (home != null && home.members.any { it.uid == me.uid }) return
        val invite = invites[code]?.takeIf { it.hid == hid && home != null } ?: throw CloudError.InviteNotFound()
        if (invite.expiresAt <= serverClock()) throw CloudError.InviteExpired()
        households[hid] = home!!.copy(members = home.members + me)
        joinedWith[hid to me.uid] = code
        changeFlow.tryEmit(Unit)
    }

    override suspend fun removeMember(hid: String, uid: String) {
        if (offline) throw RuntimeException("offline")
        val home = households.getValue(hid)
        households[hid] = home.copy(members = home.members.filter { it.uid != uid })
        joinedWith.remove(hid to uid)?.let { invites.remove(it) }
        changeFlow.tryEmit(Unit)
    }

    override suspend fun renameHousehold(hid: String, name: String) {
        if (offline) throw RuntimeException("offline")
        households[hid] = households.getValue(hid).copy(name = name)
        changeFlow.tryEmit(Unit)
    }

    /** This cloud as [uid] sees it: a household they are not in is closed to them, like under the real rules. */
    fun asUser(uid: String): CloudStore = object : CloudStore by this {
        private fun check(hid: String) {
            if (offline) throw RuntimeException("offline")
            val home = households[hid] ?: return
            if (home.members.none { it.uid == uid }) throw CloudError.NotAMember()
        }

        private fun checkOwner(hid: String) {
            check(hid)
            if (households[hid]?.ownerUid != uid) throw CloudError.Other(IllegalStateException("PERMISSION_DENIED"))
        }

        override suspend fun push(hid: String, collection: CloudCollection, id: String, fields: JsonObject, remoteWins: (RemoteDoc) -> Boolean): PushOutcome {
            check(hid)
            return this@FakeCloudStore.push(hid, collection, id, fields, remoteWins)
        }

        override suspend fun pullSince(hid: String, collection: CloudCollection, sinceMs: Long): List<RemoteDoc> {
            check(hid)
            return this@FakeCloudStore.pullSince(hid, collection, sinceMs)
        }

        override suspend fun readHousehold(hid: String): RemoteHousehold? {
            check(hid)
            return this@FakeCloudStore.readHousehold(hid)
        }

        override suspend fun countLive(hid: String, collection: CloudCollection): Long {
            check(hid)
            return this@FakeCloudStore.countLive(hid, collection)
        }

        override suspend fun createInvite(invite: Invite): Boolean {
            check(invite.hid)
            return this@FakeCloudStore.createInvite(invite)
        }

        override suspend fun removeMember(hid: String, uid: String) {
            checkOwner(hid)
            this@FakeCloudStore.removeMember(hid, uid)
        }

        override suspend fun renameHousehold(hid: String, name: String) {
            check(hid)
            this@FakeCloudStore.renameHousehold(hid, name)
        }
    }

    override suspend fun readLegacyTransactions(uid: String): List<LegacyTransaction> = legacy[uid].orEmpty()
}
