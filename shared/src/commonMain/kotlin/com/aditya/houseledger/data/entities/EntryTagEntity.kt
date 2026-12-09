package com.aditya.houseledger.data.entities

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.aditya.houseledger.data.*
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "entry_tags", primaryKeys = ["entryId", "tagId"])
data class EntryTagEntity(
    val entryId: String,
    val tagId: String,
)
