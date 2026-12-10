package com.aditya.houseledger.sync

import com.aditya.houseledger.data.*
import com.aditya.houseledger.data.entities.*
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class CloudMappingTest {
    private val hid = "h1"
    private val local = SyncMeta(editedAt = 50, editedBy = "u1", deletedAt = null, dirty = true, serverUpdatedAt = null)
    private val synced = SyncMeta(editedAt = 50, editedBy = "u1", deletedAt = null, dirty = false, serverUpdatedAt = 99)

    private val entry = EntryEntity(
        id = "e1", householdId = hid, kind = EntryKind.TRANSFER, amountPaise = 12345, walletId = "w1",
        toWalletId = "w2", categoryId = null, payee = "Raju", note = "n", occurredAt = 1000,
        occurredDate = "2026-12-10", createdBy = "u1", createdAt = 900, recurringRuleId = null,
        legacyPaymentText = "UPI", sync = local.copy(deletedAt = 77),
    )
    private val wallet = WalletEntity("w1", hid, "Cash", WalletKind.CASH, 500, 2, true, local)
    private val category = CategoryEntity("c1", hid, "Food", "x", CategoryKind.BOTH, 3, false, local)
    private val tag = TagEntity("t1", hid, "trip", local)
    private val budget = BudgetEntity("b1", hid, "c1", 100000, "2026-12", local)
    private val rule = RecurringRuleEntity(
        "r1", hid, EntryKind.EXPENSE, 999, "w1", null, "c1", "p", "n", RecurringFrequency.WEEKLY,
        null, 3, RecurringMode.ASK, "2026-12-11", true, local,
    )

    private fun doc(id: String, f: JsonObject) = RemoteDoc(id, f, 99)

    @Test
    fun everyTableRoundTrips() {
        val e = CloudMapping.entryToFields(entry, listOf("t2", "t1", "t2"))
        val (re, tags) = CloudMapping.entryFromDoc(hid, doc("e1", e))
        assertEquals(entry.copy(sync = entry.sync.copy(dirty = false, serverUpdatedAt = 99)), re)
        assertEquals(listOf("t1", "t2"), tags)
        assertEquals(wallet.copy(sync = synced), CloudMapping.walletFromDoc(hid, doc("w1", CloudMapping.walletToFields(wallet))))
        assertEquals(category.copy(sync = synced), CloudMapping.categoryFromDoc(hid, doc("c1", CloudMapping.categoryToFields(category))))
        assertEquals(tag.copy(sync = synced), CloudMapping.tagFromDoc(hid, doc("t1", CloudMapping.tagToFields(tag))))
        assertEquals(budget.copy(sync = synced), CloudMapping.budgetFromDoc(hid, doc("b1", CloudMapping.budgetToFields(budget))))
        assertEquals(rule.copy(sync = synced), CloudMapping.recurringFromDoc(hid, doc("r1", CloudMapping.recurringToFields(rule))))
    }

    @Test
    fun fieldsNeverCarryLocalColumns() {
        val all = listOf(
            CloudMapping.entryToFields(entry, listOf("t1")), CloudMapping.walletToFields(wallet),
            CloudMapping.categoryToFields(category), CloudMapping.tagToFields(tag),
            CloudMapping.budgetToFields(budget), CloudMapping.recurringToFields(rule),
        )
        for (f in all) {
            for (k in listOf("dirty", "serverUpdatedAt", "householdId", "updatedAt", "sync")) assertFalse(k in f, k)
            assertEquals(1, f["schema"]!!.jsonPrimitive.int)
            assertEquals("u1", f["editedBy"]!!.jsonPrimitive.content)
            assertEquals(50L, f["editedAt"]!!.jsonPrimitive.long)
            if (f !== all[0]) assertEquals(JsonNull, f["deletedAt"])
        }
        val e = all[0]
        assertEquals(77L, e["deletedAt"]!!.jsonPrimitive.long)
        assertEquals(JsonNull, e["categoryId"])
        assertEquals("TRANSFER", e["kind"]!!.jsonPrimitive.content)
        assertEquals(12345L, e["amountPaise"]!!.jsonPrimitive.long)
        assertEquals(listOf("t1"), e["tagIds"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val f = JsonObject(CloudMapping.walletToFields(wallet) + ("futureThing" to JsonPrimitive("x")))
        assertEquals(wallet.copy(sync = synced), CloudMapping.walletFromDoc(hid, doc("w1", f)))
    }

    @Test
    fun missingOptionalsDefaultAndMissingRequiredThrows() {
        val f = JsonObject(CloudMapping.entryToFields(entry, emptyList()) - "tagIds" - "payee" - "note" - "toWalletId")
        val (e, tags) = CloudMapping.entryFromDoc(hid, doc("e1", f))
        assertEquals(emptyList(), tags)
        assertEquals("", e.payee)
        assertNull(e.toWalletId)
        val bad = JsonObject(CloudMapping.walletToFields(wallet) - "name")
        val ex = assertFailsWith<IllegalArgumentException> { CloudMapping.walletFromDoc(hid, doc("w1", bad)) }
        assertEquals(true, ex.message!!.contains("name"))
    }
}
