package com.aditya.houseledger.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.aditya.houseledger.data.entities.EntryHistoryEntity
import kotlinx.coroutines.flow.Flow

/** History is append-only: rows are never updated; the only removal is retention pruning of old rows. */
@Dao
interface EntryHistoryDao {
    @Insert suspend fun insert(row: EntryHistoryEntity): Long
    @Query("SELECT * FROM entry_history WHERE historyId = :historyId") suspend fun getById(historyId: Long): EntryHistoryEntity?
    @Query("SELECT * FROM entry_history") fun observeAll(): Flow<List<EntryHistoryEntity>>
    @Query("SELECT * FROM entry_history WHERE entryId = :entryId ORDER BY historyId") suspend fun getByEntry(entryId: String): List<EntryHistoryEntity>
    /** Versions that lost a conflict (another phone's edit won, or a re-import met a newer local edit), newest first. */
    @Query("SELECT * FROM entry_history WHERE reason IN ('REMOTE_OVERWRITE', 'IMPORT_CLASH') ORDER BY historyId DESC LIMIT :limit")
    fun observeLostConflicts(limit: Int): Flow<List<EntryHistoryEntity>>
    @Query("DELETE FROM entry_history WHERE recordedAt < :cutoff") suspend fun deleteRecordedBefore(cutoff: Long)
}
