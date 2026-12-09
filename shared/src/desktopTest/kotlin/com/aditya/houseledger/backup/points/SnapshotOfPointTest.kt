package com.aditya.houseledger.backup.points

import com.aditya.houseledger.backup.snapshot.SnapshotExporter
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.testing.*
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class SnapshotOfPointTest {
    private lateinit var root: File
    private lateinit var db: HouseLedgerDatabase

    @BeforeTest
    fun setUp() {
        root = createTempDirectory("sop").toFile()
        db = testDb(File(File(root, "db").also { it.mkdirs() }, "main.db"))
    }

    @AfterTest
    fun tearDown() { db.close(); root.deleteRecursively() }

    @Test
    fun snapshotOfPointMatchesLiveExportAndLeavesPointUntouched() = runBlocking {
        seedLedger(db)
        val clock = FixedClock(noonIst("2026-12-10"))
        val pointsDir = File(root, "points")
        val mgr = RestorePointManager(db, DatabaseFactory(File(root, "db")), pointsDir.path, clock, SeqIds("p"), fixtureZone)
        val point = mgr.create(PointKind.SCHEDULED, "t")
        val file = File(pointsDir, point.fileName)
        val before = file.readBytes()
        val beforeNames = pointsDir.list()!!.sorted()

        val snap = mgr.snapshotOf(point, "1.0-test")
        val live = SnapshotExporter(db).export("1.0-test", clock)

        assertEquals(live.entries, snap.entries)
        assertEquals(live, snap)
        assertEquals(9, snap.entries.size)
        assertContentEquals(before, file.readBytes())
        assertEquals(beforeNames, pointsDir.list()!!.sorted())
        assertEquals(clock.nowMs(), snap.manifest.createdAt)
    }
}
