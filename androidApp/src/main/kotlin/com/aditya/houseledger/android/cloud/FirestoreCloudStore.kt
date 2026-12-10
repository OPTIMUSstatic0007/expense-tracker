package com.aditya.houseledger.android.cloud

import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.legacy.LegacyTransaction
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.CloudStore
import com.aditya.houseledger.sync.PushOutcome
import com.aditya.houseledger.sync.RemoteDoc
import com.aditya.houseledger.sync.RemoteHousehold
import com.aditya.houseledger.sync.RemoteMember
import com.aditya.houseledger.sync.UserProfile
import com.google.firebase.Timestamp
import com.google.firebase.firestore.AggregateSource
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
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
class FirestoreCloudStore(private val firestore: FirebaseFirestore) : CloudStore {

    private fun household(hid: String) = firestore.collection("households").document(hid)
    private fun collection(hid: String, c: CloudCollection) = household(hid).collection(c.path)

    override suspend fun push(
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

    override suspend fun pullSince(hid: String, collection: CloudCollection, sinceMs: Long): List<RemoteDoc> =
        collection(hid, collection)
            .whereGreaterThan("updatedAt", Timestamp(sinceMs / 1000, ((sinceMs % 1000) * 1_000_000).toInt()))
            .orderBy("updatedAt", Query.Direction.ASCENDING)
            // Server only: an offline get() would quietly return the cache and the run would count as a success.
            .get(Source.SERVER).await()
            .documents.map { FirestoreJson.fromSnapshot(it) }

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
        val s = household(hid).get().await()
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

    override suspend fun countLive(hid: String, collection: CloudCollection): Long =
        collection(hid, collection).whereEqualTo("deletedAt", null).count().get(AggregateSource.SERVER).await().count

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
