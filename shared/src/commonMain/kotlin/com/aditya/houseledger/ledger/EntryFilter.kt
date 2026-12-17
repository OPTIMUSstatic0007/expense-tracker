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

/** The WHERE clause of a filter and its bound values (Strings and Longs). The one source for lists and totals. */
internal class EntryWhere(val sql: String, val args: List<Any>)

/**
 * The single place that turns an [EntryFilter] into SQL conditions. The result list, its pages, its day totals and its
 * grand totals all use this, so they cannot drift apart. Every user-supplied value is a bound argument, never
 * concatenated. Deleted rows are always excluded. The tag condition is a subquery, not a join, so an entry with several
 * matching tags is still one row and is never counted twice.
 */
internal fun entryWhere(filter: EntryFilter): EntryWhere {
    val where = mutableListOf("deletedAt IS NULL")
    val args = mutableListOf<Any>()

    fun inList(column: String, values: Collection<String>) {
        where += "$column IN (${values.joinToString(",") { "?" }})"
        args.addAll(values)
    }

    filter.fromDate?.let { where += "occurredDate >= ?"; args += it }
    filter.toDate?.let { where += "occurredDate <= ?"; args += it }
    if (filter.categoryIds.isNotEmpty()) inList("categoryId", filter.categoryIds)
    if (filter.walletIds.isNotEmpty()) inList("walletId", filter.walletIds)
    if (filter.kinds.isNotEmpty()) inList("kind", filter.kinds.map { it.name })
    filter.createdBy?.let { where += "createdBy = ?"; args += it }
    if (filter.tagIds.isNotEmpty()) {
        where += "id IN (SELECT entryId FROM entry_tags WHERE tagId IN (${filter.tagIds.joinToString(",") { "?" }}))"
        args.addAll(filter.tagIds)
    }
    filter.text?.trim()?.takeIf { it.isNotEmpty() }?.let {
        val p = likePattern(it)
        where += "(payee LIKE ? ESCAPE '\\' OR note LIKE ? ESCAPE '\\' OR " +
            "categoryId IN (SELECT id FROM categories WHERE name LIKE ? ESCAPE '\\'))"
        args.addAll(listOf(p, p, p))
    }
    return EntryWhere(where.joinToString(" AND "), args)
}

private fun raw(sql: String, args: List<Any>) = RoomRawQuery(sql) { stmt ->
    args.forEachIndexed { i, a ->
        when (a) {
            is Long -> stmt.bindLong(i + 1, a)
            else -> stmt.bindText(i + 1, a.toString())
        }
    }
}

/** Every match, newest first (`occurredAt DESC, id DESC`). */
fun buildEntrySearchQuery(filter: EntryFilter): RoomRawQuery {
    val w = entryWhere(filter)
    return raw("SELECT * FROM entries WHERE ${w.sql} ORDER BY occurredAt DESC, id DESC", w.args)
}

/** One keyset page of matches: rows strictly before ([beforeAt], [beforeId]) in `occurredAt DESC, id DESC` order. */
fun buildEntryPageQuery(filter: EntryFilter, beforeAt: Long, beforeId: String, limit: Int): RoomRawQuery {
    val w = entryWhere(filter)
    return raw(
        "SELECT * FROM entries WHERE ${w.sql} AND (occurredAt < ? OR (occurredAt = ? AND id < ?)) " +
            "ORDER BY occurredAt DESC, id DESC LIMIT ?",
        w.args + listOf(beforeAt, beforeAt, beforeId, limit.toLong()),
    )
}

/** Spent (expenses) and added (income) over every match; transfers and adjustments are not counted. */
fun buildEntryTotalsQuery(filter: EntryFilter): RoomRawQuery {
    val w = entryWhere(filter)
    return raw(
        "SELECT COALESCE(SUM(CASE WHEN kind = 'EXPENSE' THEN amountPaise ELSE 0 END), 0) AS spentPaise, " +
            "COALESCE(SUM(CASE WHEN kind = 'INCOME' THEN amountPaise ELSE 0 END), 0) AS addedPaise " +
            "FROM entries WHERE ${w.sql}",
        w.args,
    )
}

/** Spent and added per day, over every match of those [dates]. */
fun buildEntryDayTotalsQuery(filter: EntryFilter, dates: List<String>): RoomRawQuery {
    val w = entryWhere(filter)
    return raw(
        "SELECT occurredDate AS date, " +
            "COALESCE(SUM(CASE WHEN kind = 'EXPENSE' THEN amountPaise ELSE 0 END), 0) AS spentPaise, " +
            "COALESCE(SUM(CASE WHEN kind = 'INCOME' THEN amountPaise ELSE 0 END), 0) AS addedPaise " +
            "FROM entries WHERE ${w.sql} AND occurredDate IN (${dates.joinToString(",") { "?" }}) GROUP BY occurredDate",
        w.args + dates,
    )
}
