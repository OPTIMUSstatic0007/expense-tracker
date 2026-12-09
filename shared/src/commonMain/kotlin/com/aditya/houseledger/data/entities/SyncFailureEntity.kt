package com.aditya.houseledger.data.entities

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.aditya.houseledger.data.*
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "sync_failures", primaryKeys = ["tableName", "rowId"])
data class SyncFailureEntity(
    val tableName: String,
    val rowId: String,
    val error: String,
    val attempts: Int,
    val lastAttemptAt: Long,
    val nextAttemptAt: Long,
)
