package com.aditya.houseledger.backup.points

import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.SeqIds
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RestorePointFilesTest {
    private lateinit var root: File
    private lateinit var pointsDir: File
    private lateinit var db: HouseLedgerDatabase

    @BeforeTest fun setUp() {
        root = createTempDirectory("rpf").toFile()
        pointsDir = File(root, "points")
        db = testDb(File(File(root, "db").also { it.mkdirs() }, "main.db"))
    }

    @AfterTest fun tearDown() {
        db.close()
        root.deleteRecursively()
    }

    private fun makePoints(): List<RestorePoint> = runBlocking {
        seedLedger(db)
        val clock = FixedClock(noonIst("2026-12-09"))
        val m = RestorePointManager(db, DatabaseFactory(File(root, "db")), pointsDir.path, clock, SeqIds("p"), fixtureZone)
        val first = m.create(PointKind.SCHEDULED, "daily")
        clock.now = noonIst("2026-12-10")
        val second = m.create(PointKind.BEFORE_ACTION, "before import")
        listOf(first, second)
    }

    @Test
    fun listsTheIndexedPointsNewestFirstWithoutAnyDatabase() {
        val (first, second) = makePoints()
        assertEquals(listOf(second.id, first.id), RestorePointFiles.list(pointsDir).map { it.id })
    }

    @Test
    fun aMissingFolderHasNoPoints() {
        assertTrue(RestorePointFiles.list(File(root, "nothing")).isEmpty())
    }

    @Test
    fun anUnreadableIndexFallsBackToTheFilesAndTouchesNothing() {
        val (first, second) = makePoints()
        val index = File(pointsDir, "points.json")
        index.writeText("{ not json")
        val listed = RestorePointFiles.list(pointsDir)
        assertEquals(setOf(first.id, second.id), listed.map { it.id }.toSet())
        assertEquals("{ not json", index.readText())
        assertTrue(pointsDir.listFiles()!!.none { it.name.startsWith("points.json.corrupt") })
    }

    @Test
    fun pointsWhoseFileIsGoneAreLeftOut() {
        val (first, second) = makePoints()
        File(pointsDir, first.fileName).delete()
        assertEquals(listOf(second.id), RestorePointFiles.list(pointsDir).map { it.id })
    }
}
