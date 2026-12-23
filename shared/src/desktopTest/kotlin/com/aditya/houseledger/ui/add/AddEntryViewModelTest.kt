package com.aditya.houseledger.ui.add

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HistoryReason
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.testSessionManager
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.ScreenThread
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AddEntryViewModelTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val clock = FixedClock(noonIst("2026-12-10"))
    private val cloud = FakeCloudStore { clock.now }

    @Before fun mainDispatcher() = Dispatchers.setMain(ScreenThread)

    private val store = ViewModelStore()
    private val sessions = mutableListOf<AccountSession>()

    /** View models stop (and their scopes cancel) while Main is still set, then the databases close. */
    @After fun tearDown() {
        store.clear()
        runBlocking { sessions.forEach { it.shutdown() } }
        Dispatchers.resetMain()
    }

    private suspend fun session(): AccountSession {
        val s = testSessionManager(tmp.root, clock, cloud).signIn(SignedInUser("A", "Asha Rao", "a@example.com"))
        s.bootstrap.ensure(s.user)
        sessions += s
        return s
    }

    private var n = 0
    private fun vm(s: AccountSession, editId: String? = null, remember: (suspend (String) -> Unit)? = null): AddEntryViewModel =
        ViewModelProvider.create(store, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras) =
                (if (remember == null) AddEntryViewModel(s, editId, fixtureZone) else AddEntryViewModel(s, editId, fixtureZone, remember)) as T
        })["vm${n++}", AddEntryViewModel::class]

    private suspend fun AddEntryViewModel.ready(): AddEntryUi = withTimeout(20_000) { ui.first { !it.loading } }

    private fun AddEntryViewModel.typeAmount(s: String) = s.forEach { press(if (it == '.') PadKey.Dot else PadKey.Digit(it - '0')) }

    @Test fun categoriesMostUsedFirstAndFilteredByKind() = runBlocking {
        val s = session()
        val cats = s.db.categoryDao().getAll().sortedBy { it.sortOrder }
        val wallet = s.db.walletDao().getAll().first()
        fun cat(n: String) = cats.first { it.name == n }
        // Medical x3, Water x1 (inside window); Rent x5 but 100 days ago (outside window); Gas used only once, deleted.
        repeat(3) { s.entries.add(EntryDraft(EntryKind.EXPENSE, 100, wallet.id, categoryId = cat("Medical").id, occurredAt = noonIst("2026-12-01"))) }
        s.entries.add(EntryDraft(EntryKind.EXPENSE, 100, wallet.id, categoryId = cat("Water").id, occurredAt = noonIst("2026-12-02")))
        repeat(5) { s.entries.add(EntryDraft(EntryKind.EXPENSE, 100, wallet.id, categoryId = cat("Rent").id, occurredAt = noonIst("2026-08-01"))) }
        val gone = s.entries.add(EntryDraft(EntryKind.EXPENSE, 100, wallet.id, categoryId = cat("Gas").id, occurredAt = noonIst("2026-12-03")))
        s.entries.softDelete(gone)
        // An archived category and a BOTH category.
        val now = clock.now
        s.db.categoryDao().insert(CategoryEntity("arch", cats.first().householdId, "Old", "x", CategoryKind.EXPENSE, 50, true, SyncMeta(now, "A")))
        s.db.categoryDao().insert(CategoryEntity("both", cats.first().householdId, "Gift", "x", CategoryKind.BOTH, 51, false, SyncMeta(now, "A")))

        val v = vm(s)
        val expense = v.ready().categories.map { it.name }
        assertEquals(listOf("Medical", "Water"), expense.take(2))
        assertFalse("Old" in expense)
        assertFalse("Salary" in expense)
        assertTrue("Gift" in expense)
        assertEquals(expense.drop(2), expense.drop(2).sortedBy { n -> cats.firstOrNull { it.name == n }?.sortOrder ?: 51 })
        v.setKind(EntryKind.INCOME)
        val income = v.ui.value.categories.map { it.name }
        assertEquals(setOf("Salary", "Deposit", "Gift"), income.toSet())
        assertEquals(listOf("Salary", "Deposit", "Gift"), income)
    }

    @Test fun walletDefaultsToLastUsed() = runBlocking {
        val s = session()
        val wallets = s.db.walletDao().getAll().sortedBy { it.sortOrder }
        assertEquals(wallets.first().id, vm(s).ready().form.walletId)
        val upi = wallets.first { it.name == "UPI" }
        s.db.syncStateDao().upsert(SyncStateEntity("ui.lastWalletId", upi.id))
        assertEquals(upi.id, vm(s).ready().form.walletId)
        // A stored id that no longer exists falls back to the first wallet.
        s.db.syncStateDao().upsert(SyncStateEntity("ui.lastWalletId", "gone"))
        assertEquals(wallets.first().id, vm(s).ready().form.walletId)
    }

    @Test fun saveAddsAndRemembersWallet() = runBlocking {
        val s = session()
        val v = vm(s)
        v.ready()
        assertFalse(v.isDirty)
        val card = s.db.walletDao().getAll().first { it.name == "Card" }
        val groceries = s.db.categoryDao().getAll().first { it.name == "Groceries" }
        assertFalse(v.save())
        assertEquals(setOf(Field.AMOUNT, Field.CATEGORY), v.ui.value.form.errors.keys)
        v.typeAmount("845.5")
        v.setCategory(groceries.id)
        v.setWallet(card.id)
        v.setNote("weekly shop")
        assertTrue(v.isDirty)
        assertTrue(v.save())
        val e = s.db.entryDao().getAll().single()
        assertEquals(84550L, e.amountPaise)
        assertEquals(card.id, e.walletId)
        assertEquals(groceries.id, e.categoryId)
        assertEquals("weekly shop", e.note)
        assertEquals(card.id, s.db.syncStateDao().getByKey("ui.lastWalletId")?.value)
    }

    @Test fun savedEntryReportsSuccessEvenIfRememberingTheWalletFails() = runBlocking {
        val s = session()
        val v = vm(s, remember = { throw java.io.IOException("disk full") })
        v.ready()
        v.typeAmount("120")
        v.setCategory(s.db.categoryDao().getAll().first { it.name == "Groceries" }.id)
        assertTrue(v.save())
        assertNull(v.ui.value.error)
        assertEquals(1, s.db.entryDao().getAll().size)
        assertFalse(v.ui.value.saving)
    }

    @Test fun secondSaveAfterASuccessfulOneIsRefusedAndWritesNothing() = runBlocking {
        val s = session()
        val v = vm(s)
        v.ready()
        v.typeAmount("120")
        v.setCategory(s.db.categoryDao().getAll().first { it.name == "Groceries" }.id)
        assertTrue(v.save())
        assertTrue(v.ui.value.saved)
        assertFalse(v.save())
        assertEquals(1, s.db.entryDao().getAll().size)
    }

    @Test fun cancellingTheCallerAfterTheWriteStillLatchesAndRefusesAnotherSave() = runBlocking {
        val s = session()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val v = vm(s, remember = { gate.await() })
        v.ready()
        v.typeAmount("120")
        v.setCategory(s.db.categoryDao().getAll().first { it.name == "Groceries" }.id)
        val caller = kotlinx.coroutines.GlobalScope.launch { v.save() }
        withTimeout(20_000) { v.ui.first { it.saved } }
        caller.cancel()
        caller.join()
        gate.complete(Unit)
        withTimeout(20_000) { v.ui.first { !it.saving } }
        assertTrue(v.ui.value.saved)
        assertFalse(v.save())
        assertEquals(1, s.db.entryDao().getAll().size)
    }

    @Test fun transferSavesWithoutCategory() = runBlocking {
        val s = session()
        val w = s.db.walletDao().getAll().sortedBy { it.sortOrder }
        val v = vm(s)
        v.ready()
        v.setKind(EntryKind.TRANSFER)
        v.typeAmount("500")
        assertFalse(v.save())
        assertEquals("Pick a different wallet", v.ui.value.form.errors[Field.TO_WALLET])
        v.setToWallet(w[1].id)
        assertTrue(v.save())
        val e = s.db.entryDao().getAll().single()
        assertEquals(EntryKind.TRANSFER, e.kind)
        assertNull(e.categoryId)
        assertEquals(w[1].id, e.toWalletId)
    }

    @Test fun editLoadsAndUpdatesWithHistory() = runBlocking {
        val s = session()
        val wallet = s.db.walletDao().getAll().first()
        val cat = s.db.categoryDao().getAll().first { it.name == "Medical" }
        val id = s.entries.add(
            EntryDraft(EntryKind.EXPENSE, 84505, wallet.id, categoryId = cat.id, payee = "Apollo", note = "tablets", occurredAt = noonIst("2026-12-05")),
        )
        val v = vm(s, id)
        val f = v.ready().form
        assertEquals(id, f.editingId)
        assertEquals("845.05", f.amount.text)
        assertEquals("tablets", f.note)
        assertEquals("Apollo", f.payee)
        assertEquals(noonIst("2026-12-05"), f.occurredAt)
        assertFalse(v.isDirty)
        clock.now += 1000
        v.typeAmount("0") // 845.050 -> ignored (two decimals), still clean
        assertFalse(v.isDirty)
        v.setNote("tablets and syrup")
        assertTrue(v.isDirty)
        assertTrue(v.save())
        val after = s.db.entryDao().getAll().single()
        assertEquals("tablets and syrup", after.note)
        assertEquals(84505L, after.amountPaise)
        assertEquals(id, after.id)
        assertEquals(listOf(HistoryReason.EDIT), s.entries.historyOf(id).map { it.reason })
    }

    @Test fun tagsByNameReuseExisting() = runBlocking {
        val s = session()
        val cat = s.db.categoryDao().getAll().first()
        val first = vm(s)
        first.ready()
        first.typeAmount("10"); first.setCategory(cat.id)
        first.addTag("Diwali")
        assertTrue(first.save())
        val tagId = s.db.tagDao().getAll().single().id

        val second = vm(s)
        second.ready()
        second.typeAmount("20"); second.setCategory(cat.id)
        second.addTag("#diwali"); second.addTag("Trip")
        assertTrue(second.save())
        val tags = s.db.tagDao().getAll()
        assertEquals(2, tags.size)
        assertEquals(setOf("diwali", "trip"), tags.map { it.name }.toSet())
        val links = s.db.entryTagDao().getAll()
        assertEquals(3, links.size)
        assertEquals(2, links.count { it.tagId == tagId })

        // Editing shows the tag names and keeps them.
        val editId = s.db.entryDao().getAll().first { it.amountPaise == 2000L }.id
        val edit = vm(s, editId)
        assertEquals(setOf("diwali", "trip"), edit.ready().form.tagNames.toSet())
    }
}
