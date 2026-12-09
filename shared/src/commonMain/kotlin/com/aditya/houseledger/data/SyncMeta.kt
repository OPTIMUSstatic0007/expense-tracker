package com.aditya.houseledger.data

import kotlinx.serialization.Serializable

/** Sync bookkeeping embedded (no column prefix) into every synced table. */
@Serializable
data class SyncMeta(
    val editedAt: Long,
    val editedBy: String,
    val deletedAt: Long? = null,
    val dirty: Boolean = true,
    val serverUpdatedAt: Long? = null,
)
