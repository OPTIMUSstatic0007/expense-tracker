package com.aditya.houseledger.data.entities

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.aditya.houseledger.data.*
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "budgets")
data class BudgetEntity(
    @PrimaryKey val id: String,
    val householdId: String,
    val categoryId: String,
    val monthlyLimitPaise: Long,
    val startMonth: String,
    @Embedded val sync: SyncMeta,
)
