package com.aditya.houseledger.quickadd

import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.WalletKind
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.data.entities.WalletEntity
import com.aditya.houseledger.manage.TagNames
import com.aditya.houseledger.money.parseRupeesToPaise

/** What the parser may match against. [payeeCategory]: lowercased payee to the category it is mostly filed under. */
data class QuickAddContext(
    val wallets: List<WalletEntity>,
    val categories: List<CategoryEntity>,
    val payeeCategory: Map<String, String> = emptyMap(),
)

/** What a sentence says; null means it did not say. */
data class QuickAddResult(
    val kind: EntryKind,
    val amountPaise: Long?,
    val walletId: String?,
    val categoryId: String?,
    val payee: String,
    val tagNames: List<String>,
)

/** Words that stand for a wallet kind or one of the built-in categories. */
object QuickAddAliases {
    val INCOME = setOf("salary", "received", "got", "refund", "credited", "income")

    val WALLETS: Map<String, WalletKind> = buildMap {
        for (w in listOf("upi", "gpay", "phonepe", "paytm", "bhim")) put(w, WalletKind.UPI)
        put("cash", WalletKind.CASH)
        for (w in listOf("card", "credit", "debit")) put(w, WalletKind.CARD)
        for (w in listOf("bank", "neft", "imps", "netbanking")) put(w, WalletKind.BANK)
    }

    val CATEGORIES: Map<String, String> = mapOf(
        "grocery" to "Groceries", "kirana" to "Groceries", "vegetables" to "Groceries", "dmart" to "Groceries",
        "light" to "Electricity", "bijli" to "Electricity",
        "cylinder" to "Gas", "lpg" to "Gas",
        "doctor" to "Medical", "medicine" to "Medical", "pharmacy" to "Medical",
    )

    /** Shops: they say what the category is, but they are still who was paid. */
    val SHOPS = setOf("dmart")
}

/** Turns "845 dmart groceries upi" into form fields, on the phone. Words it doesn't know stay in the payee, so nothing typed is lost. */
object QuickAddParser {
    private val AMOUNT = Regex("""(?:₹|rs\.?|inr)?([0-9][0-9,]*(?:\.[0-9]{0,2})?)(?:₹|rs\.?|/-)?""")
    private val CURRENCY = setOf("₹", "rs", "rs.", "inr")
    private const val MAX_WHOLE_DIGITS = 11
    private const val MAX_NAME_WORDS = 4

    private class Word(val text: String) {
        val lower = text.lowercase()
        var used = false
    }

    /** [kind] fixes the type, for when the user has already picked it. */
    fun parse(text: String, ctx: QuickAddContext, kind: EntryKind? = null): QuickAddResult {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.map(::Word)
        val amount = takeAmount(words)
        val tags = words.filter { it.text.startsWith("#") }.mapNotNull { w -> TagNames.normalise(w.text).also { w.used = true } }.distinct()
        val income = words.filter { !it.used && it.lower in QuickAddAliases.INCOME }
        val actual = kind ?: if (income.isNotEmpty()) EntryKind.INCOME else EntryKind.EXPENSE

        // Before the income words go: "salary" and the user's own "Refund" are also category names.
        val wallet = takeWallet(words, ctx.wallets.filter { !it.archived && it.sync.deletedAt == null })
        val categories = ctx.categories.filter { !it.archived && it.sync.deletedAt == null && it.fits(actual) }
        val named = takeCategory(words, categories)

        if (actual == EntryKind.INCOME) {
            val left = words.filter { !it.used || it in income }
            left.zipWithNext { a, b -> if (a in income && b.lower == "from") b.used = true }
            income.forEach { it.used = true }
        }
        val payee = words.filter { !it.used }.joinToString(" ") { it.text }
        val learned = ctx.payeeCategory[payee.lowercase()]?.takeIf { id -> categories.any { it.id == id } }
        return QuickAddResult(actual, amount, wallet, named ?: learned, payee, tags)
    }

    /** The first number is the amount; later ones stay ("2 cups"). */
    private fun takeAmount(words: List<Word>): Long? {
        for ((i, w) in words.withIndex()) {
            val number = AMOUNT.matchEntire(w.lower)?.groupValues?.get(1)?.trimEnd('.') ?: continue
            if (number.substringBefore('.').count { it.isDigit() } > MAX_WHOLE_DIGITS) continue
            val paise = parseRupeesToPaise(number) ?: continue
            w.used = true
            listOfNotNull(words.getOrNull(i - 1), words.getOrNull(i + 1)).firstOrNull { it.lower in CURRENCY }?.used = true
            return paise
        }
        return null
    }

    private fun takeWallet(words: List<Word>, wallets: List<WalletEntity>): String? {
        val hit = takeName(words, wallets) { it.name } ?: words.firstNotNullOfOrNull { w ->
            val kind = QuickAddAliases.WALLETS[w.lower]?.takeIf { !w.used } ?: return@firstNotNullOfOrNull null
            wallets.firstOrNull { it.kind == kind }
        } ?: return null
        words.filter { QuickAddAliases.WALLETS[it.lower] == hit.kind }.forEach { it.used = true } // "credit card" is one thing
        return hit.id
    }

    private fun takeCategory(words: List<Word>, categories: List<CategoryEntity>): String? {
        takeName(words, categories) { it.name }?.let { return it.id }
        for (w in words) {
            if (w.used) continue
            val name = QuickAddAliases.CATEGORIES[w.lower] ?: QuickAddAliases.CATEGORIES[singular(w.lower)] ?: continue
            val category = categories.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: continue
            if (w.lower !in QuickAddAliases.SHOPS) w.used = true
            return category.id
        }
        return null
    }

    /** Finds a row whose whole name was typed, the longest name first, and marks its words as used. */
    private fun <T> takeName(words: List<Word>, rows: List<T>, name: (T) -> String): T? {
        val names = rows.map { row -> row to name(row).lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() } }
            .filter { it.second.size in 1..MAX_NAME_WORDS }.sortedByDescending { it.second.size }
        for ((row, parts) in names) {
            for (start in 0..words.size - parts.size) {
                val slice = words.subList(start, start + parts.size)
                if (slice.none { it.used } && slice.indices.all { singular(slice[it].lower) == singular(parts[it]) }) {
                    slice.forEach { it.used = true }
                    return row
                }
            }
        }
        return null
    }

    private fun singular(word: String): String = when {
        word.length > 4 && word.endsWith("ies") -> word.dropLast(3) + "y"
        word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
        else -> word
    }

    private fun CategoryEntity.fits(entry: EntryKind) = when (entry) {
        EntryKind.EXPENSE -> kind != CategoryKind.INCOME
        EntryKind.INCOME -> kind != CategoryKind.EXPENSE
        else -> false
    }
}
