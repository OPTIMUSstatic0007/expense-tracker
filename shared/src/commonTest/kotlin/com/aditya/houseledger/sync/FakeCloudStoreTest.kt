package com.aditya.houseledger.sync

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class FakeCloudStoreTest {
    private var now = 1000L
    private val store = FakeCloudStore { now }
    private fun f(editedAt: Long, by: String, deletedAt: Long? = null) = buildJsonObject {
        put("editedAt", editedAt); put("editedBy", by); put("deletedAt", deletedAt)
    }
    private val rule = { r: RemoteDoc -> ConflictRule.remoteWins(r.fields["editedAt"]!!.jsonPrimitive.long, r.fields["editedBy"]!!.jsonPrimitive.content, 100, "a") }

    @Test
    fun fakePushHonoursRemoteWins() = runTest {
        val first = store.push("h", CloudCollection.TAGS, "t", f(100, "a")) { false }
        assertIs<PushOutcome.Written>(first)
        // remote (100,a) vs local (100,a): remote does not win
        assertIs<PushOutcome.Written>(store.push("h", CloudCollection.TAGS, "t", f(100, "a"), rule))
        store.setRemote("h", CloudCollection.TAGS, RemoteDoc("t", f(300, "z"), null))
        val lost = store.push("h", CloudCollection.TAGS, "t", f(100, "a"), rule)
        assertIs<PushOutcome.RemoteWon>(lost)
        assertEquals(300L, lost.remote.fields["editedAt"]!!.jsonPrimitive.long)
        assertEquals(2, store.writes.size)
    }

    @Test
    fun failNextThrowsOnce() = runTest {
        store.failNext(CloudCollection.TAGS, "t", IllegalStateException("boom"))
        assertFailsWith<IllegalStateException> { store.push("h", CloudCollection.TAGS, "t", f(1, "a")) { false } }
        assertIs<PushOutcome.Written>(store.push("h", CloudCollection.TAGS, "t", f(1, "a")) { false })
    }

    @Test
    fun fakePullIncludesTombstonesInOrder() = runTest {
        store.push("h", CloudCollection.ENTRIES, "a", f(1, "u")) { false }
        store.push("h", CloudCollection.ENTRIES, "b", f(2, "u", deletedAt = 5)) { false }
        store.push("h", CloudCollection.ENTRIES, "c", f(3, "u")) { false }
        store.push("h", CloudCollection.ENTRIES, "a", f(4, "u")) { false }
        val all = store.pullSince("h", CloudCollection.ENTRIES, 0)
        assertEquals(listOf("b", "c", "a"), all.map { it.id })
        assertEquals(all.map { it.updatedAtMs }.sortedBy { it }, all.map { it.updatedAtMs })
        val since = store.pullSince("h", CloudCollection.ENTRIES, all[1].updatedAtMs!!)
        assertEquals(listOf("a"), since.map { it.id })
        assertEquals(2, store.countLive("h", CloudCollection.ENTRIES))
        assertEquals(false, all.first().fields.containsKey("updatedAt"))
    }
}
