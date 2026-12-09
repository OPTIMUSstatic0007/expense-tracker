package com.aditya.houseledger.ledger

import androidx.room.RoomRawQuery
import com.aditya.houseledger.data.EntryKind

data class EntryFilter(
    val fromDate: String? = null,
    val toDate: String? = null,
    val categoryIds: Set<String> = emptySet(),
    val walletIds: Set<String> = emptySet(),
    val tagIds: Set<String> = emptySet(),
    val kinds: Set<EntryKind> = emptySet(),
    val createdBy: String? = null,
    val text: String? = null,
)

private const val LIKE_ESCAPE = '\\'

/** Escapes LIKE wildcards (and the escape char itself) so user text is matched literally. */
private fun likePattern(text: String): String =
    buildString {
        append('%')
        text.forEach { c ->
            if (c == '%' || c == '_' || c == LIKE_ESCAPE) append(LIKE_ESCAPE)
            append(c)
        }
        append('%')
    }

/**
 * Builds the search over the whole entries table. The SQL text is constant per filter shape; every
 * user-supplied value is a bound argument, never concatenated. Deleted rows are always excluded.
 */
fun buildEntrySearchQuery(filter: EntryFilter): RoomRawQuery {
    val where = mutableListOf("deletedAt IS NULL")
    val args = mutableListOf<String>()

    fun inList(column: String, values: Collection<String>) {
        where += "$column IN (${values.joinToString(",") { "?" }})"
        args += values
    }

    filter.fromDate?.let { where += "occurredDate >= ?"; args += it }
    filter.toDate?.let { where += "occurredDate <= ?"; args += it }
    if (filter.categoryIds.isNotEmpty()) inList("categoryId", filter.categoryIds)
    if (filter.walletIds.isNotEmpty()) inList("walletId", filter.walletIds)
    if (filter.kinds.isNotEmpty()) inList("kind", filter.kinds.map { it.name })
    filter.createdBy?.let { where += "createdBy = ?"; args += it }
    if (filter.tagIds.isNotEmpty()) {
        where += "id IN (SELECT entryId FROM entry_tags WHERE tagId IN (${filter.tagIds.joinToString(",") { "?" }}))"
        args += filter.tagIds
    }
    filter.text?.trim()?.takeIf { it.isNotEmpty() }?.let {
        val p = likePattern(it)
        where += "(payee LIKE ? ESCAPE '\\' OR note LIKE ? ESCAPE '\\' OR " +
            "categoryId IN (SELECT id FROM categories WHERE name LIKE ? ESCAPE '\\'))"
        args += listOf(p, p, p)
    }

    val sql = "SELECT * FROM entries WHERE ${where.joinToString(" AND ")} ORDER BY occurredAt DESC, id DESC"
    return RoomRawQuery(sql) { stmt -> args.forEachIndexed { i, a -> stmt.bindText(i + 1, a) } }
}
