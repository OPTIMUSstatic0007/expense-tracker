@file:OptIn(ExperimentalTestApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.aditya.houseledger.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.aditya.houseledger.backup.points.PointKind
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.platform.DeviceSettings
import com.aditya.houseledger.platform.LocalBackupPlatform
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.AccountDataRemover
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.passwordCheckName
import com.aditya.houseledger.session.recoveryKeyName
import com.aditya.houseledger.testing.Ids
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.ui.backup.FakeFileGateway
import com.aditya.houseledger.ui.backup.FakeSecretStore
import com.aditya.houseledger.ui.backup.RestoreSource
import com.aditya.houseledger.ui.backup.fakePlatform
import com.aditya.houseledger.ui.health.HealthHarness
import com.aditya.houseledger.ui.health.QuietPlatform
import com.aditya.houseledger.ui.nav.AppNav
import com.aditya.houseledger.ui.nav.Route
import com.aditya.houseledger.ui.nav.SessionStores
import com.aditya.houseledger.ui.settings.LocalSettingsHost
import com.aditya.houseledger.ui.settings.SettingsHost
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.math.roundToInt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Every screen, through the real navigation with real data: whatever can be tapped has a name and is 48 dp or more. */
class AccessibilityTest : HealthHarness() {
    private val host = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
    private val lifecycle = object : androidx.lifecycle.LifecycleOwner {
        override val lifecycle = androidx.lifecycle.LifecycleRegistry.createUnsafe(this).also { it.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
    }
    private val back = object : androidx.compose.ui.backhandler.BackGestureDispatcher() {}
    private val stores = SessionStores()
    private val secrets = FakeSecretStore()
    private lateinit var ids: Ids

    // Runs before the harness closes the database.
    @AfterTest fun stopScreens() { stores.clear(); host.viewModelStore.clear() }

    private fun seeded(): AccountSession = runBlocking {
        sessions.signIn(SignedInUser("uA", "Asha", "a@example.com")).also { ids = seedLedger(it.db, clock) }
    }

    private fun ComposeUiTest.show(s: AccountSession) {
        val settings = SettingsHost(
            object : DeviceSettings {
                override val themeMode = MutableStateFlow(ThemeMode.SYSTEM)
                override suspend fun setThemeMode(m: ThemeMode) = Unit
                override val lockEnabled = MutableStateFlow(true)
                override val lockTimeout = MutableStateFlow(com.aditya.houseledger.lock.LockTimeout.ONE_MINUTE)
                override suspend fun setLockEnabled(on: Boolean) = Unit
                override suspend fun setLockTimeout(t: com.aditya.houseledger.lock.LockTimeout) = Unit
            },
            object : AuthGateway {
                override val user = MutableStateFlow<SignedInUser?>(s.user)
                override suspend fun signOut() = Unit
            },
            AccountDataRemover(sessions, {}, clock), secrets, "2.0.0 (2)",
        )
        setContent {
            CompositionLocalProvider(
                androidx.compose.ui.backhandler.LocalBackGestureDispatcher provides back,
                androidx.lifecycle.compose.LocalLifecycleOwner provides lifecycle,
                LocalViewModelStoreOwner provides host,
                LocalBackupPlatform provides fakePlatform(FakeFileGateway(), secrets),
                LocalSettingsHost provides settings,
                com.aditya.houseledger.update.LocalUpdateCheck provides com.aditya.houseledger.ui.settings.newerRelease("2.1.0", clock),
            ) {
                HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) { AppNav(s, stores) }
            }
        }
    }

    private fun SemanticsNode.name(): String = listOfNotNull(
        config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
        config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text },
        config.getOrNull(SemanticsProperties.EditableText)?.text,
    ).joinToString(" ").trim()

    private fun ComposeUiTest.problems(screen: String): List<String> {
        waitForIdle()
        val nodes = onAllNodes(hasClickAction()).fetchSemanticsNodes()
        if (nodes.isEmpty()) return listOf("$screen: nothing to tap, so it did not load")
        return nodes.flatMap { n ->
            val density = n.layoutInfo.density.density
            val w = (n.touchBoundsInRoot.width / density).roundToInt()
            val h = (n.touchBoundsInRoot.height / density).roundToInt()
            val what = "$screen: \"${n.name()}\" [${n.config.getOrNull(SemanticsProperties.TestTag) ?: "no tag"}]"
            listOfNotNull(
                if (n.name().isEmpty()) "$what has no name" else null,
                if (w < 48 || h < 48) "$what is $w x $h dp" else null,
            )
        }
    }

    // Tall, so the lazy lists compose all of their rows.
    @Test fun everythingTappableIsNamedAndLargeEnough() = runDesktopComposeUiTest(width = 400, height = 6_000) {
        val s = seeded()
        val point = runBlocking { s.points.create(PointKind.BEFORE_ACTION, "before test") }
        val found = mutableListOf<String>()
        show(s)
        waitForTag("entry-list")
        waitForTag("update-banner")
        waitFor("the entries") { has("balance") && onAllNodes(hasClickAction()).fetchSemanticsNodes().size > 10 }
        found += problems("home")
        for (tab in listOf("insights", "budgets", "more")) {
            onNodeWithTag("tab-$tab").performClick()
            waitForTag("title-$tab")
            if (tab == "insights") waitForTag("insights-added")
            found += problems(tab)
        }

        fun push(name: String, route: Route, ready: String) {
            runOnUiThread { stores.pushedRoutes.clear(); stores.pushedRoutes.add(route) }
            waitForTag(ready)
            found += problems(name)
        }
        push("detail", Route.EntryDetail(ids.dmartExpense), "detail-edit")
        push("recently deleted", Route.RecentlyDeleted, "deleted-list")
        push("search", Route.Search, "search-field")
        push("data health", Route.DataHealth, "health-list")
        push("import report", Route.ImportReport, "sub-title")
        push("switching", Route.Switching, "switching-list")
        push("backup, first time", Route.BackupExport, "backup-confirm")
        push("restore from file", Route.Restore(RestoreSource.File.encoded()), "restore-pick")
        push("restore point", Route.Restore(RestoreSource.Point(point.id).encoded()), "restore-preview")
        push("categories", Route.Categories, "category-row-Groceries")
        onNodeWithTag("category-add").performClick()
        waitForTag("category-name")
        found += problems("new category")
        onNodeWithTag("category-cancel").performClick()
        runBlocking { com.aditya.houseledger.budgets.BudgetRepository(s).set(s.db.categoryDao().getAll().first { it.name == "Rent" }.id, 10_000_00, "2026-12") }
        runOnUiThread { stores.pushedRoutes.clear() }
        waitForTag("tab-budgets")
        onNodeWithTag("tab-budgets").performClick()
        waitForTag("budget-Rent")
        found += problems("budgets with one set")
        onNodeWithTag("budget-Rent").performClick()
        waitForTag("budget-remove")
        found += problems("budget editor")
        onNodeWithTag("budget-cancel").performClick()
        waitFor("the budget editor to close") { !has("budget-cancel") }
        push("recurring", Route.Recurring, "recurring-add")
        waitForIdle()
        onNodeWithTag("recurring-add").performClick()
        waitForTag("recurring-amount")
        found += problems("new recurring entry")
        onNodeWithTag("recurring-cancel").performClick()
        runBlocking { s.db.householdDao().getAll().single().let { s.db.householdDao().upsert(it.copy(ownerUid = "uA")) } }
        push("household", Route.Household, "household-invite")
        push("join a household", Route.JoinHousehold, "join-check")
        push("about", Route.About, "about-download")
        push("wallets", Route.Wallets, "wallet-row-Cash")
        onNodeWithTag("wallet-order").performClick()
        waitForTag("move-up-Cash")
        found += problems("wallet order")
        onNodeWithTag("wallet-add").performClick()
        waitForTag("wallet-name")
        found += problems("new wallet")
        onNodeWithTag("wallet-cancel").performClick()
        runBlocking { s.db.tagDao().insert(com.aditya.houseledger.data.entities.TagEntity("trip", ids.householdId, "trip", com.aditya.houseledger.data.SyncMeta(1, "uA"))) }
        push("tags", Route.Tags, "tag-row-trip")
        push("tag entries", Route.TagEntries("trip"), "search-field")
        push("settings", Route.Settings, "sign-out")
        runBlocking {
            secrets.put(recoveryKeyName("uA"), "k".toCharArray())
            secrets.put(passwordCheckName("uA"), "1:a:b".toCharArray())
        }
        push("backup, later", Route.BackupExport, "weekly-switch")

        runOnUiThread { stores.pushedRoutes.clear() }
        waitForTag("tab-add")
        onNodeWithTag("tab-add").performClick()
        waitForTag("add-sheet")
        found += problems("add sheet")

        if (found.isNotEmpty()) fail(found.distinct().joinToString("\n", prefix = "${found.distinct().size} problems:\n"))
    }

    @Test fun reducedMotionShowsTheFinalBalanceWithoutCountingUp() = runDesktopComposeUiTest(width = 400, height = 900) {
        val s = seeded()
        val total = runBlocking { s.ledger.totalBalance() }
        mainClock.autoAdvance = false
        show(s)
        val seen = mutableListOf<String>()
        val until = System.currentTimeMillis() + 10_000
        while (seen.lastOrNull() != formatInr(total) && System.currentTimeMillis() < until) {
            mainClock.advanceTimeByFrame()
            Thread.sleep(5)
            if (has("balance")) seen += onNodeWithTag("balance").fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        }
        assertTrue(total != 0L)
        // Zero until the ledger is read, then the final amount: nothing in between.
        assertEquals(setOf(formatInr(0), formatInr(total)), seen.toSet() + formatInr(0))
    }
}
