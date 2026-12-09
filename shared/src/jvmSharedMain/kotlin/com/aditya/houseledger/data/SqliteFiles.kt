package com.aditya.houseledger.data

import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.aditya.houseledger.core.Clock
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Raw SQLite file helpers. They open files directly (never through Room, which would migrate/validate). */
object SqliteFiles {
    private fun quote(path: String) = "'" + path.replace("'", "''") + "'"

    /**
     * `VACUUM INTO` a fresh file. Runs on the writer connection outside any transaction (VACUUM forbids one) and
     * reads through the WAL, so recent writes that were never checkpointed are in the copy.
     */
    fun vacuumInto(db: HouseLedgerDatabase, targetPath: String) {
        runBlocking {
            db.useWriterConnection { c ->
                c.usePrepared("VACUUM INTO ${quote(targetPath)}") { it.step() }
            }
        }
    }

    fun integrityOk(path: String): Boolean = try {
        val c = BundledSQLiteDriver().open(path)
        try {
            val st = c.prepare("PRAGMA integrity_check")
            try { st.step() && st.getText(0) == "ok" } finally { st.close() }
        } finally { c.close() }
    } catch (e: Exception) {
        false
    }

    fun userVersion(path: String): Int {
        val c = BundledSQLiteDriver().open(path)
        try {
            val st = c.prepare("PRAGMA user_version")
            try { st.step(); return st.getInt(0) } finally { st.close() }
        } finally { c.close() }
    }

    /** Forces the file's data to disk. */
    fun fsync(file: File) {
        java.nio.channels.FileChannel.open(file.toPath(), java.nio.file.StandardOpenOption.WRITE).use { it.force(true) }
    }

    /** Best effort: persists a rename by syncing the directory. Unsupported on Windows, so failures are ignored. */
    fun fsyncDir(dir: File) {
        try {
            java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) }
        } catch (e: Exception) {
            // not supported on this platform
        }
    }

    /** fsync the temp file, rename atomically, then sync the directory: data is on disk before the name is. */
    fun durableRename(from: File, to: File) {
        fsync(from)
        atomicRename(from, to)
        to.absoluteFile.parentFile?.let { fsyncDir(it) }
    }

    /** Temp file already fully written -> final name. Atomic where the filesystem supports it. */
    fun atomicRename(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

/**
 * Before Room migrates an older file, copy it aside. Returns the snapshot path, or null when the file does not
 * exist or is already at [targetVersion] or newer.
 */
fun preMigrationSnapshotIfNeeded(dbPath: String, targetVersion: Int, pointsDir: String, clock: Clock): String? {
    if (!File(dbPath).exists()) return null
    val c = BundledSQLiteDriver().open(dbPath)
    try {
        val current = c.prepare("PRAGMA user_version").let { st ->
            try { st.step(); st.getInt(0) } finally { st.close() }
        }
        if (current >= targetVersion) return null
        // Fold the WAL into the main file first, then copy it.
        c.prepare("PRAGMA wal_checkpoint(TRUNCATE)").let { st -> try { st.step() } finally { st.close() } }
        val dir = File(pointsDir).also { it.mkdirs() }
        val name = "pre-migration-v$current-to-v$targetVersion-${clock.nowMs()}.db"
        val tmp = File(dir, "$name.tmp")
        val target = File(dir, name)
        try {
            tmp.delete()
            c.prepare("VACUUM INTO ${"'" + tmp.path.replace("'", "''") + "'"}").let { st -> try { st.step() } finally { st.close() } }
            if (!SqliteFiles.integrityOk(tmp.path)) throw IllegalStateException("Pre-migration snapshot failed its integrity check")
            SqliteFiles.durableRename(tmp, target)
        } finally {
            tmp.delete()
        }
        return target.path
    } finally {
        c.close()
    }
}
