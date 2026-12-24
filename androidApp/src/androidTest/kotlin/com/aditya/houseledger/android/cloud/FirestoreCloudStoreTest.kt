package com.aditya.houseledger.android.cloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.PushOutcome
import com.aditya.houseledger.sync.RemoteHousehold
import com.aditya.houseledger.sync.RemoteMember
import com.aditya.houseledger.sync.UserProfile
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Needs `firebase emulators:start --only firestore,auth` on the host: Firestore 8885, Auth 9099 (via 10.0.2.2). */
@RunWith(AndroidJUnit4::class)
class FirestoreCloudStoreTest {
    private companion object {
        const val HOST = "10.0.2.2"
        const val FIRESTORE_PORT = 8885
        const val AUTH_PORT = 9099

        val firestore: FirebaseFirestore by lazy {
            FirebaseFirestore.getInstance().also { runCatching { it.useEmulator(HOST, FIRESTORE_PORT) } }
        }
        val auth: FirebaseAuth by lazy {
            FirebaseAuth.getInstance().also { runCatching { it.useEmulator(HOST, AUTH_PORT) } }
        }
    }

    private lateinit var uid: String
    private lateinit var hid: String
    private lateinit var store: FirestoreCloudStore

    @Before
    fun setUp() = runBlocking {
        auth.createUserWithEmailAndPassword("t-${UUID.randomUUID()}@example.com", "password123").await()
        uid = auth.currentUser!!.uid
        store = FirestoreCloudStore(firestore) { auth.currentUser?.uid }
        hid = "h-${UUID.randomUUID()}"
        store.createHousehold(
            RemoteHousehold(hid, "Home", uid, listOf(RemoteMember(uid, "Me", 0xFF112233, MemberRole.OWNER, 1_000L)), 1_000L),
        )
    }

    private fun wallet(name: String, editedAt: Long, deletedAt: Long? = null): JsonObject = buildJsonObject {
        put("name", name); put("kind", "CASH"); put("openingBalancePaise", 5000L); put("sortOrder", 0); put("archived", false)
        put("editedAt", editedAt); put("editedBy", uid); put("deletedAt", deletedAt); put("schema", 1)
    }

    @Test
    fun pushWritesAndStampsServerTime() = runBlocking {
        val before = System.currentTimeMillis()
        val out = store.push(hid, CloudCollection.WALLETS, "w1", wallet("Cash", 10)) { false }
        assertTrue(out is PushOutcome.Written)
        val at = (out as PushOutcome.Written).serverUpdatedAtMs
        assertTrue("server time $at should be near $before", at >= before - 60_000 && at <= System.currentTimeMillis() + 60_000)

        val docs = store.pullSince(hid, CloudCollection.WALLETS, 0)
        assertEquals(1, docs.size)
        val d = docs.single()
        assertEquals("w1", d.id)
        assertEquals(at, d.updatedAtMs)
        assertFalse(d.fields.containsKey("updatedAt"))
        assertEquals(JsonNull, d.fields["deletedAt"])
        assertEquals(JsonPrimitive(5000L), d.fields["openingBalancePaise"])
        assertEquals(JsonPrimitive("Cash"), d.fields["name"])
    }

    @Test
    fun pushReturnsRemoteWonWithoutWriting() = runBlocking {
        val first = store.push(hid, CloudCollection.WALLETS, "w1", wallet("Remote", 50)) { false } as PushOutcome.Written
        val out = store.push(hid, CloudCollection.WALLETS, "w1", wallet("Local", 10)) { it.fields["editedAt"] == JsonPrimitive(50L) }
        assertTrue(out is PushOutcome.RemoteWon)
        assertEquals(JsonPrimitive("Remote"), (out as PushOutcome.RemoteWon).remote.fields["name"])
        val after = store.pullSince(hid, CloudCollection.WALLETS, 0).single()
        assertEquals(JsonPrimitive("Remote"), after.fields["name"])
        assertEquals(first.serverUpdatedAtMs, after.updatedAtMs)
    }

    @Test
    fun pullSinceReturnsTombstonesInOrder() = runBlocking {
        val a = store.push(hid, CloudCollection.WALLETS, "a", wallet("A", 1)) { false } as PushOutcome.Written
        Thread.sleep(20)
        val b = store.push(hid, CloudCollection.WALLETS, "b", wallet("B", 2, deletedAt = 99)) { false } as PushOutcome.Written
        Thread.sleep(20)
        val c = store.push(hid, CloudCollection.WALLETS, "c", wallet("C", 3)) { false } as PushOutcome.Written
        assertTrue(a.serverUpdatedAtMs < b.serverUpdatedAtMs && b.serverUpdatedAtMs < c.serverUpdatedAtMs)

        val all = store.pullSince(hid, CloudCollection.WALLETS, 0)
        assertEquals(listOf("a", "b", "c"), all.map { it.id })
        assertEquals(JsonPrimitive(99L), all[1].fields["deletedAt"])
        val tail = store.pullSince(hid, CloudCollection.WALLETS, a.serverUpdatedAtMs)
        assertEquals(listOf("b", "c"), tail.map { it.id })
        assertTrue(store.pullSince(hid, CloudCollection.WALLETS, c.serverUpdatedAtMs).isEmpty())
    }

    @Test
    fun changesEmitsOnRemoteWrite() = runBlocking {
        val events = Channel<Unit>(Channel.UNLIMITED)
        val job = store.changes(hid).onEach { events.trySend(Unit) }.launchIn(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO))
        try {
            withTimeout(15_000) { events.receive() } // initial snapshot
            kotlinx.coroutines.delay(1_000)
            while (events.tryReceive().isSuccess) { /* drain initial emissions */ }
            store.push(hid, CloudCollection.WALLETS, "w1", wallet("Cash", 10)) { false }
            withTimeout(15_000) { events.receive() }
        } finally {
            job.cancel()
        }
    }

    @Test
    fun changesEmitsWhenAnOlderDocIsEdited() = runBlocking {
        // The listener watches only the newest doc per collection; editing an older doc makes it the newest.
        store.push(hid, CloudCollection.WALLETS, "old", wallet("Old", 1)) { false }
        Thread.sleep(20)
        store.push(hid, CloudCollection.WALLETS, "new", wallet("New", 2)) { false }
        val events = Channel<Unit>(Channel.UNLIMITED)
        val job = store.changes(hid).onEach { events.trySend(Unit) }.launchIn(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO))
        try {
            withTimeout(15_000) { events.receive() } // initial snapshot
            kotlinx.coroutines.delay(1_000)
            while (events.tryReceive().isSuccess) { /* drain initial emissions */ }
            store.push(hid, CloudCollection.WALLETS, "old", wallet("Old edited", 3)) { false }
            withTimeout(15_000) { events.receive() }
        } finally {
            job.cancel()
        }
    }

    @Test
    fun changesFailsWhenListenerDenied() = runBlocking {
        val foreign = "h-${UUID.randomUUID()}" // not a household this user belongs to; rules deny the listeners
        val err = withTimeout(15_000) {
            runCatching { store.changes(foreign).collect { } }.exceptionOrNull()
        }
        assertTrue("expected FirebaseFirestoreException but got $err", err is com.google.firebase.firestore.FirebaseFirestoreException)
        assertEquals(com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED,
            (err as com.google.firebase.firestore.FirebaseFirestoreException).code)
    }

    @Test
    fun countLiveIgnoresTombstones() = runBlocking {
        store.push(hid, CloudCollection.WALLETS, "a", wallet("A", 1)) { false }
        store.push(hid, CloudCollection.WALLETS, "b", wallet("B", 2)) { false }
        store.push(hid, CloudCollection.WALLETS, "c", wallet("C", 3, deletedAt = 50)) { false }
        assertEquals(2L, store.countLive(hid, CloudCollection.WALLETS))
        assertEquals(0L, store.countLive(hid, CloudCollection.TAGS))
    }

    @Test
    fun legacyReadMapsFields() = runBlocking {
        val col = firestore.collection("users").document(uid).collection("transactions")
        col.document("t1").set(mapOf("amount" to 120.5, "type" to "expense", "category" to "Food", "note" to "lunch",
            "createdAt" to 1_700_000_000_000L, "updatedAt" to 1_700_000_001_000L, "deleted" to false)).await()
        col.document("t2").set(mapOf("amount" to 300, "type" to "income", "deleted" to true)).await()
        col.document("t3").set(mapOf("type" to "expense")).await()

        val list = store.readLegacyTransactions(uid).sortedBy { it.id }
        assertEquals(3, list.size)
        val t1 = list[0]
        assertEquals(120.5, t1.amount, 0.0001); assertEquals("expense", t1.type); assertEquals("Food", t1.category)
        assertEquals("lunch", t1.note); assertEquals(1_700_000_000_000L, t1.createdAt)
        assertEquals(1_700_000_001_000L, t1.updatedAt); assertFalse(t1.deleted)
        val t2 = list[1]
        assertEquals(300.0, t2.amount, 0.0001); assertTrue(t2.deleted); assertEquals("", t2.category); assertEquals(0L, t2.createdAt)
        val t3 = list[2]
        assertEquals(0.0, t3.amount, 0.0); assertEquals(0L, t3.updatedAt); assertFalse(t3.deleted); assertEquals("", t3.note)
    }

    @Test
    fun householdRoundTrips() = runBlocking {
        val h = store.readHousehold(hid)
        assertNotNull(h)
        assertEquals("Home", h!!.name); assertEquals(uid, h.ownerUid); assertEquals(1_000L, h.createdAt)
        assertEquals(listOf(RemoteMember(uid, "Me", 0xFF112233, MemberRole.OWNER, 1_000L)), h.members)
    }

    @Test
    fun createHouseholdIsRepeatableByOwner() = runBlocking {
        // An interrupted registration repeats the create on a doc that already exists: a merge the rules allow.
        val h = RemoteHousehold(hid, "Home", uid, listOf(RemoteMember(uid, "Me", 0xFF112233, MemberRole.OWNER, 1_000L)), 1_000L)
        store.createHousehold(h)
        store.createHousehold(h)
        assertEquals(h, store.readHousehold(hid))
    }

    @Test
    fun pullSinceFailsOffline() = runBlocking {
        store.push(hid, CloudCollection.WALLETS, "w1", wallet("Cash", 10)) { false }
        store.writeUserProfile(UserProfile(uid, "Me", hid, 1L))
        // Warm the cache, so a default-source read would answer from it without an error.
        assertEquals(1, store.pullSince(hid, CloudCollection.WALLETS, 0).size)
        assertNotNull(store.readUserProfile(uid))
        store.readLegacyTransactions(uid)
        firestore.disableNetwork().await()
        try {
            assertTrue(runCatching { store.pullSince(hid, CloudCollection.WALLETS, 0) }.isFailure)
            assertTrue(runCatching { store.readUserProfile(uid) }.isFailure)
            assertTrue(runCatching { store.readLegacyTransactions(uid) }.isFailure)
        } finally {
            firestore.enableNetwork().await()
        }
    }

    @Test
    fun userProfileRoundTrips() = runBlocking {
        assertNull(store.readUserProfile(uid))
        val p = UserProfile(uid, "Aditya", hid, 5_000L)
        store.writeUserProfile(p)
        assertEquals(p, store.readUserProfile(uid))
        val p2 = p.copy(householdId = null)
        store.writeUserProfile(p2)
        assertEquals(p2, store.readUserProfile(uid))
    }

    @Test
    fun writeUserProfileKeepsOtherFields() = runBlocking {
        val ref = firestore.collection("users").document(uid)
        ref.set(mapOf("legacyThing" to "keep me", "displayName" to "old")).await()
        store.writeUserProfile(UserProfile(uid, "New", hid, 7L))
        val snap = ref.get().await()
        assertEquals("keep me", snap.getString("legacyThing"))
        assertEquals("New", snap.getString("displayName"))
        assertEquals(UserProfile(uid, "New", hid, 7L), store.readUserProfile(uid))
    }
}
