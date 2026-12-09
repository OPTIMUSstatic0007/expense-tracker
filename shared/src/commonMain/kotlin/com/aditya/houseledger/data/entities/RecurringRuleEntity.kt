package com.aditya.houseledger.data.entities

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.aditya.houseledger.data.*
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "recurring_rules")
data class RecurringRuleEntity(
    @PrimaryKey val id: String,
    val householdId: String,
    val kind: EntryKind,
    val amountPaise: Long,
    val walletId: String,
    val toWalletId: String?,
    val categoryId: String?,
    val payee: String,
    val note: String,
    val frequency: RecurringFrequency,
    val dayOfMonth: Int?,
    val dayOfWeek: Int?,
    val mode: RecurringMode,
    val nextDueDate: String,
    val active: Boolean,
    @Embedded val sync: SyncMeta,
)
