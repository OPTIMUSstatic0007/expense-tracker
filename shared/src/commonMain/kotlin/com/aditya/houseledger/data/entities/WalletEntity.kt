package com.aditya.houseledger.data.entities

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.aditya.houseledger.data.*
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "wallets")
data class WalletEntity(
    @PrimaryKey val id: String,
    val householdId: String,
    val name: String,
    val kind: WalletKind,
    val openingBalancePaise: Long = 0,
    val sortOrder: Int,
    val archived: Boolean = false,
    @Embedded val sync: SyncMeta,
)
