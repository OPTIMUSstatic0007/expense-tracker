package com.aditya.houseledger.sync

import com.aditya.houseledger.data.*
import com.aditya.houseledger.data.entities.*
import kotlinx.serialization.json.*

/**
 * Firestore document shape v1 (frozen). Field names equal entity property names; `sync` is flattened to
 * `editedAt`/`editedBy`/`deletedAt`; money and times are integers, enums are their `name`, nullable fields are
 * written as explicit nulls. `householdId`, `dirty`, `serverUpdatedAt` and `updatedAt` are never in [RemoteDoc.fields].
 * Reading ignores unknown fields, defaults missing optional ones, and throws [IllegalArgumentException] naming a
 * missing required one.
 */
object CloudMapping {
    const val SCHEMA = 1

    private fun obj(sync: SyncMeta, build: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        build()
        put("editedAt", sync.editedAt)
        put("editedBy", sync.editedBy)
        put("deletedAt", sync.deletedAt)
        put("schema", SCHEMA)
    }

    fun entryToFields(e: EntryEntity, tagIds: List<String>): JsonObject = obj(e.sync) {
        put("kind", e.kind.name); put("amountPaise", e.amountPaise); put("walletId", e.walletId)
        put("toWalletId", e.toWalletId); put("categoryId", e.categoryId); put("payee", e.payee); put("note", e.note)
        put("occurredAt", e.occurredAt); put("occurredDate", e.occurredDate); put("createdBy", e.createdBy)
        put("createdAt", e.createdAt); put("recurringRuleId", e.recurringRuleId)
        put("legacyPaymentText", e.legacyPaymentText)
        put("tagIds", JsonArray(tagIds.distinct().sorted().map { JsonPrimitive(it) }))
    }

    fun entryFromDoc(hid: String, doc: RemoteDoc): Pair<EntryEntity, List<String>> {
        val f = doc.fields
        val entry = EntryEntity(
            id = doc.id, householdId = hid,
            kind = f.enum<EntryKind>("kind"), amountPaise = f.long("amountPaise"), walletId = f.string("walletId"),
            toWalletId = f.stringOrNull("toWalletId"), categoryId = f.stringOrNull("categoryId"),
            payee = f.stringOrNull("payee") ?: "", note = f.stringOrNull("note") ?: "",
            occurredAt = f.long("occurredAt"), occurredDate = f.string("occurredDate"),
            createdBy = f.string("createdBy"), createdAt = f.long("createdAt"),
            recurringRuleId = f.stringOrNull("recurringRuleId"), legacyPaymentText = f.stringOrNull("legacyPaymentText"),
            sync = f.sync(doc),
        )
        val tags = (f["tagIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.distinct().sorted()
        return entry to tags
    }

    fun walletToFields(w: WalletEntity): JsonObject = obj(w.sync) {
        put("name", w.name); put("kind", w.kind.name); put("openingBalancePaise", w.openingBalancePaise)
        put("sortOrder", w.sortOrder); put("archived", w.archived)
    }

    fun walletFromDoc(hid: String, doc: RemoteDoc): WalletEntity = doc.fields.let { f ->
        WalletEntity(
            id = doc.id, householdId = hid, name = f.string("name"), kind = f.enum<WalletKind>("kind"),
            openingBalancePaise = f.longOrNull("openingBalancePaise") ?: 0, sortOrder = f.int("sortOrder"),
            archived = f.boolOrNull("archived") ?: false, sync = f.sync(doc),
        )
    }

    fun categoryToFields(c: CategoryEntity): JsonObject = obj(c.sync) {
        put("name", c.name); put("emoji", c.emoji); put("kind", c.kind.name)
        put("sortOrder", c.sortOrder); put("archived", c.archived)
    }

    fun categoryFromDoc(hid: String, doc: RemoteDoc): CategoryEntity = doc.fields.let { f ->
        CategoryEntity(
            id = doc.id, householdId = hid, name = f.string("name"), emoji = f.stringOrNull("emoji") ?: "",
            kind = f.enum<CategoryKind>("kind"), sortOrder = f.int("sortOrder"),
            archived = f.boolOrNull("archived") ?: false, sync = f.sync(doc),
        )
    }

    fun tagToFields(t: TagEntity): JsonObject = obj(t.sync) { put("name", t.name) }

    fun tagFromDoc(hid: String, doc: RemoteDoc): TagEntity =
        TagEntity(id = doc.id, householdId = hid, name = doc.fields.string("name"), sync = doc.fields.sync(doc))

    fun budgetToFields(b: BudgetEntity): JsonObject = obj(b.sync) {
        put("categoryId", b.categoryId); put("monthlyLimitPaise", b.monthlyLimitPaise); put("startMonth", b.startMonth)
    }

    fun budgetFromDoc(hid: String, doc: RemoteDoc): BudgetEntity = doc.fields.let { f ->
        BudgetEntity(
            id = doc.id, householdId = hid, categoryId = f.string("categoryId"),
            monthlyLimitPaise = f.long("monthlyLimitPaise"), startMonth = f.string("startMonth"), sync = f.sync(doc),
        )
    }

    fun recurringToFields(r: RecurringRuleEntity): JsonObject = obj(r.sync) {
        put("kind", r.kind.name); put("amountPaise", r.amountPaise); put("walletId", r.walletId)
        put("toWalletId", r.toWalletId); put("categoryId", r.categoryId); put("payee", r.payee); put("note", r.note)
        put("frequency", r.frequency.name); put("dayOfMonth", r.dayOfMonth); put("dayOfWeek", r.dayOfWeek)
        put("mode", r.mode.name); put("nextDueDate", r.nextDueDate); put("active", r.active)
    }

    fun recurringFromDoc(hid: String, doc: RemoteDoc): RecurringRuleEntity = doc.fields.let { f ->
        RecurringRuleEntity(
            id = doc.id, householdId = hid, kind = f.enum<EntryKind>("kind"), amountPaise = f.long("amountPaise"),
            walletId = f.string("walletId"), toWalletId = f.stringOrNull("toWalletId"),
            categoryId = f.stringOrNull("categoryId"), payee = f.stringOrNull("payee") ?: "",
            note = f.stringOrNull("note") ?: "", frequency = f.enum<RecurringFrequency>("frequency"),
            dayOfMonth = f.longOrNull("dayOfMonth")?.toInt(), dayOfWeek = f.longOrNull("dayOfWeek")?.toInt(),
            mode = f.enum<RecurringMode>("mode"), nextDueDate = f.string("nextDueDate"),
            active = f.boolOrNull("active") ?: true, sync = f.sync(doc),
        )
    }

    private fun JsonObject.sync(doc: RemoteDoc) = SyncMeta(
        editedAt = long("editedAt"), editedBy = string("editedBy"), deletedAt = longOrNull("deletedAt"),
        dirty = false, serverUpdatedAt = doc.updatedAtMs,
    )

    private fun JsonObject.prim(name: String): JsonPrimitive? = (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }
    private fun JsonObject.string(name: String): String =
        prim(name)?.content ?: throw IllegalArgumentException("Missing required field '$name'")
    private fun JsonObject.stringOrNull(name: String): String? = prim(name)?.content
    private fun JsonObject.longOrNull(name: String): Long? = prim(name)?.let {
        it.longOrNull ?: throw IllegalArgumentException("Field '$name' is not an integer")
    }
    private fun JsonObject.long(name: String): Long =
        longOrNull(name) ?: throw IllegalArgumentException("Missing required field '$name'")
    private fun JsonObject.int(name: String): Int = long(name).toInt()
    private fun JsonObject.boolOrNull(name: String): Boolean? = prim(name)?.booleanOrNull
    private inline fun <reified E : Enum<E>> JsonObject.enum(name: String): E {
        val s = string(name)
        return enumValues<E>().firstOrNull { it.name == s }
            ?: throw IllegalArgumentException("Unknown value '$s' for field '$name'")
    }
}
