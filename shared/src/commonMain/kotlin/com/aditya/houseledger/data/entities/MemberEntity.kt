package com.aditya.houseledger.data.entities

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.aditya.houseledger.data.*
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "members", primaryKeys = ["householdId", "uid"])
data class MemberEntity(
    val householdId: String,
    val uid: String,
    val displayName: String,
    val colour: Long,
    val role: MemberRole,
    val joinedAt: Long,
)
