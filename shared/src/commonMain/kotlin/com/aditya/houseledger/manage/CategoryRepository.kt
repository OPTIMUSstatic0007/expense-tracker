package com.aditya.houseledger.manage

import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.legacy.DEFAULT_NEW_CATEGORY_EMOJI
import com.aditya.houseledger.session.AccountSession

const val MAX_CATEGORY_NAME = 40
const val MAX_CATEGORY_EMOJI = 16

/** What the user fills in for a category. */
data class CategoryDraft(val name: String = "", val emoji: String = "", val kind: CategoryKind = CategoryKind.BOTH)

/**
 * Adds and changes the user's own categories. Nothing is ever deleted: a hidden (archived) category stays on its old
 * entries and is only left out of the add sheet. Every write is marked dirty, so it syncs like an entry.
 * A name that can't be used throws [InvalidEntry] with a sentence for the user.
 */
class CategoryRepository(private val session: AccountSession) {
    private val db get() = session.db

    suspend fun add(draft: CategoryDraft): String = db.writeTx {
        val name = checkedName(draft.name, exceptId = null)
        val household = db.householdDao().firstId() ?: error("No household yet")
        val row = CategoryEntity(
            session.ids.newId(), household, name, checkedEmoji(draft.emoji), draft.kind,
            sortOrder = (db.categoryDao().getAll().maxOfOrNull { it.sortOrder } ?: -1) + 1, archived = false,
            sync = SyncMeta(editedAt = session.clock.nowMs(), editedBy = session.user.uid, dirty = true),
        )
        db.categoryDao().insert(row)
        row.id
    }

    suspend fun update(id: String, draft: CategoryDraft) = change(id) {
        it.copy(name = checkedName(draft.name, exceptId = id), emoji = checkedEmoji(draft.emoji), kind = draft.kind)
    }

    /** Leaves the category out of the add sheet. Its entries keep it. */
    suspend fun archive(id: String) = change(id) { it.copy(archived = true) }

    suspend fun unarchive(id: String) = change(id) { it.copy(archived = false) }

    /** Swaps the category with its neighbour in the shown list. Does nothing at either end. */
    suspend fun move(id: String, up: Boolean) = db.writeTx {
        val shown = db.categoryDao().getAll().filter { it.sync.deletedAt == null && !it.archived }
            .sortedWith(compareBy({ it.sortOrder }, { it.id })).map { it.id }
        val order = moved(shown, id, up) ?: return@writeTx
        order.forEachIndexed { i, category -> change(category) { it.copy(sortOrder = i) } }
    }

    private suspend fun change(id: String, edit: suspend (CategoryEntity) -> CategoryEntity) = db.writeTx {
        val old = db.categoryDao().getById(id)?.takeIf { it.sync.deletedAt == null }
            ?: throw InvalidEntry("That category no longer exists.")
        val new = edit(old)
        if (new != old) {
            db.categoryDao().upsert(
                new.copy(sync = old.sync.copy(editedAt = session.clock.nowMs(), editedBy = session.user.uid, dirty = true)),
            )
        }
    }

    private suspend fun checkedName(raw: String, exceptId: String?): String {
        val name = raw.trim().replace(Regex("\\s+"), " ")
        if (name.isEmpty()) throw InvalidEntry("Give the category a name.")
        if (name.length > MAX_CATEGORY_NAME) throw InvalidEntry("Use a shorter name, up to $MAX_CATEGORY_NAME letters.")
        val same = db.categoryDao().getAll()
            .firstOrNull { it.id != exceptId && it.sync.deletedAt == null && it.name.trim().equals(name, ignoreCase = true) }
        if (same != null) {
            throw InvalidEntry(
                if (same.archived) "You have a hidden category called ${same.name}. Show it again in More, Categories."
                else "You already have a category called ${same.name}.",
            )
        }
        return name
    }

    private fun checkedEmoji(raw: String) = raw.trim().take(MAX_CATEGORY_EMOJI).ifEmpty { DEFAULT_NEW_CATEGORY_EMOJI }
}
