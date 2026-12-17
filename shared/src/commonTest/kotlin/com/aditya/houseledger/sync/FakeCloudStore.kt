package com.aditya.houseledger.sync

import com.aditya.houseledger.legacy.LegacyTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.JsonObject

/** Non-push calls that [FakeCloudStore.failNextOp] can make fail once. */
enum class FakeOp { READ_PROFILE, WRITE_PROFILE, CREATE_HOUSEHOLD, READ_HOUSEHOLD }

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

    override suspend fun readLegacyTransactions(uid: String): List<LegacyTransaction> = legacy[uid].orEmpty()
}
