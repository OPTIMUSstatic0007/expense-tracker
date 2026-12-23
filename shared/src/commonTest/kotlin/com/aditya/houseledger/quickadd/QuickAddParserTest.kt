package com.aditya.houseledger.quickadd

import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.EntryKind.EXPENSE
import com.aditya.houseledger.data.EntryKind.INCOME
import com.aditya.houseledger.data.SyncMeta
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.WalletEntity
import kotlin.test.Test
import kotlin.test.assertEquals

class QuickAddParserTest {
    private val meta = SyncMeta(1, "u")
    private fun wallet(name: String, kind: WalletKind, archived: Boolean = false) = WalletEntity(name, "h", name, kind, 0, 0, archived, meta)
    private fun category(name: String, kind: CategoryKind, archived: Boolean = false) = CategoryEntity(name, "h", name, "", kind, 0, archived, meta)

    private val wallets = listOf(wallet("Cash", WalletKind.CASH), wallet("Bank", WalletKind.BANK), wallet("UPI", WalletKind.UPI), wallet("Card", WalletKind.CARD))
    private val categories = listOf("Groceries", "Electricity", "Water", "Gas", "Maintenance", "Medical", "Rent", "Miscellaneous").map { category(it, CategoryKind.EXPENSE) } +
        listOf("Salary", "Deposit").map { category(it, CategoryKind.INCOME) }
    private val ctx = QuickAddContext(wallets, categories, mapOf("dmart" to "Groceries", "mseb" to "Electricity"))

    private fun check(text: String, kind: EntryKind, paise: Long?, wallet: String?, category: String?, payee: String, vararg tags: String, ctx: QuickAddContext = this.ctx) =
        assertEquals(QuickAddResult(kind, paise, wallet, category, payee, tags.toList()), QuickAddParser.parse(text, ctx), "\"$text\"")

    @Test fun phraseTable() {
        check("groceries 845 upi dmart", EXPENSE, 84_500, "UPI", "Groceries", "dmart")
        check("845 dmart", EXPENSE, 84_500, null, "Groceries", "dmart")
        check("1,200.50 rent", EXPENSE, 120_050, null, "Rent", "")
        check("got 5000 from dad", INCOME, 500_000, null, null, "dad")
        check("salary 45000 bank", INCOME, 4_500_000, "Bank", "Salary", "")
        check("petrol 500 card", EXPENSE, 50_000, "Card", null, "petrol")
        check("gpay 250 milk #home", EXPENSE, 25_000, "UPI", null, "milk", "home")
        check("₹99 chai 2 cups", EXPENSE, 9_900, null, null, "chai 2 cups")
        check("", EXPENSE, null, null, null, "")
    }

    @Test fun otherWaysToTypeTheSameThing() {
        for (t in listOf("845 MSEB", "Rs845 MSEB", "rs. 845 MSEB", "845rs MSEB", "₹ 845 MSEB", "MSEB 845/-", "845. MSEB")) check(t, EXPENSE, 84_500, null, "Electricity", "MSEB")
        check("500 credit card shoes", EXPENSE, 50_000, "Card", null, "shoes")
        check("bijli 1340 netbanking", EXPENSE, 134_000, "Bank", "Electricity", "")
        check("300 medicines Apollo", EXPENSE, 30_000, null, "Medical", "Apollo")
        check("123456789012 parcel", EXPENSE, null, null, null, "123456789012 parcel") // too long for an amount
    }

    @Test fun archivedCategoryIgnored() {
        val hidden = ctx.copy(categories = listOf(category("Rent", CategoryKind.EXPENSE, archived = true)), payeeCategory = mapOf("rent" to "Rent"))
        check("9000 rent", EXPENSE, 900_000, null, null, "rent", ctx = hidden)
    }

    @Test fun customWalletNameWins() {
        val own = ctx.copy(wallets = wallets + wallet("HDFC", WalletKind.BANK) + wallet("HDFC Credit", WalletKind.CARD))
        check("500 hdfc shoes", EXPENSE, 50_000, "HDFC", null, "shoes", ctx = own)
        check("500 hdfc credit shoes", EXPENSE, 50_000, "HDFC Credit", null, "shoes", ctx = own)
    }

    @Test fun ownCategoriesMatch() {
        val own = ctx.copy(categories = categories + category("Eating out", CategoryKind.EXPENSE) + category("Refund", CategoryKind.INCOME))
        check("450 eating out Swiggy", EXPENSE, 45_000, null, "Eating out", "Swiggy", ctx = own)
        check("refund 700 from Amazon", INCOME, 70_000, null, "Refund", "Amazon", ctx = own)
    }

    @Test fun aChosenTypeIsKept() {
        assertEquals("Deposit" to INCOME, QuickAddParser.parse("deposit 500", ctx, INCOME).let { it.categoryId to it.kind })
        assertEquals(QuickAddResult(EXPENSE, 50_000, null, null, "got shoes", emptyList()), QuickAddParser.parse("got shoes 500", ctx, EXPENSE))
    }
}
