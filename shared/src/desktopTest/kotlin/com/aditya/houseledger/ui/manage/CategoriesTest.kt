@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.manage

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.manage.CategoryDraft
import com.aditya.houseledger.manage.CategoryRepository
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.addOneEntry
import com.aditya.houseledger.ui.add.AddEntrySheetHost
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CategoriesTest : HealthHarness() {
    private suspend fun AccountSession.named(name: String): CategoryEntity = db.categoryDao().getAll().single { it.name == name }

    private suspend fun AccountSession.spend(categoryId: String) = entries.add(
        EntryDraft(EntryKind.EXPENSE, 5_000, db.walletDao().getAll().first().id, categoryId = categoryId, occurredAt = clock.nowMs()),
    )

    private suspend fun ready(v: AddEntryViewModel) = withTimeout(20_000) { v.ui.first { !it.loading } }

    @Test fun addedCategoryIsCleanedUpGoesLastAndSyncs() = runBlocking {
        val s = session(); s.addOneEntry() // also registers the household, which syncing needs
        s.engine.syncOnce()
        val last = s.db.categoryDao().getAll().maxOf { it.sortOrder }
        val id = CategoryRepository(s).add(CategoryDraft("  My   loan ", " ", CategoryKind.BOTH))
        val row = s.db.categoryDao().getById(id)!!
        assertEquals("My loan", row.name)
        assertTrue(row.emoji.isNotBlank())
        assertEquals(last + 1, row.sortOrder)
        assertTrue(row.sync.dirty)
        s.engine.syncOnce()
        assertFalse(s.db.categoryDao().getById(id)!!.sync.dirty)
    }

    @Test fun badNamesAreRefusedInPlainWords() = runBlocking {
        val s = session(); val repo = CategoryRepository(s)
        assertEquals("You already have a category called Groceries.", assertFailsWith<InvalidEntry> { repo.add(CategoryDraft(" groceries ")) }.reason)
        assertEquals("Give the category a name.", assertFailsWith<InvalidEntry> { repo.add(CategoryDraft("   ")) }.reason)
        assertFailsWith<InvalidEntry> { repo.add(CategoryDraft("x".repeat(41))) }
        repo.archive(s.named("Water").id)
        assertTrue("hidden" in assertFailsWith<InvalidEntry> { repo.add(CategoryDraft("WATER")) }.reason)
        assertFailsWith<InvalidEntry> { repo.update(s.named("Gas").id, CategoryDraft("Rent")) }
        // Changing only the capitals of its own name is fine.
        repo.update(s.named("Gas").id, CategoryDraft("GAS", "x", CategoryKind.EXPENSE))
        assertEquals("x", s.named("GAS").emoji)
    }

    @Test fun hiddenCategoryStaysOnItsEntryAndLeavesNewOnes() = runBlocking {
        val s = session()
        val medical = s.named("Medical")
        val entry = s.spend(medical.id)
        CategoryRepository(s).archive(medical.id)

        assertEquals(medical.id, s.db.entryDao().getById(entry)!!.categoryId)
        assertFalse(ready(vm(AddEntryViewModel::class) { AddEntryViewModel(s, null) }).categories.any { it.id == medical.id })
        // Editing the old entry still shows what it has, but only for its own type.
        val edit = vm(AddEntryViewModel::class) { AddEntryViewModel(s, entry) }
        assertTrue(ready(edit).categories.any { it.id == medical.id })
        edit.setKind(EntryKind.INCOME)
        assertFalse(edit.ui.value.categories.any { it.id == medical.id })
        CategoryRepository(s).unarchive(medical.id)
        assertTrue(ready(vm(AddEntryViewModel::class) { AddEntryViewModel(s, null) }).categories.any { it.id == medical.id })
    }

    @Test fun newCategoryOfTheOtherTypeIsSavedButNotPicked() = runBlocking {
        val s = session()
        val v = vm(AddEntryViewModel::class) { AddEntryViewModel(s, null) }; ready(v)
        assertNull(v.addCategory(CategoryDraft("Bonus", "", CategoryKind.INCOME)))
        assertNull(v.ui.value.form.categoryId)
        v.setKind(EntryKind.INCOME)
        assertTrue(v.ui.value.categories.any { it.name == "Bonus" })
    }

    private fun ComposeUiTest.themed(content: @androidx.compose.runtime.Composable () -> Unit) =
        setContent { HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { content() } }

    @Test fun addFromTheEntrySheetPicksItAndSaves() = runComposeUiTest {
        val s = session()
        val v = vm(AddEntryViewModel::class) { AddEntryViewModel(s, null) }
        var closed = false
        themed { if (!closed) AddEntrySheetHost(v, onClose = { closed = true }) }
        waitForTag("category-new")
        onNodeWithTag("pad-5").performClick()
        onNodeWithTag("category-new").performScrollTo().performClick()
        waitForTag("idea-Loan")
        onNodeWithTag("category-name").performTextReplacement("Rent")
        onNodeWithTag("category-save").performClick()
        waitForTag("category-error")
        onNodeWithTag("idea-Loan").performScrollTo().performClick()
        waitFor("the error to clear") { !has("category-error") }
        onNodeWithTag("category-save").performClick()
        waitFor("the dialog to close") { !has("category-name") }
        onNodeWithTag("category-Loan").assertIsSelected()
        onNodeWithTag("save").performClick()
        waitFor("the entry") { runBlocking { s.db.entryDao().getAll().size } == 1 }
        assertEquals(runBlocking { s.named("Loan").id }, runBlocking { s.db.entryDao().getAll().single().categoryId })
    }

    @Test fun screenAddsChangesHidesAndShows() = runComposeUiTest {
        val s = session()
        themed { CategoriesRoute(vm(CategoriesViewModel::class) { CategoriesViewModel(s) }.let { v -> androidx.compose.runtime.remember { v } }) }
        waitForTag("category-row-Groceries")
        onNodeWithTag("category-add").performClick()
        waitForTag("idea-Refund")
        onNodeWithTag("idea-Refund").performClick()
        onNodeWithTag("category-save").performClick()
        waitFor("the dialog to close") { !has("category-name") }
        onNodeWithTag("categories").performScrollToNode(hasTestTag("category-row-Refund"))
        onNodeWithTag("category-row-Refund").performClick()
        waitForTag("category-name")
        assertFalse(has("idea-Loan")) // ideas are only for new ones
        onNodeWithTag("category-name").performTextReplacement("Refunds")
        onNodeWithTag("category-kind-income").performScrollTo().performClick()
        onNodeWithTag("category-save").performClick()
        waitFor("the new name") { has("category-row-Refunds") }
        onNodeWithTag("category-row-Refunds").assertTextContains("Money coming in")
        onNodeWithTag("category-hide-Refunds").performClick()
        waitFor("the row to be hidden") { runBlocking { s.named("Refunds").archived } }
        onNodeWithTag("categories").performScrollToNode(hasTestTag("category-show-Refunds"))
        onNodeWithTag("category-show-Refunds").performClick()
        waitFor("the row to be back") { runBlocking { !s.named("Refunds").archived } }
    }
}
