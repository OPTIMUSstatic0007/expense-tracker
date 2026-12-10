package com.aditya.houseledger.android.cloud

import com.aditya.houseledger.sync.RemoteDoc
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.DocumentSnapshot.ServerTimestampBehavior
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Converts between the sync engine's JSON documents and the plain maps the Firestore SDK reads and writes. */
internal object FirestoreJson {
    /** Whole numbers become [Long]; objects, arrays and nulls map to Map, List and null. */
    fun toMap(o: JsonObject): Map<String, Any?> = o.mapValues { (_, v) -> toValue(v) }

    private fun toValue(e: JsonElement): Any? = when (e) {
        is JsonNull -> null
        is JsonObject -> toMap(e)
        is JsonArray -> e.map { toValue(it) }
        is JsonPrimitive -> when {
            e.isString -> e.content
            e.content == "true" -> true
            e.content == "false" -> false
            else -> e.content.toLongOrNull() ?: e.content.toDouble()
        }
    }

    private fun fromValue(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is String -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        is Int -> JsonPrimitive(v.toLong())
        is Long -> JsonPrimitive(v)
        is Double -> if (v % 1.0 == 0.0 && v >= Long.MIN_VALUE && v <= Long.MAX_VALUE) JsonPrimitive(v.toLong()) else JsonPrimitive(v)
        is Float -> fromValue(v.toDouble())
        is Number -> JsonPrimitive(v.toLong())
        is Timestamp -> JsonPrimitive(millis(v))
        is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to fromValue(x) })
        is Iterable<*> -> JsonArray(v.map { fromValue(it) })
        else -> JsonPrimitive(v.toString())
    }

    fun millis(t: Timestamp): Long = t.seconds * 1000 + t.nanoseconds / 1_000_000

    /** `updatedAt` leaves [RemoteDoc.fields] and becomes [RemoteDoc.updatedAtMs]. */
    fun fromSnapshot(s: DocumentSnapshot): RemoteDoc {
        val data = s.getData(ServerTimestampBehavior.ESTIMATE).orEmpty()
        val updated = data["updatedAt"] as? Timestamp
        val fields = JsonObject(data.filterKeys { it != "updatedAt" }.mapValues { (_, v) -> fromValue(v) })
        return RemoteDoc(s.id, fields, updated?.let { millis(it) })
    }

    fun long(v: Any?): Long? = (fromValue(v) as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.toLong()
    fun double(v: Any?): Double? = (v as? Number)?.toDouble()
}
