package com.aditya.houseledger.ui.switching

import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.testSessionManager
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.Ids
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.seedLedger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class WalletAdjusterTest {
    private val dir = Files.createTempDirectory("adjuster-test").toFile()
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val sessions = testSessionManager(dir, clock, FakeCloudStore { clock.now })

    @AfterTest fun tearDown() {
        runBlocking { sessions.signOut() }
        dir.deleteRecursively()
    }

    private fun seeded(): Pair<AccountSession, Ids> = runBlocking {
        val s = sessions.signIn(SignedInUser("uA", "Asha", "a@example.com"))
        s to seedLedger(s.db, clock)
    }

    private suspend fun AccountSession.adjustments() =
        db.entryDao().getAll().filter { it.kind == EntryKind.ADJUSTMENT && it.sync.deletedAt == null && it.note.startsWith("Balance set to") }

    @Test fun adjusterAddsSignedDifferences() = runBlocking {
        val (s, ids) = seeded()
        // Cash in the seed: +2000 transfer in, -62 milk, -100 old medical, -50 adjustment = 1,788.
        val cash = s.ledger.walletBalance(ids.cash)
        val bank = s.ledger.walletBalance(ids.bank)
        val spentBefore = s.ledger.allTimeSummary()

        val added = WalletAdjuster(s).adjust(mapOf(ids.cash to cash + 250_00, ids.bank to bank))

        assertEquals(1, added) // Bank was equal: nothing for it
        val adj = s.adjustments().single()
        assertEquals(ids.cash, adj.walletId)
        assertEquals(250_00L, adj.amountPaise)
        assertEquals("Balance set to ${formatInr(cash + 250_00)}", adj.note)
        assertEquals(cash + 250_00, s.ledger.walletBalance(ids.cash))
        assertEquals(bank, s.ledger.walletBalance(ids.bank))
        assertEquals(spentBefore, s.ledger.allTimeSummary()) // adjustments are neither spent nor added
    }

    @Test fun aNegativeTargetAddsANegativeAdjustment() = runBlocking {
        val (s, ids) = seeded()
        // UPI in the seed is already below zero (-865): a lower target adds a negative adjustment.
        assertEquals(-865_00L, s.ledger.walletBalance(ids.upi))
        WalletAdjuster(s).adjust(mapOf(ids.upi to -1_000_00))
        assertEquals(-1_000_00L, s.ledger.walletBalance(ids.upi))
        assertEquals(1, s.adjustments().size)
        assertEquals(-135_00L, s.adjustments().single().amountPaise)
    }

    @Test fun repeatingTheSameCallAddsNothingTwice() = runBlocking {
        val (s, ids) = seeded()
        val adjuster = WalletAdjuster(s)
        val target = mapOf(ids.cash to 1_250_00L)
        assertEquals(1, adjuster.adjust(target))
        assertEquals(0, adjuster.adjust(target)) // a double tap or a retry
        assertEquals(0, WalletAdjuster(s).adjust(target)) // even from a new instance
        assertEquals(1, s.adjustments().size)
        assertEquals(1_250_00L, s.ledger.walletBalance(ids.cash))
    }

    @Test fun twoCallsAtTheSameTimeAddOnce() = runBlocking {
        val (s, ids) = seeded()
        val adjuster = WalletAdjuster(s)
        val results = (1..4).map { async { adjuster.adjust(mapOf(ids.cash to 5_000_00L)) } }.awaitAll()
        assertEquals(1, results.sum())
        assertEquals(1, s.adjustments().size)
        assertEquals(5_000_00L, s.ledger.walletBalance(ids.cash))
    }

    @Test fun unknownWalletsAreIgnored() = runBlocking {
        val (s, _) = seeded()
        assertEquals(0, WalletAdjuster(s).adjust(mapOf("no-such-wallet" to 1_00L)))
        assertEquals(0, s.adjustments().size)
    }

    @Test fun anEmptyFieldIsNotZero() {
        assertEquals(TypedAmount.NotEntered, parseTypedAmount(""))
        assertEquals(TypedAmount.NotEntered, parseTypedAmount("   "))
        assertEquals(TypedAmount.Valid(0), parseTypedAmount("0"))
    }

    @Test fun typedAmountsAreExactPaise() {
        assertEquals(TypedAmount.Valid(125_000), parseTypedAmount("1,250"))
        assertEquals(TypedAmount.Valid(125_050), parseTypedAmount("1,250.5"))
        assertEquals(TypedAmount.Valid(-30_000), parseTypedAmount("-300"))
        assertEquals(TypedAmount.Valid(-30_000), parseTypedAmount("\u2212300"))
        assertEquals(TypedAmount.Valid(1), parseTypedAmount("0.01"))
        assertEquals(TypedAmount.Invalid, parseTypedAmount("1.234"))
        assertEquals(TypedAmount.Invalid, parseTypedAmount("abc"))
        assertEquals(TypedAmount.Invalid, parseTypedAmount("--5"))
        assertEquals(TypedAmount.Invalid, parseTypedAmount("5-"))
        assertEquals(TypedAmount.Invalid, parseTypedAmount("99999999999999999999"))
    }
}
