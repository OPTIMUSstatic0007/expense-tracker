package com.aditya.houseledger.ui.nav

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.aditya.houseledger.platform.PlatformUi
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.testSessionManager
import com.aditya.houseledger.sync.FakeCloudStore
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.ScreenThread
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.ui.home.HomeViewModel
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

private class Host : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

private class Probe : ViewModel() {
    var cleared = false
    override fun onCleared() { cleared = true }
}

private object Quiet : PlatformUi {
    override val reducedMotion = true
    override fun dynamicLightAccent(): Color? = null
}

private object Animated : PlatformUi {
    override val reducedMotion = false
    override fun dynamicLightAccent(): Color? = null
}

@OptIn(ExperimentalTestApi::class)
class SessionStoresTest {
    private val dir = Files.createTempDirectory("session-stores").toFile()
    private val clock = FixedClock(noonIst("2026-12-10"))
    private val sessions = testSessionManager(dir, clock, FakeCloudStore { clock.now })

    @BeforeTest fun main() = Dispatchers.setMain(ScreenThread)

    private val hosts = mutableListOf<Host>()
    private fun newHost() = Host().also { hosts += it }

    /** Screen view models stop and the databases close while Main is still set; only then is Main reset. */
    @AfterTest fun tearDown() {
        hosts.forEach { it.viewModelStore.clear() }
        runBlocking { sessions.signOut() }
        Dispatchers.resetMain()
        dir.deleteRecursively()
    }

    private fun probe(owner: ViewModelStoreOwner): Probe =
        ViewModelProvider.create(owner, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras) = Probe() as T
        })["probe", Probe::class]

    @Test fun aFlowEndsWhenItsOwnScreenIsLeftEvenWithScreensBelowIt() {
        val stores = SessionStores()
        val restore = Route.Restore("file")
        stores.pushedRoutes.add(Route.DataHealth); stores.pushedRoutes.add(restore)
        val first = probe(stores.flowOwner(restore))
        stores.releaseLeftFlows() // a rotation: still on the stack
        assertSame(first, probe(stores.flowOwner(restore)))
        stores.pushedRoutes.removeAt(1)
        stores.releaseLeftFlows()
        assertTrue(first.cleared)
        assertNotSame(first, probe(stores.flowOwner(restore)))
    }

    @Test fun sheetOwnerIsFreshAfterReleaseAndClearedWithTheSession() {
        val stores = SessionStores()
        val first = probe(stores.sheetOwner())
        assertSame(first, probe(stores.sheetOwner())) // rotation with the sheet open keeps its view model
        stores.releaseSheet() // the sheet closed
        assertTrue(first.cleared)
        val second = probe(stores.sheetOwner())
        assertNotSame(first, second)
        stores.clear() // sign-out
        assertTrue(second.cleared)
    }

    @Test fun pushedOwnerIsFreshAfterReleaseAndClearedWithTheSession() {
        val stores = SessionStores()
        val first = probe(stores.pushedOwner())
        assertSame(first, probe(stores.pushedOwner())) // the same screen again keeps its view model
        stores.releasePushed() // back at a tab
        assertTrue(first.cleared)
        val second = probe(stores.pushedOwner())
        assertNotSame(first, second)
        stores.clear() // sign-out
        assertTrue(second.cleared)
    }

    @Test fun storeSurvivesRecreationAndClearsOnOtherUidOrHostEnd() {
        val host = newHost()
        val first = ViewModelProvider.create(host, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras) = SessionStores() as T
        })[SessionStores::class]
        val vm = probe(first.ownerFor("A"))
        // Rotation: the host store is untouched, so the same SessionStores comes back.
        val again = ViewModelProvider.create(host, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras): T = error("must be reused")
        })[SessionStores::class]
        assertSame(first, again)
        assertSame(vm, probe(again.ownerFor("A")))
        assertTrue(!vm.cleared)
        val other = probe(again.ownerFor("B"))
        assertTrue(vm.cleared)
        assertNotSame(vm, other)
        host.viewModelStore.clear()
        assertTrue(other.cleared)
    }

    @Test fun homeViewModelSurvivesRotationButNotAnotherSession() = runComposeUiTest {
        val a = runBlocking { sessions.signIn(SignedInUser("uA", "Asha", "a@example.com")) }
        runBlocking { seedLedger(a.db, clock) }
        val host = newHost()
        val stores = ViewModelProvider.create(host, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras) = SessionStores() as T
        })[SessionStores::class]
        fun homeOf(uid: String) = ViewModelProvider.create(stores.ownerFor(uid), object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras): T = error("not created yet")
        })["home-$uid", HomeViewModel::class]

        // The "activity" content is built twice over the same host: the second build is the rotation.
        val round = androidx.compose.runtime.mutableStateOf(0)
        setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides host) {
                HouseLedgerTheme(ThemeMode.LIGHT, Quiet, systemDark = false) {
                    androidx.compose.runtime.key(round.value) { AppNav(a, stores) }
                }
            }
        }
        waitForIdle()
        val before = homeOf("uA")
        round.value = 1 // tear the composition down and rebuild it
        waitForIdle()
        assertSame(before, homeOf("uA"))
        assertEquals(1, round.value)

        stores.clear() // sign-out
        assertTrue(runCatching { homeOf("uA") }.isFailure)
    }

    private fun newStores(host: Host) = ViewModelProvider.create(host, object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras) = SessionStores() as T
    })[SessionStores::class]

    @Test fun pushedStackSurvivesRotationAndIsClearedBySignOutAndAccountSwitch() = runComposeUiTest {
        val a = runBlocking { sessions.signIn(SignedInUser("uA", "Asha", "a@example.com")) }
        runBlocking { seedLedger(a.db, clock) }
        val host = newHost()
        val stores = newStores(host)
        val round = androidx.compose.runtime.mutableStateOf(0)
        setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides host) {
                HouseLedgerTheme(ThemeMode.LIGHT, Quiet, systemDark = false) {
                    androidx.compose.runtime.key(round.value) { AppNav(a, stores) }
                }
            }
        }
        waitForIdle()
        stores.pushedRoutes.add(Route.RecentlyDeleted)
        waitForIdle()
        onNodeWithText("Recently deleted").assertExists()
        val vm = ViewModelProvider.create(stores.pushedOwner(), object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras): T = error("must exist")
        })["recently-deleted", com.aditya.houseledger.ui.detail.RecentlyDeletedViewModel::class]

        round.value = 1 // rotation: the whole composition is rebuilt over the same host
        waitForIdle()
        assertEquals(listOf<Route>(Route.RecentlyDeleted), stores.pushedRoutes.toList())
        onNodeWithText("Recently deleted").assertExists() // still on the pushed screen, not back on Home
        assertTrue(stores.hasPushedStore)
        assertSame(vm, ViewModelProvider.create(stores.pushedOwner(), object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: kotlin.reflect.KClass<T>, extras: androidx.lifecycle.viewmodel.CreationExtras): T = error("must be reused")
        })["recently-deleted", com.aditya.houseledger.ui.detail.RecentlyDeletedViewModel::class])

        stores.clear() // sign-out
        assertTrue(stores.pushedRoutes.isEmpty())
        stores.pushedRoutes.add(Route.Settings)
        stores.ownerFor("uB") // another account takes over
        assertTrue(stores.pushedRoutes.isEmpty())
    }

    @Test fun pushedStoreIsReleasedOnlyAfterTheExitFadeAndNotRecreated() = runComposeUiTest {
        val a = runBlocking { sessions.signIn(SignedInUser("uA", "Asha", "a@example.com")) }
        val ids = runBlocking { seedLedger(a.db, clock) }
        val host = newHost()
        val stores = newStores(host)
        setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides host) {
                HouseLedgerTheme(ThemeMode.LIGHT, Animated, systemDark = false) { AppNav(a, stores) }
            }
        }
        waitForIdle()
        stores.pushedRoutes.add(Route.EntryDetail(ids.dmartExpense))
        waitForIdle()
        assertTrue(stores.hasPushedStore)

        mainClock.autoAdvance = false
        stores.pushedRoutes.removeAt(stores.pushedRoutes.lastIndex) // back
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        // The detail is still fading out: its view model must still be there, not released and not replaced.
        assertTrue(stores.hasPushedStore)
        mainClock.autoAdvance = true
        waitForIdle()
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        assertTrue(!stores.hasPushedStore)
    }

    @Test fun releaseIfIdleKeepsTheStoreWhileSomethingIsPushed() {
        val stores = SessionStores()
        val vm = probe(stores.pushedOwner())
        stores.pushedRoutes.add(Route.Settings)
        stores.releasePushedIfIdle()
        assertTrue(!vm.cleared && stores.hasPushedStore)
        stores.pushedRoutes.clear()
        stores.releasePushedIfIdle()
        assertTrue(vm.cleared && !stores.hasPushedStore)
    }
}
