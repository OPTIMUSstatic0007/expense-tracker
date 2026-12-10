package com.aditya.houseledger.legacy

/** One transaction of the old app's Firestore store, as read by the Plan 2 reader. [amount] is in rupees. */
data class LegacyTransaction(
    val id: String,
    val amount: Double,
    val type: String,
    val category: String,
    val note: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deleted: Boolean,
)
