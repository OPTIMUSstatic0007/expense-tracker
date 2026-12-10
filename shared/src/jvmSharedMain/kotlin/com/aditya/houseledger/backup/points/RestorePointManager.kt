package com.aditya.houseledger.backup.points

import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.backup.snapshot.BackupSnapshot
import com.aditya.houseledger.backup.snapshot.SnapshotExporter
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.configured
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.SqliteFiles
import com.aditya.houseledger.entries.InWriteTx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Restore points: full, self-consistent copies of the database (`VACUUM INTO`, so WAL contents are included),
 * listed in `points.json`. A point is written to a `.tmp` file, integrity-checked, renamed, and only then indexed.
 */
class RestorePointManager(
    private val db: HouseLedgerDatabase,
    private val factory: DatabaseFactory,
    private val dir: String,
    private val clock: Clock,
    private val ids: IdGenerator,
    private val zone: TimeZone,
    private val vacuum: suspend (HouseLedgerDatabase, String) -> Unit = SqliteFiles::vacuumInto,
) : RestorePoints {
    private val lock = lockFor(dir)
    private val json = Json { prettyPrint = true }
    private val serializer = ListSerializer(RestorePoint.serializer())
    private val folder get() = File(dir)
    private val indexFile get() = File(folder, "points.json")

    override suspend fun create(kind: PointKind, label: String): RestorePoint {
        // VACUUM cannot run inside a transaction, and the writer connection is held by it: fail fast, not deadlock.
        check(coroutineContext[InWriteTx] == null) { "restore point inside a transaction" }
        return lock.withLock { createUnderLock(kind, label) }
    }

    private suspend fun createUnderLock(kind: PointKind, label: String): RestorePoint =
        withContext(Dispatchers.IO) { createLocked(kind, label) }

    private suspend fun createLocked(kind: PointKind, label: String): RestorePoint {
        run {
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
                SqliteFiles.durableRename(tmp, target)
                val point = RestorePoint(id, kind, label, clock.nowMs(), fileName, healthy, target.length())
                try {
                    writeIndex(existing + point)
                } catch (e: Throwable) {
                    target.delete() // never leave an unlisted file behind
                    throw e
                }
                return point
            } finally {
                tmp.delete()
            }
        }
    }

    /** One scheduled point per local day: null when a healthy scheduled point already exists today. */
    @OptIn(ExperimentalTime::class)
    override suspend fun createDailyIfMissing(): RestorePoint? = lock.withLock {
        withContext(Dispatchers.IO) {
            fun day(ms: Long) = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone).date
            val today = day(clock.nowMs())
            val has = readIndex().any { it.kind == PointKind.SCHEDULED && it.healthy && day(it.createdAt) == today }
            if (has) null else createLocked(PointKind.SCHEDULED, "daily")
        }
    }

    override suspend fun list(): List<RestorePoint> = lock.withLock {
        withContext(Dispatchers.IO) { readIndex().sortedByDescending { it.createdAt } }
    }

    /** Applies the retention policy, deleting files and rewriting the index. Returns the removed points. */
    override suspend fun prune(): List<RestorePoint> = lock.withLock {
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

    /**
     * Reads a point as a [BackupSnapshot]. The point file is never opened by Room (that could migrate it or create
     * -wal/-shm beside it): a private copy is opened instead and deleted afterwards.
     */
    suspend fun snapshotOf(point: RestorePoint, appVersion: String): BackupSnapshot = withContext(Dispatchers.IO) {
        val source = File(folder, point.fileName)
        val copyName = "snapshot-${ids.newId()}-${System.nanoTime()}.db"
        val copy = File(factory.pathOf(copyName))
        try {
            source.copyTo(copy, overwrite = true)
            val copyDb = factory.builder(copyName).configured()
            try {
                SnapshotExporter(copyDb).export(appVersion, clock)
            } finally {
                copyDb.close()
            }
        } finally {
            copy.delete()
            File(copy.path + "-wal").delete()
            File(copy.path + "-shm").delete()
            File(copy.path + "-journal").delete()
        }
    }

    private fun readIndex(): List<RestorePoint> {
        if (!indexFile.exists()) return emptyList()
        val text = indexFile.readText()
        if (text.isNotBlank()) {
            try {
                return json.decodeFromString(serializer, text)
            } catch (e: SerializationException) {
                // fall through to rebuild
            } catch (e: IllegalArgumentException) {
                // fall through to rebuild
            }
        }
        return rebuildIndex()
    }

    /** The index is unreadable: set it aside and rebuild it from the point files on disk. */
    private fun rebuildIndex(): List<RestorePoint> {
        SqliteFiles.atomicRename(indexFile, File(folder, "points.json.corrupt-${clock.nowMs()}"))
        val rebuilt = folder.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".db") }
            .map {
                RestorePoint(
                    id = it.name.removeSuffix(".db"), kind = PointKind.SCHEDULED, label = "recovered",
                    createdAt = it.lastModified(), fileName = it.name,
                    healthy = SqliteFiles.integrityOk(it.path), sizeBytes = it.length(),
                )
            }
        writeIndex(rebuilt)
        return rebuilt
    }

    private fun writeIndex(points: List<RestorePoint>) {
        val tmp = File(folder, "points.json.tmp")
        try {
            tmp.writeText(json.encodeToString(serializer, points))
            SqliteFiles.durableRename(tmp, indexFile)
        } finally {
            tmp.delete()
        }
    }

    private companion object {
        private val locks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

        /** One lock per canonical directory, shared by every manager instance in this process. */
        fun lockFor(dir: String): Mutex =
            locks.getOrPut(File(dir).canonicalPath) { Mutex() }
    }
}
