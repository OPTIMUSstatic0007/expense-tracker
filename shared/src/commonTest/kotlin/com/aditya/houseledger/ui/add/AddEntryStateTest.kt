package com.aditya.houseledger.ui.add

import com.aditya.houseledger.data.EntryKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AddEntryStateTest {
    private fun base(kind: EntryKind = EntryKind.EXPENSE) =
        AddEntryState(kind = kind, walletId = "w1", occurredAt = 0L)

    private fun AddEntryState.typed(s: String) = s.fold(this) { st, c ->
        st.press(if (c == '.') PadKey.Dot else PadKey.Digit(c - '0'))
    }

    @Test fun validation() {
        assertEquals(mapOf(Field.AMOUNT to "Enter an amount", Field.CATEGORY to "Pick a category"), base().validate())
        assertEquals(mapOf(Field.CATEGORY to "Pick a category"), base().typed("5").validate())
        assertEquals(emptyMap(), base().typed("5").withCategory("c1").validate())
        assertEquals(mapOf(Field.CATEGORY to "Pick a category"), base(EntryKind.INCOME).typed("5").validate())
        // Transfer needs no category but a different destination.
        val t = base(EntryKind.TRANSFER).typed("5")
        assertEquals(mapOf(Field.TO_WALLET to "Pick a different wallet"), t.validate())
        assertEquals(mapOf(Field.TO_WALLET to "Pick a different wallet"), t.withToWallet("w1").validate())
        assertEquals(emptyMap(), t.withToWallet("w2").validate())
        // Zero amount.
        assertEquals("Enter an amount", base().withCategory("c1").validate()[Field.AMOUNT])
        assertEquals("Enter an amount", base().withCategory("c1").typed("0.").validate()[Field.AMOUNT])
    }

    @Test fun reducersClearTheirOwnError() {
        val failed = base().copy(errors = base().validate())
        assertTrue(Field.AMOUNT in failed.errors)
        assertTrue(Field.AMOUNT !in failed.press(PadKey.Digit(1)).errors)
        assertTrue(Field.CATEGORY in failed.press(PadKey.Digit(1)).errors)
        assertTrue(Field.CATEGORY !in failed.withCategory("c1").errors)
    }

    @Test fun kindSwitchDropsIncompatibleChoices() {
        val s = base().withCategory("c1").withKind(EntryKind.INCOME)
        assertEquals(null, s.categoryId)
        val t = base(EntryKind.TRANSFER).withToWallet("w2").withKind(EntryKind.EXPENSE)
        assertEquals(null, t.toWalletId)
        assertEquals("c1", base().withCategory("c1").withKind(EntryKind.EXPENSE).categoryId)
    }

    @Test fun tagsAreTrimmedAndDeduplicated() {
        val s = base().addTag(" #Diwali ").addTag("diwali").addTag("  ").addTag("trip")
        assertEquals(listOf("Diwali", "trip"), s.tagNames)
        assertEquals(listOf("trip"), s.removeTag("diwali").tagNames)
    }

    @Test fun saveLabelShowsAmount() {
        assertEquals("Save", base().saveLabel)
        assertEquals("Save ₹845", base().typed("845").saveLabel)
        assertEquals("Save ₹1,23,456.50", base().typed("123456.5").saveLabel)
        assertEquals("Save", base().typed("0.").saveLabel)
    }
}
