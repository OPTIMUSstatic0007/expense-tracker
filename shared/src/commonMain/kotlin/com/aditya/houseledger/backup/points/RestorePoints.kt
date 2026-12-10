package com.aditya.houseledger.backup.points

interface RestorePoints {
    suspend fun create(kind: PointKind, label: String): RestorePoint
    suspend fun list(): List<RestorePoint>
    /** One scheduled point per local day: null when a healthy scheduled point already exists today. */
    suspend fun createDailyIfMissing(): RestorePoint?
    /** Applies the retention policy and returns the removed points. */
    suspend fun prune(): List<RestorePoint>
}
