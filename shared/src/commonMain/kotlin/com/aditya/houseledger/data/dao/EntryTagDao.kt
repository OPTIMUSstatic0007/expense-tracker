package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.aditya.houseledger.data.entities.EntryTagEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface EntryTagDao {
    @Insert suspend fun insert(row: EntryTagEntity)
    @Upsert suspend fun upsert(row: EntryTagEntity)
    @Query("SELECT * FROM entry_tags WHERE entryId = :entryId AND tagId = :tagId") suspend fun getById(entryId: String, tagId: String): EntryTagEntity?
    @Query("SELECT * FROM entry_tags") fun observeAll(): Flow<List<EntryTagEntity>>
    @Query("SELECT * FROM entry_tags") suspend fun getAll(): List<EntryTagEntity>
    @Query("SELECT * FROM entry_tags WHERE entryId = :entryId") suspend fun getByEntry(entryId: String): List<EntryTagEntity>
    @Query("SELECT entryId FROM entry_tags WHERE tagId = :tagId") suspend fun entryIdsOf(tagId: String): List<String>
    /** Live entries per tag; a tag without any is absent. */
    @Query("SELECT t.tagId AS tagId, COUNT(*) AS uses FROM entry_tags t JOIN entries e ON e.id = t.entryId WHERE e.deletedAt IS NULL GROUP BY t.tagId")
    fun observeUses(): Flow<List<TagUse>>
    @Query("DELETE FROM entry_tags WHERE entryId = :entryId") suspend fun deleteByEntry(entryId: String)
}

data class TagUse(val tagId: String, val uses: Int)
