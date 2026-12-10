package com.aditya.houseledger.sync

object ConflictRule {
    /** Last writer wins by `editedAt`; on a tie the larger `editedBy` wins; fully identical keeps local. */
    fun remoteWins(remoteEditedAt: Long, remoteEditedBy: String, localEditedAt: Long, localEditedBy: String): Boolean =
        remoteEditedAt > localEditedAt || (remoteEditedAt == localEditedAt && remoteEditedBy > localEditedBy)
}
