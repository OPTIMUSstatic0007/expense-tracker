package com.aditya.houseledger.data

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.aditya.houseledger.testing.FixedClock
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class PreMigrationSnapshotTest {
    private lateinit var dir: File

    @BeforeTest fun setUp() { dir = createTempDirectory("pms").toFile() }
    @AfterTest fun tearDown() { dir.deleteRecursively() }

    private fun makeDb(version: Int): File {
        val f = File(dir, "old.db")
        val c = BundledSQLiteDriver().open(f.path)
        try {
            c.prepare("CREATE TABLE t(a INTEGER)").use { it.step() }
            c.prepare("INSERT INTO t VALUES (1)").use { it.step() }
            c.prepare("PRAGMA user_version = $version").use { it.step() }
        } finally { c.close() }
        return f
    }

    @Test
    fun snapshotWhenUpgrading() {
        val f = makeDb(1)
        val out = preMigrationSnapshotIfNeeded(f.path, 2, File(dir, "pts").path, FixedClock(1_000))
        assertNotNull(out)
        assertTrue(File(out).exists())
        assertTrue(SqliteFiles.integrityOk(out))
        assertEquals(1, SqliteFiles.userVersion(out))
        assertTrue(File(dir, "pts").listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun noSnapshotWhenUpToDate() {
        val f = makeDb(1)
        assertNull(preMigrationSnapshotIfNeeded(f.path, 1, File(dir, "pts").path, FixedClock(1_000)))
    }

    @Test
    fun noSnapshotWhenMissing() {
        assertNull(preMigrationSnapshotIfNeeded(File(dir, "none.db").path, 2, File(dir, "pts").path, FixedClock(1)))
    }
}
