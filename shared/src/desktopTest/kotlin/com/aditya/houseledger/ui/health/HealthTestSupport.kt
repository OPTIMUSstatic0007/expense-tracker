@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.health

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.entries.EntryDraft
import com.aditya.houseledger.platform.PlatformUi
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.testSessionManager
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.ScreenThread
import com.aditya.houseledger.testing.noonIst
import java.nio.file.Files
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

object QuietPlatform : PlatformUi {
    override val reducedMotion = true
    override fun dynamicLightAccent(): Color? = null
}

/** A [HealthFileActions] that records what was asked of it. [reasons] lists the actions that are unavailable. */
class FakeHealthFiles(var reasons: Map<HealthFileAction, String> = emptyMap()) : HealthFileActions {
    val calls = mutableListOf<String>()
    val savedCsv = mutableListOf<Pair<String, String>>()
    var pickedCsv: String? = null
    var save = true

    override fun unavailableReason(action: HealthFileAction): String? = reasons[action]
    override fun exportBackup() { calls += "exportBackup" }
    override fun restoreFromFile() { calls += "restoreFromFile" }
    override fun restorePoint(pointId: String) { calls += "restorePoint:$pointId" }
    override suspend fun saveCsv(fileName: String, text: String): Boolean {
        if (save) savedCsv += fileName to text
        return save
    }
    override suspend fun pickCsv(): String? = pickedCsv
}

/** Real sessions on a temp folder, a fake cloud, a view-model store and the fixed clock, shared by the health and switching tests. */
open class HealthHarness {
    val dir = Files.createTempDirectory("health-test").toFile()
    val clock = FixedClock(noonIst("2026-12-10"))
    val cloud = FakeCloudStore { clock.now }
    val sessions = testSessionManager(dir, clock, cloud)
    val vmStore = ViewModelStore()
    private var n = 0

    @BeforeTest fun mainDispatcher() = Dispatchers.setMain(ScreenThread)

    @AfterTest fun tearDownHarness() {
        vmStore.clear()
        runBlocking { sessions.signOut() }
        Dispatchers.resetMain()
        dir.deleteRecursively()
    }

    fun session(): AccountSession = runBlocking {
        sessions.signIn(SignedInUser("uA", "Asha", "a@example.com")).also { it.bootstrap.ensure(it.user) }
    }

    fun <T : ViewModel> vm(type: KClass<T>, create: () -> T): T =
        ViewModelProvider.create(vmStore, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <V : ViewModel> create(modelClass: KClass<V>, extras: CreationExtras) = create() as V
        })["vm${n++}", type]

    fun ComposeUiTest.has(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** waitUntil with a 10 s limit whose timeout says what was awaited and what was on screen. */
    fun ComposeUiTest.waitFor(what: String, condition: () -> Boolean) {
        try {
            waitUntil(timeoutMillis = 10_000L, condition = condition)
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Timed out after 10 s waiting for: $what\n${onRoot().printToString()}", e)
        }
    }

    fun ComposeUiTest.waitForTag(tag: String) = waitFor("a node tagged \"$tag\"") { has(tag) }

    suspend fun AccountSession.addExpense(note: String, paise: Long = 4_500, id: String? = null): String {
        val wallet = db.walletDao().getAll().first()
        val category = db.categoryDao().getAll().first()
        return entries.add(EntryDraft(kind = EntryKind.EXPENSE, amountPaise = paise, walletId = wallet.id, categoryId = category.id, note = note, occurredAt = clock.nowMs(), id = id))
    }
}
