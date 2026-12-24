package com.aditya.houseledger.android.cloud

import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.legacy.LegacyTransaction
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.CloudError
import com.aditya.houseledger.sync.Invite
import com.aditya.houseledger.sync.CloudStore
import com.aditya.houseledger.sync.PushOutcome
import com.aditya.houseledger.sync.RemoteDoc
import com.aditya.houseledger.sync.RemoteHousehold
import com.aditya.houseledger.sync.RemoteMember
import com.aditya.houseledger.sync.UserProfile
import com.google.firebase.Timestamp
import com.google.firebase.firestore.AggregateSource
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.json.JsonObject

/**
 * [CloudStore] on Cloud Firestore. Writes go only to the `households` tree and `users/{uid}` (merged, because the old app
 * keeps its own fields there). `users/{uid}/transactions` is read-only here: nothing in this class writes or deletes it.
 */
class FirestoreCloudStore(private val firestore: FirebaseFirestore, private val currentUid: () -> String?) : CloudStore {

    private fun household(hid: String) = firestore.collection("households").document(hid)
    private fun collection(hid: String, c: CloudCollection) = household(hid).collection(c.path)
    private fun inviteDoc(code: String) = firestore.collection("invites").document(code)

    private fun Throwable.denied() = this is FirebaseFirestoreException && code == FirebaseFirestoreException.Code.PERMISSION_DENIED

    /** A refusal becomes [CloudError.NotAMember] only when the household itself is closed to a user the server does know. */
    private suspend fun <T> inHousehold(hid: String, block: suspend () -> T): T = try {
        block()
    } catch (e: FirebaseFirestoreException) {
        if (e.denied() && shutOut(hid)) throw CloudError.NotAMember()
        throw e
    }

    private suspend fun shutOut(hid: String): Boolean {
        val uid = currentUid() ?: return false
        val refused = try {
            household(hid).get(Source.SERVER).await()
            false
        } catch (e: FirebaseFirestoreException) {
            e.denied()
        }
        if (!refused) return false
        // A sign-in that has gone bad is refused everywhere, the user's own profile included.
        return try {
            firestore.collection("users").document(uid).get(Source.SERVER).await()
            true
        } catch (e: FirebaseFirestoreException) {
            false
        }
    }

    override suspend fun push(
        hid: String,
        collection: CloudCollection,
        id: String,
        fields: JsonObject,
        remoteWins: (RemoteDoc) -> Boolean,
    ): PushOutcome = inHousehold(hid) { pushDoc(hid, collection, id, fields, remoteWins) }

    private suspend fun pushDoc(
        hid: String,
        collection: CloudCollection,
        id: String,
        fields: JsonObject,
        remoteWins: (RemoteDoc) -> Boolean,
    ): PushOutcome {
        val ref: DocumentReference = collection(hid, collection).document(id)
        val result = firestore.runTransaction { tx ->
            val snap = tx.get(ref)
            if (snap.exists()) {
                val remote = FirestoreJson.fromSnapshot(snap)
                if (remoteWins(remote)) return@runTransaction remote
            }
            tx.set(ref, FirestoreJson.toMap(fields) + ("updatedAt" to FieldValue.serverTimestamp()))
            null
        }.await()
        if (result != null) return PushOutcome.RemoteWon(result)
        // The committed doc now carries the real server time.
        val written = ref.get().await()
        val at = FirestoreJson.fromSnapshot(written).updatedAtMs
            ?: throw IllegalStateException("pushed doc has no updatedAt")
        return PushOutcome.Written(at)
    }

    override suspend fun pullSince(hid: String, collection: CloudCollection, sinceMs: Long): List<RemoteDoc> = inHousehold(hid) {
        collection(hid, collection)
            .whereGreaterThan("updatedAt", Timestamp(sinceMs / 1000, ((sinceMs % 1000) * 1_000_000).toInt()))
            .orderBy("updatedAt", Query.Direction.ASCENDING)
            // Server only: an offline get() would quietly return the cache and the run would count as a success.
            .get(Source.SERVER).await()
            .documents.map { FirestoreJson.fromSnapshot(it) }
    }

    /**
     * Only a trigger: syncOnce does the incremental pull. So each collection listens to its newest doc only (any write
     * stamps a fresh `updatedAt` and becomes the newest). A whole-collection listener would be re-read in full every
     * time it re-attaches after 30 minutes away, which on each app open could eat the daily read quota.
     */
    override fun changes(hid: String): Flow<Unit> = callbackFlow {
        val regs = mutableListOf<ListenerRegistration>()
        regs += household(hid).addSnapshotListener(MetadataChanges.EXCLUDE) { _, err ->
            if (err == null) trySend(Unit) else close(err)
        }
        for (c in CloudCollection.entries) {
            val newest = collection(hid, c).orderBy("updatedAt", Query.Direction.DESCENDING).limit(1)
            regs += newest.addSnapshotListener(MetadataChanges.EXCLUDE) { _, err ->
                if (err == null) trySend(Unit) else close(err)
            }
        }
        awaitClose { regs.forEach { it.remove() } }
    }

    override suspend fun readHousehold(hid: String): RemoteHousehold? {
        val s = inHousehold(hid) { household(hid).get().await() }
        if (!s.exists()) return null
        @Suppress("UNCHECKED_CAST")
        val members = (s.get("members") as? Map<String, Map<String, Any?>>).orEmpty().map { (uid, m) ->
            RemoteMember(
                uid = uid,
                name = m["name"] as? String ?: "",
                colour = FirestoreJson.long(m["colour"]) ?: 0L,
                role = (m["role"] as? String)?.let { r -> MemberRole.entries.firstOrNull { it.name == r } } ?: MemberRole.MEMBER,
                joinedAt = FirestoreJson.long(m["joinedAt"]) ?: 0L,
            )
        }.sortedBy { it.joinedAt }
        return RemoteHousehold(
            id = hid,
            name = s.getString("name") ?: "",
            ownerUid = s.getString("ownerUid") ?: "",
            members = members,
            createdAt = FirestoreJson.long(s.get("createdAt")) ?: 0L,
        )
    }

    override suspend fun createHousehold(h: RemoteHousehold) {
        // Never a top-level joinCode: the rules forbid it (invite codes live inside a joiner's own member entry).
        val data = mapOf(
            "name" to h.name,
            "ownerUid" to h.ownerUid,
            "createdAt" to h.createdAt,
            "members" to h.members.associate { m ->
                m.uid to mapOf(
                    "name" to m.name, "colour" to m.colour, "role" to m.role.name, "joinedAt" to m.joinedAt,
                )
            },
        )
        // Merge, so the owner can repeat an interrupted registration: on an existing doc this is an update the rules
        // allow the owner, and members it does not name are kept. On a missing doc it is the plain create.
        household(h.id).set(data, SetOptions.merge()).await()
    }

    override suspend fun readUserProfile(uid: String): UserProfile? {
        // Server only: onboarding decides from this whether to create a household, so a stale cache must not answer.
        val s = firestore.collection("users").document(uid).get(Source.SERVER).await()
        if (!s.exists()) return null
        // Only our own fields: the old app stores others in the same doc.
        val name = s.getString("displayName") ?: return null
        return UserProfile(
            uid = uid,
            displayName = name,
            householdId = s.getString("householdId"),
            createdAt = FirestoreJson.long(s.get("createdAt")) ?: 0L,
        )
    }

    override suspend fun writeUserProfile(p: UserProfile) {
        val data = mapOf(
            "displayName" to p.displayName,
            "householdId" to p.householdId,
            "createdAt" to p.createdAt,
        )
        firestore.collection("users").document(p.uid).set(data, SetOptions.merge()).await()
    }

    override suspend fun countLive(hid: String, collection: CloudCollection): Long = inHousehold(hid) {
        collection(hid, collection).whereEqualTo("deletedAt", null).count().get(AggregateSource.SERVER).await().count
    }

    // The household writes below are transactions, although most read nothing: a transaction fails when there is no
    // connection, while a plain write would wait in a queue and surprise the user later.

    override suspend fun createInvite(invite: Invite): Boolean {
        val ref = inviteDoc(invite.code)
        val data = mapOf(
            "hid" to invite.hid,
            "createdBy" to invite.createdBy,
            "expiresAt" to timestamp(invite.expiresAt),
            "householdName" to invite.householdName,
            "ownerName" to invite.ownerName,
        )
        return inHousehold(invite.hid) {
            firestore.runTransaction { tx ->
                if (tx.get(ref).exists()) return@runTransaction false
                tx.set(ref, data)
                true
            }.await()
        }
    }

    override suspend fun readInvite(code: String): Invite? {
        val s = inviteDoc(code).get(Source.SERVER).await()
        if (!s.exists()) return null
        return Invite(
            code = code,
            hid = s.getString("hid") ?: return null,
            createdBy = s.getString("createdBy") ?: "",
            expiresAt = s.getTimestamp("expiresAt")?.let { it.seconds * 1000 + it.nanoseconds / 1_000_000 } ?: 0L,
            householdName = s.getString("householdName") ?: "",
            ownerName = s.getString("ownerName") ?: "",
        )
    }

    override suspend fun deleteInvite(code: String) {
        firestore.runTransaction { tx -> tx.delete(inviteDoc(code)); null }.await()
    }

    override suspend fun joinHousehold(hid: String, code: String, me: RemoteMember) {
        // The code belongs inside the new member's own entry; the rules check it there.
        val entry = mapOf(
            "name" to me.name, "colour" to me.colour, "role" to MemberRole.MEMBER.name, "joinedAt" to me.joinedAt, "joinCode" to code,
        )
        try {
            firestore.runTransaction { tx -> tx.update(household(hid), FieldPath.of("members", me.uid), entry); null }.await()
        } catch (e: FirebaseFirestoreException) {
            if (!e.denied()) throw e
            if (isIn(hid, me.uid)) return
            val invite = readInvite(code)
            throw when {
                invite == null || invite.hid != hid -> CloudError.InviteNotFound()
                invite.expiresAt <= System.currentTimeMillis() -> CloudError.InviteExpired()
                else -> CloudError.Other(e)
            }
        }
    }

    /** Whether an earlier join did go through; only a member may read the household. */
    private suspend fun isIn(hid: String, uid: String): Boolean = try {
        readHousehold(hid)?.members?.any { it.uid == uid } == true
    } catch (e: CloudError.NotAMember) {
        false
    }

    override suspend fun removeMember(hid: String, uid: String) = inHousehold(hid) {
        firestore.runTransaction { tx ->
            val code = tx.get(household(hid)).get(FieldPath.of("members", uid, "joinCode")) as? String
            val used = code?.let { tx.get(inviteDoc(it)) }
            tx.update(household(hid), FieldPath.of("members", uid), FieldValue.delete())
            // The rules let only the person who made an invite delete it.
            if (used != null && used.exists() && used.getString("createdBy") == currentUid()) tx.delete(used.reference)
            null
        }.await()
        Unit
    }

    override suspend fun renameHousehold(hid: String, name: String) = inHousehold(hid) {
        firestore.runTransaction { tx -> tx.update(household(hid), "name", name); null }.await()
        Unit
    }

    private fun timestamp(ms: Long) = Timestamp(ms / 1000, ((ms % 1000) * 1_000_000).toInt())

    override suspend fun readLegacyTransactions(uid: String): List<LegacyTransaction> =
        // Server only: an offline read of the cache would import an incomplete history without any error.
        firestore.collection("users").document(uid).collection("transactions").get(Source.SERVER).await().documents.map { d ->
            LegacyTransaction(
                id = d.id,
                amount = FirestoreJson.double(d.get("amount")) ?: 0.0,
                type = d.getString("type") ?: "",
                category = d.getString("category") ?: "",
                note = d.getString("note") ?: "",
                createdAt = FirestoreJson.long(d.get("createdAt")) ?: 0L,
                updatedAt = FirestoreJson.long(d.get("updatedAt")) ?: 0L,
                deleted = d.getBoolean("deleted") ?: false,
            )
        }
}
