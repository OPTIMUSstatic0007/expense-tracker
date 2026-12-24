package com.aditya.houseledger.android.cloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.sync.CloudCollection
import com.aditya.houseledger.sync.CloudError
import com.aditya.houseledger.sync.Invite
import com.aditya.houseledger.sync.RemoteHousehold
import com.aditya.houseledger.sync.RemoteMember
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Needs `firebase emulators:start --only firestore,auth` on the host, like [FirestoreCloudStoreTest]. */
@RunWith(AndroidJUnit4::class)
class FirestoreHouseholdTest {
    private companion object {
        val firestore: FirebaseFirestore by lazy { FirebaseFirestore.getInstance().also { runCatching { it.useEmulator("10.0.2.2", 8885) } } }
        val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance().also { runCatching { it.useEmulator("10.0.2.2", 9099) } } }
    }

    private class Person(val email: String, val uid: String)

    private lateinit var store: FirestoreCloudStore
    private lateinit var owner: Person
    private lateinit var guest: Person
    private lateinit var hid: String
    private val code = List(6) { "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".random() }.joinToString("")

    private suspend fun signUp(): Person {
        val email = "t-${UUID.randomUUID()}@example.com"
        auth.createUserWithEmailAndPassword(email, "password123").await()
        return Person(email, auth.currentUser!!.uid)
    }

    private suspend fun signIn(p: Person) { auth.signInWithEmailAndPassword(p.email, "password123").await() }

    private fun invite(forMs: Long = 3_600_000, code: String = this.code) =
        Invite(code, hid, owner.uid, System.currentTimeMillis() + forMs, "Home", "Owner")

    private fun member(p: Person) = RemoteMember(p.uid, "Guest", 0xFF00AA00, MemberRole.MEMBER, 2_000L)

    private suspend inline fun <reified E : Throwable> assertThrows(block: () -> Unit) {
        try { block() } catch (e: Throwable) {
            if (e is E) return
            throw AssertionError("expected ${E::class.simpleName}, got $e", e)
        }
        fail("expected ${E::class.simpleName}")
    }

    @Before
    fun setUp() = runBlocking {
        store = FirestoreCloudStore(firestore) { auth.currentUser?.uid }
        guest = signUp()
        owner = signUp()
        hid = "h-${UUID.randomUUID()}"
        store.createHousehold(RemoteHousehold(hid, "Home", owner.uid, listOf(RemoteMember(owner.uid, "Owner", 1L, MemberRole.OWNER, 1_000L)), 1_000L))
    }

    @Test
    fun ownerCreatesInviteAndOtherUserJoins() = runBlocking {
        val sent = invite()
        assertTrue(store.createInvite(sent))
        signIn(guest)
        assertEquals(sent, store.readInvite(code))
        store.joinHousehold(hid, code, member(guest))
        assertEquals(listOf(owner.uid, guest.uid), store.readHousehold(hid)!!.members.map { it.uid })
        // Joining again (the first answer got lost) is fine.
        store.joinHousehold(hid, code, member(guest))
        assertEquals(2, store.readHousehold(hid)!!.members.size)
    }

    @Test
    fun aFullLengthInviteIsAccepted() = runBlocking {
        assertTrue(store.createInvite(invite(forMs = com.aditya.houseledger.household.INVITE_VALID_MS)))
    }

    @Test
    fun expiredInviteJoinDenied() = runBlocking {
        store.createInvite(invite(forMs = -60_000))
        signIn(guest)
        assertThrows<CloudError.InviteExpired> { store.joinHousehold(hid, code, member(guest)) }
        assertThrows<CloudError.InviteNotFound> { store.joinHousehold(hid, "ZZZZZZ", member(guest)) }
    }

    @Test
    fun ownerRemovesMemberAndRemovedMemberGetsNotAMember() = runBlocking {
        store.createInvite(invite())
        signIn(guest)
        store.joinHousehold(hid, code, member(guest))
        signIn(owner)
        store.removeMember(hid, guest.uid)
        assertEquals(listOf(owner.uid), store.readHousehold(hid)!!.members.map { it.uid })
        assertNull("the code they used must not let them back in", store.readInvite(code))
        signIn(guest)
        assertThrows<CloudError.NotAMember> { store.pullSince(hid, CloudCollection.WALLETS, 0) }
        assertThrows<CloudError.NotAMember> { store.readHousehold(hid) }
        assertThrows<CloudError.InviteNotFound> { store.joinHousehold(hid, code, member(guest)) }
    }

    @Test
    fun memberCannotRemoveOthers() = runBlocking {
        store.createInvite(invite())
        signIn(guest)
        store.joinHousehold(hid, code, member(guest))
        // Still a member, so this is a refusal and not "you were removed".
        var refused: Throwable? = null
        try { store.removeMember(hid, owner.uid) } catch (e: Exception) { refused = e }
        assertTrue("was $refused", refused != null && refused !is CloudError.NotAMember)
        assertEquals(2, store.readHousehold(hid)!!.members.size)
    }

    @Test
    fun codeCollisionReturnsFalse() = runBlocking {
        assertTrue(store.createInvite(invite()))
        assertFalse(store.createInvite(invite()))
    }

    @Test
    fun ownerRenamesAndDeletesAnInvite() = runBlocking {
        store.renameHousehold(hid, "Our flat")
        assertEquals("Our flat", store.readHousehold(hid)!!.name)
        store.createInvite(invite())
        store.deleteInvite(code)
        assertNull(store.readInvite(code))
    }
}
