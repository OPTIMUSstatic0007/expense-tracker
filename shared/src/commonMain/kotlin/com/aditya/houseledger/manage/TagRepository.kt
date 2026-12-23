package com.aditya.houseledger.manage

import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.entities.TagEntity
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.session.AccountSession

/** Renames tags. Tags are created by the add sheet and the CSV import. */
class TagRepository(private val session: AccountSession) {
    private val db get() = session.db

    /**
     * Renames the tag, or merges it into another live tag of that name: every entry of the old tag gets the other one
     * (an edit, with history) and the old tag is soft-deleted. All or nothing. Returns true when tags were merged.
     */
    suspend fun rename(id: String, newName: String): Boolean = db.writeTx {
        val tag = db.tagDao().getById(id)?.takeIf { it.sync.deletedAt == null } ?: throw InvalidEntry("That tag no longer exists.")
        val name = TagNames.normalise(newName) ?: throw InvalidEntry("Use letters or numbers in the tag name.")
        val other = db.tagDao().getAll().filter { it.id != id && it.sync.deletedAt == null && TagNames.same(it.name, name) }.minByOrNull { it.id }
        if (other == null) {
            if (name != tag.name) db.tagDao().upsert(tag.edited(name = name))
            return@writeTx false
        }
        for (entryId in db.entryTagDao().entryIdsOf(id)) {
            val entry = db.entryDao().getById(entryId) ?: continue
            val tags = db.entryTagDao().getByEntry(entryId).map { if (it.tagId == id) other.id else it.tagId }.distinct()
            // Deleted entries too: undoing the delete must not bring back a tag that is gone.
            session.entries.upsertAsLocalEdit(entry, HistoryReason.EDIT, tagIds = tags)
        }
        db.tagDao().upsert(tag.edited(deletedAt = session.clock.nowMs()))
        true
    }

    private fun TagEntity.edited(name: String = this.name, deletedAt: Long? = null) =
        copy(name = name, sync = sync.copy(editedAt = session.clock.nowMs(), editedBy = session.user.uid, deletedAt = deletedAt, dirty = true))
}
