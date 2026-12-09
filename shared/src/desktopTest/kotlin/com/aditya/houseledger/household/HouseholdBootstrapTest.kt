package com.aditya.houseledger.household

import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.MemberRole
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.SeqIds
import com.aditya.houseledger.testing.fixtureUser
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class HouseholdBootstrapTest {
    @Test fun ensureIsIdempotent() = runBlocking {
        val db = testDb()
        val boot = HouseholdBootstrap(db, FixedClock(1_000L), SeqIds())
        val first = boot.ensure(fixtureUser)
        val second = boot.ensure(fixtureUser)
        assertEquals(first, second)
        val households = db.householdDao().observeAll().first()
        assertEquals(1, households.size)
        assertEquals("Aditya's home", households.single().name)
        assertEquals(4, db.walletDao().observeAll().first().size)
        assertEquals(10, db.categoryDao().observeAll().first().size)
        assertEquals(listOf(MemberRole.OWNER), db.memberDao().observeAll().first().map { it.role })
    }

    @Test fun defaultsMatchSpec() = runBlocking {
        val db = testDb()
        HouseholdBootstrap(db, FixedClock(1_000L), SeqIds()).ensure(fixtureUser)
        val wallets = db.walletDao().observeAll().first().sortedBy { it.sortOrder }
        assertEquals(listOf("Cash", "Bank", "UPI", "Card"), wallets.map { it.name })
        assertEquals(listOf(WalletKind.CASH, WalletKind.BANK, WalletKind.UPI, WalletKind.CARD), wallets.map { it.kind })
        assertEquals(listOf(0, 1, 2, 3), wallets.map { it.sortOrder })
        val cats = db.categoryDao().observeAll().first().sortedBy { it.sortOrder }
        assertEquals("Groceries", cats.first().name)
        assertEquals("\uD83D\uDED2", cats.first().emoji)
        assertEquals(8, cats.count { it.kind == CategoryKind.EXPENSE })
        assertEquals(listOf("Salary", "Deposit"), cats.filter { it.kind == CategoryKind.INCOME }.map { it.name })
    }
}
