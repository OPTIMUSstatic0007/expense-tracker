package com.aditya.houseledger.backup.points

import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.SqliteFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Restore points: full, self-consistent copies of the database (`VACUUM INTO`, so WAL contents are included),
 * listed in `points.json`. A point is written to a `.tmp` file, integrity-checked, renamed, and only then indexed.
 */
class RestorePointManager(
    private val db: HouseLedgerDatabase,
    @Suppress("unused") private val factory: DatabaseFactory,
    private val dir: String,
    private val clock: Clock,
    private val ids: IdGenerator,
    private val zone: TimeZone,
    private val vacuum: (HouseLedgerDatabase, String) -> Unit = SqliteFiles::vacuumInto,
) : RestorePoints {
    private val lock = Mutex()
    private val json = Json { prettyPrint = true }
    private val serializer = ListSerializer(RestorePoint.serializer())
    private val folder get() = File(dir)
    private val indexFile get() = File(folder, "points.json")

    override suspend fun create(kind: PointKind, label: String): RestorePoint = lock.withLock {
        withContext(Dispatchers.IO) {
            folder.mkdirs()
            val existing = readIndex()
            val id = ids.newId()
            val fileName = "$id.db"
            val tmp = File(folder, "$fileName.tmp")
            val target = File(folder, fileName)
            try {
                tmp.delete()
                vacuum(db, tmp.path)
                val healthy = SqliteFiles.integrityOk(tmp.path)
                SqliteFiles.atomicRename(tmp, target)
                val point = RestorePoint(id, kind, label, clock.nowMs(), fileName, healthy, target.length())
                try {
                    writeIndex(existing + point)
                } catch (e: Throwable) {
                    target.delete() // never leave an unlisted file behind
                    throw e
                }
                point
            } finally {
                tmp.delete()
            }
        }
    }

    /** One scheduled point per local day: null when a healthy scheduled point already exists today. */
    @OptIn(ExperimentalTime::class)
    suspend fun createDailyIfMissing(): RestorePoint? {
        fun day(ms: Long) = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone).date
        val today = day(clock.nowMs())
        val has = list().any { it.kind == PointKind.SCHEDULED && it.healthy && day(it.createdAt) == today }
        return if (has) null else create(PointKind.SCHEDULED, "daily")
    }

    override suspend fun list(): List<RestorePoint> = lock.withLock {
        withContext(Dispatchers.IO) { readIndex().sortedByDescending { it.createdAt } }
    }

    /** Applies the retention policy, deleting files and rewriting the index. Returns the removed points. */
    suspend fun prune(): List<RestorePoint> = lock.withLock {
        withContext(Dispatchers.IO) {
            val all = readIndex()
            val keep = RestorePointPolicy.idsToKeep(all, clock.nowMs(), zone)
            val removed = all.filter { it.id !in keep }
            if (removed.isNotEmpty()) {
                writeIndex(all.filter { it.id in keep }) // index first: a crash leaves orphan files, never dangling entries
                removed.forEach { File(folder, it.fileName).delete() }
            }
            removed
        }
    }

    private fun readIndex(): List<RestorePoint> {
        if (!indexFile.exists()) return emptyList()
        return json.decodeFromString(serializer, indexFile.readText())
    }

    private fun writeIndex(points: List<RestorePoint>) {
        val tmp = File(folder, "points.json.tmp")
        try {
            tmp.writeText(json.encodeToString(serializer, points))
            SqliteFiles.atomicRename(tmp, indexFile)
        } finally {
            tmp.delete()
        }
    }
}
