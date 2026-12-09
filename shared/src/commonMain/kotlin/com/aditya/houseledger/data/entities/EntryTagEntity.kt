package com.aditya.houseledger.data.entities

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.aditya.houseledger.data.*
import kotlinx.serialization.Serializable

/**
 * Local projection of an entry's tag set. Not synced on its own: in the cloud the tags travel inside the
 * entry document (tagIds); changing an entry's tags is an edit of the entry (dirty + history), so replacing
 * these rows is not a hard delete of a synced row.
 */
@Serializable
@Entity(tableName = "entry_tags", primaryKeys = ["entryId", "tagId"], indices = [Index("tagId")])
data class EntryTagEntity(
    val entryId: String,
    val tagId: String,
)
