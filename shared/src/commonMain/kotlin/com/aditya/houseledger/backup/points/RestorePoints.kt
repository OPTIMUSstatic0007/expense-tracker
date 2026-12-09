package com.aditya.houseledger.backup.points

interface RestorePoints {
    suspend fun create(kind: PointKind, label: String): RestorePoint
    suspend fun list(): List<RestorePoint>
}
