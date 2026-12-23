@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.manage

import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.data.entities.TagEntity
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.ledger.EntryFilter
import com.aditya.houseledger.manage.CategoryRepository
import com.aditya.houseledger.manage.TagRepository
import com.aditya.houseledger.manage.WalletDraft
import com.aditya.houseledger.manage.WalletRepository
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.addOneEntry
import com.aditya.houseledger.ui.add.AddEntryViewModel
import com.aditya.houseledger.ui.health.HealthHarness
import com.aditya.houseledger.ui.health.QuietPlatform
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WalletsAndTagsTest : HealthHarness() {
    private suspend fun AccountSession.wallet(name: String) = db.walletDao().getAll().single { it.name == name }
    private suspend fun AccountSession.shownWallets() = ledger.walletBalances().map { it.name }

    private suspend fun AccountSession.tag(name: String): String {
        val id = ids.newId()
        db.tagDao().insert(TagEntity(id, db.householdDao().firstId()!!, name, SyncMeta(editedAt = 1, editedBy = user.uid)))
        return id
    }

    private suspend fun AccountSession.spend(wallet: String, vararg tags: String) = entries.add(
        EntryDraft(EntryKind.EXPENSE, 5_000, wallet, categoryId = db.categoryDao().getAll().first().id, occurredAt = clock.nowMs(), tagIds = tags.toList()),
    )

    private suspend fun ready(v: AddEntryViewModel) = withTimeout(20_000) { v.ui.first { !it.loading } }

    @Test fun addedWalletCountsAndSyncs() = runBlocking {
        val s = session(); s.addOneEntry(); s.engine.syncOnce()
        val before = s.ledger.totalBalance()
        val id = WalletRepository(s).add(WalletDraft("  HDFC   salary ", WalletKind.BANK, 100_000))
        assertEquals("HDFC salary", s.shownWallets().last())
        assertEquals(before + 100_000, s.ledger.totalBalance())
        assertTrue(s.db.walletDao().getById(id)!!.sync.dirty)
        s.engine.syncOnce()
        assertFalse(s.db.walletDao().getById(id)!!.sync.dirty)
    }

    @Test fun duplicateWalletNameRejected() = runBlocking {
        val s = session(); val repo = WalletRepository(s)
        assertEquals("You already have a wallet called Cash.", assertFailsWith<InvalidEntry> { repo.add(WalletDraft(" cash ")) }.reason)
        assertEquals("Give the wallet a name.", assertFailsWith<InvalidEntry> { repo.add(WalletDraft(" ")) }.reason)
        assertFailsWith<InvalidEntry> { repo.update(s.wallet("Bank").id, WalletDraft("CASH")) }
        repo.update(s.wallet("Cash").id, WalletDraft("CASH", openingBalancePaise = -500))
        assertEquals(-500, s.wallet("CASH").openingBalancePaise)
        assertEquals(WalletKind.CASH, s.wallet("CASH").kind)
    }

    @Test fun reorderPersistsAndMarksDirty() = runBlocking {
        val s = session(); s.addOneEntry(); s.engine.syncOnce()
        val start = s.shownWallets()
        WalletRepository(s).move(s.wallet(start[1]).id, up = true)
        assertEquals(listOf(start[1], start[0]) + start.drop(2), s.shownWallets())
        // Only the two that moved need to sync.
        assertEquals(setOf(start[0], start[1]), s.db.walletDao().getDirty().map { it.name }.toSet())
        WalletRepository(s).move(s.wallet(start[1]).id, up = true) // already first
        assertEquals(start[1], s.shownWallets().first())

        fun order() = runBlocking { s.db.categoryDao().getAll().sortedBy { it.sortOrder }.map { it.id } }
        val cats = order()
        CategoryRepository(s).move(cats[0], up = false)
        assertEquals(listOf(cats[1], cats[0]) + cats.drop(2), order())
    }

    @Test fun archivedWalletHiddenFromAddSheetButCountsInBalance() = runBlocking {
        val s = session(); val repo = WalletRepository(s)
        val id = repo.add(WalletDraft("Old card", WalletKind.CARD, 20_000))
        val entry = s.spend(id)
        val total = s.ledger.totalBalance()
        repo.archive(id)
        assertEquals(total, s.ledger.totalBalance())
        assertFalse(ready(vm(AddEntryViewModel::class) { AddEntryViewModel(s, null) }).wallets.any { it.id == id })
        assertTrue(ready(vm(AddEntryViewModel::class) { AddEntryViewModel(s, entry) }).wallets.any { it.id == id })
        s.db.walletDao().getAll().filter { !it.archived }.drop(1).forEach { repo.archive(it.id) }
        val last = s.db.walletDao().getAll().single { !it.archived }
        assertEquals("Keep at least one wallet, so you can add entries.", assertFailsWith<InvalidEntry> { repo.archive(last.id) }.reason)
    }

    @Test fun deletedWalletOpeningBalanceNotCounted() = runBlocking {
        val s = session()
        val before = s.ledger.totalBalance()
        val id = WalletRepository(s).add(WalletDraft("Gone", WalletKind.BANK, 100_000))
        val w = s.db.walletDao().getById(id)!!
        s.db.walletDao().upsert(w.copy(sync = w.sync.copy(deletedAt = 5)))
        assertEquals(before, s.ledger.totalBalance())
        assertEquals(0, s.db.ledgerDao().walletBalance(id))
    }

    @Test fun renameTagIntoExistingMerges() = runBlocking {
        val s = session(); val cash = s.wallet("Cash").id
        val old = s.tag("Goa trip"); val keep = s.tag("goa"); val home = s.tag("home")
        val both = s.spend(cash, old, keep, home); val one = s.spend(cash, old); val gone = s.spend(cash, old)
        s.entries.softDelete(gone)

        assertFalse(TagRepository(s).rename(old, "Goa 2026"))
        assertEquals("goa-2026", s.db.tagDao().getById(old)!!.name)
        assertTrue(TagRepository(s).rename(old, "#GOA"))

        suspend fun tagsOf(e: String) = s.db.entryTagDao().getByEntry(e).map { it.tagId }.toSet()
        assertEquals(setOf(keep, home), tagsOf(both))
        assertEquals(setOf(keep), tagsOf(one))
        assertEquals(setOf(keep), tagsOf(gone))
        assertNotNull(s.db.tagDao().getById(old)!!.sync.deletedAt)
        assertNull(s.db.tagDao().getById(keep)!!.sync.deletedAt)
        // Still deleted, and every changed entry has its earlier version in history.
        assertNotNull(s.db.entryDao().getById(gone)!!.sync.deletedAt)
        assertTrue(s.entries.historyOf(one).any { it.reason == HistoryReason.EDIT })
        assertEquals(2, s.ledger.searchPage(EntryFilter(tagIds = setOf(keep)), Long.MAX_VALUE, "\uFFFF", 10).size)
        assertEquals("Use letters or numbers in the tag name.", assertFailsWith<InvalidEntry> { TagRepository(s).rename(home, "##") }.reason)
    }

    @Test fun typingATagStoredWithASpaceReusesIt() = runBlocking {
        val s = session(); val old = s.tag("Goa trip")
        val v = vm(AddEntryViewModel::class) { AddEntryViewModel(s, null) }; ready(v)
        v.press(com.aditya.houseledger.ui.add.PadKey.Digit(5)); v.setCategory(s.db.categoryDao().getAll().first().id); v.addTag("goa trip")
        assertTrue(v.save())
        assertEquals(listOf(old), s.db.entryTagDao().getAll().map { it.tagId })
    }

    @Test fun walletScreenAddsOrdersAndHides() = runComposeUiTest {
        val s = session()
        setContent {
            HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
                val v = remember { vm(WalletsViewModel::class) { WalletsViewModel(s) } }
                WalletsRoute(v)
            }
        }
        waitForTag("wallet-row-Cash")
        onNodeWithTag("wallet-add").performClick()
        onNodeWithTag("wallet-name").performTextReplacement("HDFC")
        onNodeWithTag("wallet-opening").performTextReplacement("12x")
        onNodeWithTag("wallet-save").performClick()
        waitForTag("wallet-error")
        onNodeWithTag("wallet-opening").performTextReplacement("1,500.50")
        onNodeWithTag("wallet-kind-bank").performScrollTo().performClick()
        onNodeWithTag("wallet-save").performClick()
        waitForTag("wallet-row-HDFC")
        assertEquals(150_050, runBlocking { s.wallet("HDFC").openingBalancePaise })

        onNodeWithTag("wallet-order").performClick()
        val first = runBlocking { s.shownWallets().first() }
        onNodeWithTag("move-up-$first").assertIsNotEnabled()
        onNodeWithTag("move-down-$first").performClick()
        waitFor("the new order") { runBlocking { s.shownWallets()[1] } == first }
        onNodeWithTag("wallet-order").performClick()
        onNodeWithTag("wallet-hide-HDFC").performClick()
        waitForTag("wallet-show-HDFC")
    }

    @Test fun tagScreenShowsCountsRenamesAndOpensEntries() = runComposeUiTest {
        val s = session()
        val trip = runBlocking { s.tag("trip").also { s.spend(s.wallet("Cash").id, it) } }
        var opened: String? = null
        setContent {
            HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
                val v = remember { vm(TagsViewModel::class) { TagsViewModel(s) } }
                TagsRoute(v, onShowEntries = { opened = it })
            }
        }
        waitForTag("tag-row-trip")
        onNodeWithTag("tag-row-trip").performClick()
        assertEquals(trip, opened)
        onNodeWithTag("tag-rename-trip").performClick()
        onNodeWithTag("tag-name").performTextReplacement("Goa Trip")
        onNodeWithTag("tag-save").performClick()
        waitForTag("tag-row-goa-trip")
    }
}
