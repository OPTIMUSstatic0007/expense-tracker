package com.aditya.houseledger.ui.home

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.testSessionManager
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.ScreenThread
import com.aditya.houseledger.testing.fixtureZone
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.seedLedger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HomeViewModelTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val clock = FixedClock(noonIst("2026-12-10"))
    private val cloud = FakeCloudStore { clock.now }
    @Before fun mainDispatcher() = Dispatchers.setMain(ScreenThread)

    private val store = androidx.lifecycle.ViewModelStore()
    private val sessions = mutableListOf<AccountSession>()

    /** View models stop and the databases close while Main is still set; only then is Main reset. */
    @After fun tearDown() {
        store.clear()
        runBlocking { sessions.forEach { it.shutdown() } }
        Dispatchers.resetMain()
    }

    private suspend fun session(): AccountSession =
        testSessionManager(tmp.root, clock, cloud).signIn(SignedInUser("A", "Asha Rao", "a@example.com")).also { sessions += it }

    private var vmCount = 0
    private fun vm(s: AccountSession, beforeRefresh: suspend () -> Unit = {}): HomeViewModel =
        androidx.lifecycle.ViewModelProvider.create(store, object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras) =
                HomeViewModel(s, fixtureZone, beforeRefresh = beforeRefresh, dayCheckMs = 50) as T
        })["home${vmCount++}", HomeViewModel::class]

    private suspend fun HomeViewModel.loaded(): HomeUiState = withTimeout(20_000) { state.first { !it.loading } }

    private suspend fun AccountSession.addExpense(at: Long, paise: Long = 100) {
        val wallet = db.walletDao().getAll().first()
        val category = db.categoryDao().getAll().first()
        entries.add(EntryDraft(kind = EntryKind.EXPENSE, amountPaise = paise, walletId = wallet.id, categoryId = category.id, occurredAt = at))
    }

    @Test fun dayTotalComesFromSqlAcrossPages() = runBlocking {
        val s = session()
        s.bootstrap.ensure(s.user)
        val dayD = noonIst("2026-12-05")
        // Newest first: 60 newer entries fill most of page 1, then day D straddles the page boundary.
        repeat(55) { s.addExpense(noonIst("2026-12-09") + it * 1000L, 10) }
        repeat(10) { s.addExpense(dayD + it * 1000L, 1_000) } // 5 on page 1, 5 on page 2
        repeat(65) { s.addExpense(noonIst("2026-11-01") + it * 1000L, 10) }
        val vm = vm(s)
        val first = vm.loaded()
        assertEquals(60, first.sections.sumOf { it.entries.size })
        val section = first.sections.single { it.date == "2026-12-05" }
        assertEquals(5, section.entries.size)
        assertEquals(10_000L, section.total.spentPaise)
        assertTrue(first.canLoadMore)
        vm.loadMore()
        val second = withTimeout(20_000) { vm.state.first { it.sections.sumOf { s -> s.entries.size } > 60 } }
        assertEquals(10, second.sections.single { it.date == "2026-12-05" }.entries.size)
        assertEquals(10_000L, second.sections.single { it.date == "2026-12-05" }.total.spentPaise)
    }

    @Test fun keysetPagingHasNoDuplicatesOrGaps() = runBlocking {
        val s = session()
        s.bootstrap.ensure(s.user)
        val same = noonIst("2026-12-02")
        repeat(150) { s.addExpense(noonIst("2026-11-01") + it * 60_000L) }
        repeat(50) { s.addExpense(same) }
        val expected = s.db.entryDao().getAll()
            .sortedWith(compareByDescending<com.aditya.houseledger.data.entities.EntryEntity> { it.occurredAt }.thenByDescending { it.id })
            .map { it.id }
        assertEquals(200, expected.size)
        val vm = vm(s)
        var st = vm.loaded()
        while (st.canLoadMore) {
            val before = st.sections.sumOf { it.entries.size }
            vm.loadMore()
            st = withTimeout(20_000) { vm.state.first { it.sections.sumOf { x -> x.entries.size } > before } }
        }
        val ids = st.sections.flatMap { it.entries }.map { it.id }
        assertEquals(200, ids.toSet().size)
        assertEquals(expected, ids)
    }

    @Test fun balanceAndMonthFiguresFromSql() = runBlocking {
        val s = session()
        val ids = seedLedger(s.db, clock)
        val st = vm(s).loaded()
        assertEquals(44_58_300L, st.balancePaise)
        assertEquals(2_24_700L, st.monthSpentPaise)
        assertEquals(42_00_000L, st.monthAddedPaise)
        assertEquals(setOf("Cash", "Bank", "UPI", "Card"), st.wallets.map { it.name }.toSet())
        assertEquals(1_78_800L, st.wallets.single { it.walletId == ids.cash }.balancePaise)
        assertEquals("Asha", st.greetingName)
        assertEquals(null, st.topBudget)
        assertTrue(st.showBackupReminder)
        val today = st.sections.single { it.date == "2026-12-10" }
        assertEquals("Today", today.label)
        assertEquals(90_700L, today.total.spentPaise)
    }

    @Test fun transfersAndAdjustmentsNotSpending() = runBlocking {
        val s = session()
        seedLedger(s.db, clock)
        val st = vm(s).loaded()
        val dec5 = st.sections.single { it.date == "2026-12-05" } // transfer only
        assertEquals(0L, dec5.total.spentPaise)
        assertEquals(0L, dec5.total.addedPaise)
        val dec1 = st.sections.single { it.date == "2026-12-01" } // adjustment only
        assertEquals(0L, dec1.total.spentPaise)
        assertEquals(0L, dec1.total.addedPaise)
        assertFalse(st.sections.any { it.date == "2026-12-08" }) // soft-deleted
    }

    @Test fun archivedWalletsAreNotListed() = runBlocking {
        val s = session()
        val ids = seedLedger(s.db, clock)
        val card = s.db.walletDao().getAll().single { it.id == ids.card }
        s.db.walletDao().upsert(card.copy(archived = true))
        assertTrue(s.ledger.walletBalances().none { it.walletId == ids.card })
    }

    @Test fun failedRefreshKeepsCollectorAliveAndLaterChangeRefreshes() = runBlocking {
        val s = session()
        s.bootstrap.ensure(s.user)
        s.addExpense(noonIst("2026-12-09"))
        var failNext = false
        val vm = vm(s) { if (failNext) { failNext = false; error("disk gone") } }
        assertEquals(1, vm.loaded().sections.sumOf { it.entries.size })
        failNext = true
        s.addExpense(noonIst("2026-12-09") + 1000)
        val failed = withTimeout(20_000) { vm.state.first { it.error != null } }
        assertEquals(1, failed.sections.sumOf { it.entries.size })
        s.addExpense(noonIst("2026-12-09") + 2000)
        val ok = withTimeout(20_000) { vm.state.first { it.error == null && it.sections.sumOf { x -> x.entries.size } == 3 } }
        assertEquals(null, ok.error)
    }

    @Test fun aBackupHidesItsReminderWithoutAnyEntryChanging() = runBlocking {
        val s = session()
        seedLedger(s.db, clock)
        val vm = vm(s)
        assertTrue(vm.loaded().showBackupReminder)
        com.aditya.houseledger.session.BackupLog(s.db).recordOffPhoneExport(clock.now)
        withTimeout(20_000) { vm.state.first { !it.showBackupReminder } }
        Unit
    }

    @Test fun midnightMovesTodayAndTheMonth() = runBlocking {
        val s = session()
        seedLedger(s.db, clock)
        val vm = vm(s)
        assertEquals("Today", vm.loaded().sections.single { it.date == "2026-12-10" }.label)
        clock.now = noonIst("2026-12-11")
        withTimeout(20_000) { vm.state.first { st -> st.sections.single { it.date == "2026-12-10" }.label == "Yesterday" } }
        clock.now = noonIst("2027-01-01")
        withTimeout(20_000) { vm.state.first { it.monthSpentPaise == 20_00L } } // only the 2 January entry
        Unit
    }
}
