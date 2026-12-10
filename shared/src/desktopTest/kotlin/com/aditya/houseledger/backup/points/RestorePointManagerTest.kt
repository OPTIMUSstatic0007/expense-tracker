package com.aditya.houseledger.backup.points

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.SqliteFiles
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.SeqIds
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class RestorePointManagerTest {
    private lateinit var root: File
    private lateinit var dbDir: File
    private lateinit var pointsDir: File
    private lateinit var db: HouseLedgerDatabase

    @BeforeTest
    fun setUp() {
        root = createTempDirectory("rp").toFile()
        dbDir = File(root, "db").also { it.mkdirs() }
        pointsDir = File(root, "points")
        db = testDb(File(dbDir, "main.db"))
    }

    @AfterTest
    fun tearDown() {
        db.close()
        root.deleteRecursively()
    }

    private fun manager(
        clock: FixedClock = FixedClock(noonIst("2026-12-10")),
        vacuum: suspend (HouseLedgerDatabase, String) -> Unit = SqliteFiles::vacuumInto,
    ) = RestorePointManager(db, DatabaseFactory(dbDir), pointsDir.path, clock, SeqIds("p"), fixtureZone, vacuum)

    private fun countRows(path: String, table: String): Int {
        val c = BundledSQLiteDriver().open(path)
        try {
            val st = c.prepare("SELECT COUNT(*) FROM $table")
            try { st.step(); return st.getInt(0) } finally { st.close() }
        } finally { c.close() }
    }

    @Test
    fun pointIncludesWalOnlyWrites() = runBlocking {
        seedLedger(db) // writes sit in the WAL, no checkpoint
        val p = manager().create(PointKind.SCHEDULED, "daily")
        assertTrue(p.healthy)
        assertTrue(p.sizeBytes > 0)
        val pointFile = File(pointsDir, p.fileName)
        assertTrue(pointFile.exists())
        assertEquals(9, countRows(pointFile.path, "entries"))
        assertEquals(listOf(p), manager().list())
    }

    @Test
    fun createInsideWriteTxIsRefused() = runBlocking {
        seedLedger(db)
        val m = manager()
        val before = m.list()
        val e = assertFailsWith<IllegalStateException> {
            db.writeTx { m.create(PointKind.BEFORE_ACTION, "x") }
        }
        assertEquals("restore point inside a transaction", e.message)
        assertEquals(before, m.list())
    }

    @Test
    fun vacuumIsSuspendAndWorksFromCoroutine() = runBlocking {
        seedLedger(db)
        var called = false
        val m = manager { d, target ->
            called = true
            kotlinx.coroutines.yield()
            SqliteFiles.vacuumInto(d, target)
        }
        val p = m.create(PointKind.SCHEDULED, "daily")
        assertTrue(called)
        assertTrue(p.healthy)
    }

    @Test
    fun interruptedWriteIsNotIndexed() = runBlocking {
        seedLedger(db)
        val m = manager { _, target ->
            File(target).writeText("half a file") // partial content, then failure
            throw java.io.IOException("disk gone")
        }
        assertFailsWith<java.io.IOException> { m.create(PointKind.SCHEDULED, "daily") }
        assertTrue(m.list().isEmpty())
        assertTrue(pointsDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        assertTrue(pointsDir.listFiles().orEmpty().none { it.name.endsWith(".db") })
    }

    @Test
    fun createDailyIfMissingReturnsNullSecondTime() = runBlocking {
        seedLedger(db)
        val clock = FixedClock(noonIst("2026-12-10"))
        val m = manager(clock)
        assertNotNull(m.createDailyIfMissing())
        clock.now += 3_600_000
        assertNull(m.createDailyIfMissing())
        clock.now = noonIst("2026-12-11")
        assertNotNull(m.createDailyIfMissing())
        assertEquals(2, m.list().size)
        assertTrue(m.list()[0].createdAt > m.list()[1].createdAt)
    }

    @Test
    fun pruneRemovesFilesAndRewritesIndex() = runBlocking {
        seedLedger(db)
        val clock = FixedClock(noonIst("2026-12-10"))
        val m = manager(clock)
        val first = m.create(PointKind.BEFORE_ACTION, "x")
        clock.now += 31L * 24 * 3600 * 1000
        val second = m.create(PointKind.SCHEDULED, "daily")
        val removed = m.prune()
        assertEquals(listOf(first.id), removed.map { it.id })
        assertFalse(File(pointsDir, first.fileName).exists())
        assertTrue(File(pointsDir, second.fileName).exists())
        assertEquals(listOf(second.id), m.list().map { it.id })
    }

    @Test
    fun concurrentDailyFromTwoManagersCreatesOne() = runBlocking {
        seedLedger(db)
        val a = manager()
        val b = manager()
        val results = coroutineScope {
            val x = async(Dispatchers.IO) { a.createDailyIfMissing() }
            val y = async(Dispatchers.IO) { b.createDailyIfMissing() }
            listOf(x.await(), y.await())
        }
        assertEquals(1, results.count { it != null })
        assertEquals(1, manager().list().size)
        assertEquals(1, pointsDir.listFiles().orEmpty().count { it.name.endsWith(".db") })
    }

    private fun corruptIndexCase(garbage: String) = runBlocking {
        seedLedger(db)
        val clock = FixedClock(noonIst("2026-12-10"))
        val m = manager(clock)
        m.create(PointKind.SCHEDULED, "daily")
        clock.now += 1000
        m.create(PointKind.BEFORE_ACTION, "x")
        File(pointsDir, "points.json").writeText(garbage)
        val listed = m.list()
        assertEquals(2, listed.size)
        assertTrue(listed.all { it.healthy && it.label == "recovered" })
        assertTrue(pointsDir.listFiles().orEmpty().any { it.name.startsWith("points.json.corrupt-") })
        clock.now += 1000
        m.create(PointKind.SCHEDULED, "again")
        assertEquals(3, m.list().size)
    }

    @Test
    fun corruptIndexIsRebuiltFromFiles() = corruptIndexCase("{{ not json")

    @Test
    fun emptyIndexIsRebuiltFromFiles() = corruptIndexCase("")
}
