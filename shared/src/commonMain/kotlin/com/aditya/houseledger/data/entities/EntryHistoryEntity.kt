package com.aditya.houseledger.data.entities

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.aditya.houseledger.data.*
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "entry_history", indices = [Index("entryId")])
data class EntryHistoryEntity(
    @PrimaryKey(autoGenerate = true) val historyId: Long = 0,
    val entryId: String,
    val reason: HistoryReason,
    val snapshotJson: String,
    val recordedAt: Long,
)
