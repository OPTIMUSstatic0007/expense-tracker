package com.aditya.houseledger.backup.snapshot

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.entities.EntryEntity
import com.aditya.houseledger.entries.writeTx
import com.aditya.houseledger.testing.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class SnapshotConsistencyTest {
    @Test
    fun exportIsConsistentUnderConcurrentWrites() = runBlocking {
        val root = createTempDirectory("cons").toFile()
        val db = testDb(File(root, "main.db"))
        try {
            val ids = seedLedger(db)
            val template = db.entryDao().getById(ids.milkExpense)!!
            val baseWallet = db.walletDao().getById(ids.cash)!!
            var stop = false
            val writer = launch(Dispatchers.IO) {
                var n = 0
                while (!stop) {
                    n++
                    db.writeTx {
                        // entries are written BEFORE wallets inside the tx, so a split read sees a dangling walletId
                        db.entryDao().insert(template.copy(id = "e-new-$n", walletId = "w-new-$n"))
                        db.walletDao().insert(baseWallet.copy(id = "w-new-$n", name = "W$n"))
                    }
                }
            }
            val exporter = SnapshotExporter(db)
            repeat(40) {
                val s = exporter.export("t", FixedClock(1L))
                val wallets = s.wallets.map { it.id }.toSet()
                val bad = s.entries.filter { it.walletId !in wallets }
                assertTrue(bad.isEmpty(), "entries without wallet in snapshot: ${bad.map(EntryEntity::id)}")
                assertEquals(s.manifest.counts["entries"], s.entries.size)
            }
            stop = true
            writer.join()
        } finally { db.close(); root.deleteRecursively() }
    }
}
