package com.aditya.houseledger.backup.restore

import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.backup.points.RestorePoint
import com.aditya.houseledger.backup.points.RestorePointManager
import com.aditya.houseledger.backup.points.RestorePoints
import com.aditya.houseledger.backup.snapshot.BackupSnapshot
import com.aditya.houseledger.backup.snapshot.SnapshotExporter
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.data.*
import com.aditya.houseledger.data.entities.*
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.EntryRepository
import com.aditya.houseledger.ledger.LedgerRepository
import com.aditya.houseledger.testing.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class RestoreEngineTest {
    private lateinit var root: File
    private lateinit var db: HouseLedgerDatabase
    private lateinit var ids: Ids
    private val base = noonIst("2026-12-10")
    private val hour = 3_600_000L
    private val clock = FixedClock(base)

    @BeforeTest
    fun setUp() {
        root = createTempDirectory("re").toFile()
        val dbDir = File(root, "db").also { it.mkdirs() }
        db = testDb(File(dbDir, "main.db"))
        points = RestorePointManager(db, DatabaseFactory(dbDir), File(root, "points").path, clock, SeqIds("p"), fixtureZone)
    }

    @AfterTest
    fun tearDown() {
        db.close()
        root.deleteRecursively()
    }

    private lateinit var points: RestorePoints

    private fun repo(db: HouseLedgerDatabase = this.db, clock: Clock = this.clock) =
        EntryRepository(db, clock, SeqIds("t"), fixtureUser, { ids.householdId }, fixtureZone)

    private fun engine(
        db: HouseLedgerDatabase = this.db,
        points: RestorePoints = this.points,
        entries: EntryRepository = repo(db),
    ) = RestoreEngine(db, entries, points, clock, fixtureUser)

    private suspend fun snapshot() = SnapshotExporter(db).export("test", clock)

    private class Scenario(val snapshot: BackupSnapshot, val c: String)

    /** Snapshot taken, then: A deleted, B's note edited, C added; the snapshot's D is newer than local. */
    private suspend fun scenario(): Scenario {
        ids = seedLedger(db, clock)
        val snap = snapshot()
        clock.now = base + hour
        val r = repo()
        r.softDelete(ids.dmartExpense)
        r.update(db.entryDao().getById(ids.milkExpense)!!.let { it.copy(note = "local edit") })
        val c = r.add(
            EntryDraft(
                kind = EntryKind.EXPENSE, amountPaise = 10_00, walletId = ids.cash, categoryId = ids.groceries,
                occurredAt = noonIst("2026-12-10"), note = "C",
            ),
        )
        clock.now = base + 2 * hour
        val restoreNow = clock.now
        val d = snap.entries.single { it.id == ids.electricityExpense }
        val changedD = d.copy(note = "from backup", sync = d.sync.copy(editedAt = restoreNow + hour))
        return Scenario(snap.copy(entries = snap.entries.map { if (it.id == d.id) changedD else it }), c)
    }

    @Test
    fun mergeRestoresDeletedAndEditedRows() = runBlocking {
        val s = scenario()
        val result = engine().apply(s.snapshot, RestoreMode.MERGE)

        // A was deleted locally after the snapshot: the delete stands under MERGE.
        assertNotNull(db.entryDao().getById(ids.dmartExpense)!!.sync.deletedAt)
        assertEquals("local edit", db.entryDao().getById(ids.milkExpense)!!.note)
        assertEquals("from backup", db.entryDao().getById(ids.electricityExpense)!!.note)
        assertNull(db.entryDao().getById(s.c)!!.sync.deletedAt)
        assertEquals(0, result.added)
        assertEquals(0, result.revived)
        assertEquals(1, result.replaced)
        assertEquals(0, result.softDeleted)
        assertEquals(8, result.unchanged)
        assertTrue(repo().historyOf(ids.electricityExpense).any { it.reason == HistoryReason.RESTORE })
        assertTrue(repo().historyOf(ids.dmartExpense).none { it.reason == HistoryReason.RESTORE })
    }

    @Test
    fun mergeRevivesWhenBackupCopyIsNewerThanTheDelete() = runBlocking {
        val s = scenario()
        val a = s.snapshot.entries.single { it.id == ids.dmartExpense }
        val newer = s.snapshot.copy(entries = s.snapshot.entries.map {
            if (it.id == a.id) a.copy(sync = a.sync.copy(editedAt = clock.now + hour)) else it
        })
        val result = engine().apply(newer, RestoreMode.MERGE)
        val revivedA = db.entryDao().getById(ids.dmartExpense)!!
        assertNull(revivedA.sync.deletedAt)
        assertTrue(revivedA.sync.dirty)
        assertEquals(clock.now, revivedA.sync.editedAt)
        assertEquals(0, result.added)
        assertEquals(1, result.revived)
        assertEquals(1, result.replaced)
        assertTrue(repo().historyOf(ids.dmartExpense).any { it.reason == HistoryReason.RESTORE })
    }

    @Test
    fun replaceSoftDeletesRowsMissingFromBackup() = runBlocking {
        val s = scenario()
        val result = engine().apply(s.snapshot, RestoreMode.REPLACE)

        val c = db.entryDao().getById(s.c)!!
        assertEquals(clock.now, c.sync.deletedAt)
        assertTrue(c.sync.dirty)
        // Full rollback: A comes back even though the backup copy is older than the local delete.
        val a = db.entryDao().getById(ids.dmartExpense)!!
        assertNull(a.sync.deletedAt)
        assertTrue(a.sync.dirty)
        assertEquals(clock.now, a.sync.editedAt)
        assertTrue(repo().historyOf(ids.dmartExpense).any { it.reason == HistoryReason.RESTORE })
        assertEquals(1, result.softDeleted)
        assertEquals(0, result.added)
        assertEquals(1, result.revived)
        assertEquals(1, result.replaced)
        assertTrue(repo().observeRecentlyDeleted(flowOf(clock.now)).first().any { it.id == s.c })
        assertTrue(repo().historyOf(s.c).any { it.reason == HistoryReason.RESTORE })
    }

    @Test
    fun restoreMakesBeforePointFirst() = runBlocking {
        val s = scenario()
        val before = points.list().size
        val result = engine().apply(s.snapshot, RestoreMode.MERGE)
        val list = points.list()
        assertEquals(before + 1, list.size)
        val p = list.single { it.id == result.beforeRestorePointId }
        assertEquals(PointKind.BEFORE_ACTION, p.kind)
        assertEquals("before restore", p.label)
    }

    @Test
    fun failedPointLeavesDatabaseUntouched() = runBlocking {
        val s = scenario()
        val failing = object : RestorePoints {
            override suspend fun create(kind: PointKind, label: String): RestorePoint = throw java.io.IOException("disk full")
            override suspend fun list() = emptyList<RestorePoint>()
            override suspend fun createDailyIfMissing(): RestorePoint? = null
            override suspend fun prune() = emptyList<RestorePoint>()
        }
        val before = snapshot()
        assertFailsWith<java.io.IOException> { engine(points = failing).apply(s.snapshot, RestoreMode.REPLACE) }
        assertEquals(before.entries.toSet(), snapshot().entries.toSet())
        assertTrue(db.entryHistoryDao().getByEntry(ids.dmartExpense).none { it.reason == HistoryReason.RESTORE })
    }

    @Test
    fun midApplyFailureRollsEverythingBack() = runBlocking {
        val s = scenario()
        // Also change a wallet in the backup so a non-entry row is written before the entries.
        val w = s.snapshot.wallets.first()
        val newer = s.snapshot.wallets.map {
            if (it.id == w.id) it.copy(name = "Renamed", sync = it.sync.copy(editedAt = clock.now + hour)) else it
        }
        val snap = s.snapshot.copy(wallets = newer)
        // The entry repository fails on its second write, after a wallet and one entry are already written.
        var calls = 0
        val flaky = object : Clock {
            override fun nowMs(): Long = if (++calls >= 2) error("boom") else clock.nowMs()
        }
        val before = snapshot()
        val historyBefore = db.entryHistoryDao().getByEntry(ids.dmartExpense).size

        assertFailsWith<IllegalStateException> { engine(entries = repo(clock = flaky)).apply(snap, RestoreMode.REPLACE) }

        val after = snapshot()
        assertEquals(before.entries.toSet(), after.entries.toSet())
        assertEquals(before.wallets.toSet(), after.wallets.toSet())
        assertEquals(before.entryTags.toSet(), after.entryTags.toSet())
        assertEquals(historyBefore, db.entryHistoryDao().getByEntry(ids.dmartExpense).size)
        assertTrue(db.entryHistoryDao().getByEntry(ids.electricityExpense).none { it.reason == HistoryReason.RESTORE })
    }

    @Test
    fun previewNumbers() = runBlocking {
        ids = seedLedger(db, clock)
        val p = engine().preview(snapshot(), RestoreMode.MERGE)
        assertEquals(8, p.entryCount)
        assertEquals(1, p.deletedCount)
        assertEquals("2023-11-15", p.firstDate)
        assertEquals("2027-01-02", p.lastDate)
        assertEquals(44_58_300L, p.totalBalancePaise)
        assertEquals(ids.householdId, p.householdId)
        assertEquals(0, p.entriesToRevive)
    }

    @Test
    fun previewCountsEntriesToRevivePerMode() = runBlocking {
        val s = scenario()
        // A: deleted locally after the snapshot, backup copy older than the delete.
        assertEquals(0, engine().preview(s.snapshot, RestoreMode.MERGE).entriesToRevive)
        assertEquals(1, engine().preview(s.snapshot, RestoreMode.REPLACE).entriesToRevive)
        val a = s.snapshot.entries.single { it.id == ids.dmartExpense }
        val newer = s.snapshot.copy(entries = s.snapshot.entries.map {
            if (it.id == a.id) a.copy(sync = a.sync.copy(editedAt = clock.now + hour)) else it
        })
        assertEquals(1, engine().preview(newer, RestoreMode.MERGE).entriesToRevive)
        assertEquals(1, engine().preview(newer, RestoreMode.REPLACE).entriesToRevive)
        assertEquals(1, engine().apply(newer, RestoreMode.MERGE).revived)
        assertEquals(0, engine().preview(newer, RestoreMode.MERGE).entriesToRevive)
    }

    @Test
    fun previewBalanceMatchesSqlBalance() = runBlocking {
        val s = scenario()
        val live = snapshot()
        assertEquals(LedgerRepository(db).totalBalance(), engine().preview(live, RestoreMode.MERGE).totalBalancePaise)
        assertEquals(LedgerRepository(db).totalBalance(), engine().preview(s.snapshot.copy(entries = live.entries), RestoreMode.MERGE).totalBalancePaise)
    }

    @Test
    fun refusesOtherHouseholdBeforeTakingAPoint() = runBlocking {
        val s = scenario()
        val other = s.snapshot.copy(manifest = s.snapshot.manifest.copy(householdId = "someone-else"))
        val before = snapshot()
        val pointsBefore = points.list().size
        val e = assertFailsWith<IllegalStateException> { engine().apply(other, RestoreMode.REPLACE) }
        assertEquals("different household", e.message)
        assertEquals(before.entries.toSet(), snapshot().entries.toSet())
        assertEquals(pointsBefore, points.list().size)
    }

    @Test
    fun restoresOntoFreshInstall() = runBlocking {
        ids = seedLedger(db, clock)
        val snap = snapshot()
        val fresh = testDb()
        try {
            val stub = object : RestorePoints {
                override suspend fun create(kind: PointKind, label: String) =
                    RestorePoint("pt", kind, label, clock.nowMs(), "pt.db", true, 1)
                override suspend fun list() = emptyList<RestorePoint>()
                override suspend fun createDailyIfMissing(): RestorePoint? = null
                override suspend fun prune() = emptyList<RestorePoint>()
            }
            val result = engine(db = fresh, points = stub).apply(snap, RestoreMode.REPLACE)
            assertEquals(9, result.added)
            assertEquals(0, result.revived)
            assertEquals(0, result.softDeleted)
            val restored = SnapshotExporter(fresh).export("test", clock)
            assertEquals(snap.household, restored.household)
            assertEquals(snap.entries.map { it.id }.toSet(), restored.entries.map { it.id }.toSet())
            assertEquals(snap.wallets.map { it.id }.toSet(), restored.wallets.map { it.id }.toSet())
            assertEquals(snap.entryTags.toSet(), restored.entryTags.toSet())
            assertEquals(LedgerRepository(db).totalBalance(), LedgerRepository(fresh).totalBalance())
        } finally {
            fresh.close()
        }
    }

    // ---- Non-entry tables: one table-driven scenario per synced table. ----

    private class Table<T>(
        val name: String,
        val make: (id: String, label: String, sync: SyncMeta) -> T,
        val id: (T) -> String,
        val label: (T) -> String,
        val sync: (T) -> SyncMeta,
        val localAll: suspend (HouseLedgerDatabase) -> List<T>,
        val write: suspend (HouseLedgerDatabase, T) -> Unit,
        val inSnapshot: (BackupSnapshot, List<T>) -> BackupSnapshot,
    )

    private fun tables(h: String): List<Table<*>> = listOf(
        Table("wallets",
            { i, l, s -> WalletEntity(i, h, l, WalletKind.CASH, 0, 1, false, s) },
            { it.id }, { it.name }, { it.sync }, { it.walletDao().getAll() }, { d, r -> d.walletDao().upsert(r) },
            { sn, rows -> sn.copy(wallets = rows) }),
        Table("categories",
            { i, l, s -> CategoryEntity(i, h, l, "x", CategoryKind.EXPENSE, 1, false, s) },
            { it.id }, { it.name }, { it.sync }, { it.categoryDao().getAll() }, { d, r -> d.categoryDao().upsert(r) },
            { sn, rows -> sn.copy(categories = rows) }),
        Table("tags",
            { i, l, s -> TagEntity(i, h, l, s) },
            { it.id }, { it.name }, { it.sync }, { it.tagDao().getAll() }, { d, r -> d.tagDao().upsert(r) },
            { sn, rows -> sn.copy(tags = rows) }),
        Table("budgets",
            { i, l, s -> BudgetEntity(i, h, "cat", 1_000_00, l, s) },
            { it.id }, { it.startMonth }, { it.sync }, { it.budgetDao().getAll() }, { d, r -> d.budgetDao().upsert(r) },
            { sn, rows -> sn.copy(budgets = rows) }),
        Table("recurring_rules",
            { i, l, s ->
                RecurringRuleEntity(i, h, EntryKind.EXPENSE, 1_00, "w", null, null, "", l, RecurringFrequency.MONTHLY,
                    1, null, RecurringMode.ASK, "2026-12-01", true, s)
            },
            { it.id }, { it.note }, { it.sync }, { it.recurringRuleDao().getAll() }, { d, r -> d.recurringRuleDao().upsert(r) },
            { sn, rows -> sn.copy(recurringRules = rows) }),
    )

    private fun meta(editedAt: Long, deletedAt: Long? = null) =
        SyncMeta(editedAt = editedAt, editedBy = "someone", deletedAt = deletedAt, dirty = false, serverUpdatedAt = 77)

    /** Local: tomb (deleted), newer (edited 100), older (edited 300), gone (alive, not in backup). Backup: missing, tomb, newer, older. */
    private suspend fun <T> runTable(t: Table<T>, mode: RestoreMode) {
        ids = seedLedger(db, clock)
        val full = snapshot()
        val localRows = listOf(
            t.make("tomb", "local", meta(100, deletedAt = 150)),
            t.make("tombNewer", "local", meta(100, deletedAt = 150)),
            t.make("newer", "local", meta(100)),
            t.make("older", "local", meta(300)),
            t.make("gone", "local", meta(100)),
        )
        localRows.forEach { t.write(db, it) }
        val backupRows = listOf(
            t.make("missing", "backup", meta(50)),
            t.make("tomb", "backup", meta(60)),
            t.make("tombNewer", "backup", meta(200)),
            t.make("newer", "backup", meta(200)),
            t.make("older", "backup", meta(200)),
        )
        clock.now = base + 2 * hour
        engine().apply(t.inSnapshot(full, backupRows), mode)

        val after = t.localAll(db).associateBy(t.id)
        fun stamped(id: String, label: String) {
            val r = after.getValue(id)
            val where = "${t.name}/$id"
            assertEquals(label, t.label(r), where)
            assertEquals(clock.now, t.sync(r).editedAt, where)
            assertEquals(fixtureUser.uid, t.sync(r).editedBy, where)
            assertTrue(t.sync(r).dirty, where)
        }
        stamped("missing", "backup")
        assertNull(t.sync(after.getValue("missing")).deletedAt)
        // Backup copy newer than the delete: revived in both modes.
        stamped("tombNewer", "backup")
        assertNull(t.sync(after.getValue("tombNewer")).deletedAt, "${t.name}/tombNewer revived")
        if (mode == RestoreMode.MERGE) {
            // Backup copy older than the local delete: the delete stands.
            assertEquals(t.make("tomb", "local", meta(100, deletedAt = 150)), after.getValue("tomb"), "${t.name}/tomb stays deleted in MERGE")
        } else {
            // REPLACE is a full rollback: revived regardless of editedAt.
            stamped("tomb", "backup")
            assertNull(t.sync(after.getValue("tomb")).deletedAt, "${t.name}/tomb revived in REPLACE")
        }
        stamped("newer", "backup")
        assertEquals(77L, t.sync(after.getValue("newer")).serverUpdatedAt, "serverUpdatedAt kept from local")
        // Older backup: row untouched.
        assertEquals(t.make("older", "local", meta(300)), after.getValue("older"), "${t.name}/older")
        val gone = after.getValue("gone")
        if (mode == RestoreMode.MERGE) {
            assertEquals(t.make("gone", "local", meta(100)), gone, "${t.name}/gone untouched in MERGE")
        } else {
            stamped("gone", "local")
            assertEquals(clock.now, t.sync(gone).deletedAt, "${t.name}/gone soft-deleted")
            // Rows are never hard-deleted.
            assertTrue(after.containsKey("gone"))
            assertEquals(t.make("older", "local", meta(300)), after.getValue("older"), "alive row in backup is not deleted")
        }
    }

    @Test
    fun mergeAppliesRulesToEveryNonEntryTable() = runBlocking {
        tables("h").forEach { t -> tearDownAndReset(); runTable(t, RestoreMode.MERGE) }
    }

    @Test
    fun replaceSoftDeletesMissingRowsInEveryNonEntryTable() = runBlocking {
        tables("h").forEach { t -> tearDownAndReset(); runTable(t, RestoreMode.REPLACE) }
    }

    /** Fresh database and clock for each table so scenarios cannot leak into each other. */
    private fun tearDownAndReset() {
        tearDown()
        clock.now = base
        setUp()
    }
}
