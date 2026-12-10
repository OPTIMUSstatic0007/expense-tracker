package com.aditya.houseledger.backup.points

import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Lists the restore points in a folder without a database and without changing anything: used by the recovery screen
 * when the account's database cannot be opened. Unlike [RestorePointManager] it never rewrites or renames the index;
 * an unreadable index falls back to the point files themselves, which are not opened (so not integrity-checked).
 */
object RestorePointFiles {
    private val json = Json
    private val serializer = ListSerializer(RestorePoint.serializer())

    /** The points of [folder] whose file still exists, newest first. */
    fun list(folder: File): List<RestorePoint> {
        if (!folder.isDirectory) return emptyList()
        val indexed = readIndex(File(folder, "points.json")) ?: scan(folder)
        return indexed.filter { File(folder, it.fileName).isFile }.sortedByDescending { it.createdAt }
    }

    private fun readIndex(index: File): List<RestorePoint>? {
        if (!index.isFile) return null
        return try {
            index.readText().takeIf { it.isNotBlank() }?.let { json.decodeFromString(serializer, it) }
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun scan(folder: File): List<RestorePoint> = folder.listFiles().orEmpty()
        .filter { it.isFile && it.name.endsWith(".db") }
        .map {
            RestorePoint(
                id = it.name.removeSuffix(".db"), kind = PointKind.SCHEDULED, label = "found on disk",
                createdAt = it.lastModified(), fileName = it.name,
                healthy = true, sizeBytes = it.length(),
            )
        }
}
