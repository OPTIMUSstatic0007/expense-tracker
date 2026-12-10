package com.aditya.houseledger.legacy

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.household.HouseholdBootstrap
import com.aditya.houseledger.testing.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class WalletResolverTest {
    private lateinit var db: HouseLedgerDatabase
    private val clock = FixedClock(noonIst("2026-12-10"))

    @BeforeTest fun setUp() { db = testDb() }
    @AfterTest fun tearDown() { db.close() }

    @Test
    fun appliesSpecDefaultsAndCreatesOtherOnce(): Unit = runBlocking {
        val ids = seedLedger(db, clock)
        val resolver = WalletResolver(db, HouseholdBootstrap(db, clock, SeqIds("r")))

        assertEquals(ResolvedWallet(ids.upi, WalletOutcome.MATCHED), resolver.resolve(" GPay ", EntryKind.EXPENSE))
        assertEquals(ResolvedWallet(ids.bank, WalletOutcome.DEFAULT_BANK), resolver.resolve("", EntryKind.INCOME))
        assertEquals(ResolvedWallet(ids.cash, WalletOutcome.DEFAULT_CASH), resolver.resolve("  ", EntryKind.EXPENSE))
        val other = resolver.resolve("Mom", EntryKind.EXPENSE)
        assertEquals(WalletOutcome.OTHER, other.outcome)
        assertEquals(WalletKind.OTHER, db.walletDao().getById(other.walletId)!!.kind)
        assertEquals(other.walletId, resolver.resolve("Dad", EntryKind.INCOME).walletId)
        assertEquals(1, db.walletDao().getAll().count { it.kind == WalletKind.OTHER })
    }

    @Test
    fun matchedKindWithNoLiveWalletFallsBackToOther(): Unit = runBlocking {
        val ids = seedLedger(db, clock)
        val card = db.walletDao().getById(ids.card)!!
        db.walletDao().upsert(card.copy(archived = true))
        val r = WalletResolver(db, HouseholdBootstrap(db, clock, SeqIds("r"))).resolve("Credit Card", EntryKind.EXPENSE)
        assertEquals(WalletOutcome.OTHER, r.outcome)
    }
}
