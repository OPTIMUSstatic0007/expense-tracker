package com.aditya.houseledger.data.entities

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.aditya.houseledger.data.*
import kotlinx.serialization.Serializable

@Serializable
@Entity(
    tableName = "entries",
    indices = [
        Index("occurredDate"),
        Index("deletedAt"),
        Index("dirty"),
        Index("walletId"),
        Index("categoryId"),
    ],
)
data class EntryEntity(
    @PrimaryKey val id: String,
    val householdId: String,
    val kind: EntryKind,
    val amountPaise: Long,
    val walletId: String,
    val toWalletId: String?,
    val categoryId: String?,
    val payee: String = "",
    val note: String = "",
    val occurredAt: Long,
    val occurredDate: String,
    val createdBy: String,
    val createdAt: Long,
    val recurringRuleId: String?,
    val legacyPaymentText: String?,
    @Embedded val sync: SyncMeta,
)
