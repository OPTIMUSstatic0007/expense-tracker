@file:OptIn(ExperimentalTestApi::class)

package com.aditya.houseledger.ui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.platform.HttpGetter
import com.aditya.houseledger.platform.HttpResult
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.ui.health.HealthHarness
import com.aditya.houseledger.ui.health.QuietPlatform
import com.aditya.houseledger.ui.home.HomeTab
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import com.aditya.houseledger.update.LocalUpdateCheck
import com.aditya.houseledger.update.UpdateCheck
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

private const val REPO = "https://github.com/OPTIMUSstatic0007/expense-tracker"

/** An app at 2.0.0 while GitHub has [tag]. */
fun newerRelease(tag: String, clock: Clock, code: () -> Int = { 200 }): UpdateCheck {
    val saved = mutableMapOf<String, String>()
    val http = object : HttpGetter {
        override suspend fun get(url: String, headers: Map<String, String>) = HttpResult(
            code(), """{"tag_name":"$tag","html_url":"$REPO/releases/tag/$tag","assets":[{"name":"Gharly.apk","browser_download_url":"$REPO/releases/download/$tag/Gharly.apk"}]}""",
        )
    }
    return UpdateCheck(http, "2.0.0", clock, { k, v -> if (v == null) saved.remove(k) else saved[k] = v }, { saved[it] })
}

class UpdateScreensTest : HealthHarness() {
    private val owner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }

    // Runs before the harness closes the database.
    @AfterTest fun stopHome() = owner.viewModelStore.clear()

    private val opened = mutableListOf<String>()
    private val browser = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
    private val noBrowser = object : UriHandler { override fun openUri(uri: String) = throw IllegalArgumentException("nothing opens $uri") }

    private fun ComposeUiTest.about(updates: UpdateCheck, uri: UriHandler = browser) = setContent {
        HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
            CompositionLocalProvider(LocalUriHandler provides uri) { AboutScreen(updates, "2.0.0") }
        }
    }

    @Test fun homeOffersTheUpdateUntilDismissed() = runComposeUiTest {
        val s = runBlocking { sessions.signIn(SignedInUser("uA", "Asha", null)) }
        val updates = newerRelease("v2.1.0", clock)
        setContent {
            HouseLedgerTheme(ThemeMode.LIGHT, QuietPlatform, systemDark = false) {
                CompositionLocalProvider(LocalUriHandler provides browser, LocalUpdateCheck provides updates, LocalViewModelStoreOwner provides owner) { HomeTab(s, {}, {}, {}, {}, {}, {}, {}) }
            }
        }
        waitForTag("update-download")
        onNodeWithTag("update-download").performClick()
        assertEquals(listOf("$REPO/releases/download/v2.1.0/Gharly.apk"), opened)
        onNodeWithTag("update-dismiss").performClick()
        waitFor("the banner to go") { !has("update-banner") }
    }

    @Test fun aboutChecksAndOffersTheDownload() = runComposeUiTest {
        var code = 500
        about(newerRelease("v2.1.0", clock) { code })
        onNodeWithTag("about-check").performClick()
        waitForTag("about-message")
        onNodeWithTag("about-message").assertTextContains("Couldn't check for updates. Try again later.")
        code = 200
        onNodeWithTag("about-check").performClick()
        waitForTag("about-download")
        onNodeWithTag("about-download").performClick()
        assertEquals(1, opened.size)
        onNodeWithTag("about-licence").performScrollTo().performClick()
        waitForTag("about-licence-text")
    }

    @Test fun aboutSaysWhenThereIsNothingNewer() = runComposeUiTest {
        about(newerRelease("v2.0.0", clock))
        onNodeWithTag("about-check").performClick()
        waitForTag("about-message")
        onNodeWithTag("about-message").assertTextContains("You have the latest version.")
    }

    @Test fun withoutABrowserTheAddressIsShown() = runComposeUiTest {
        about(newerRelease("v2.0.0", clock), noBrowser)
        onNodeWithTag("about-releases").performScrollTo().performClick()
        waitForTag("about-message")
        onNodeWithTag("about-message").assertTextContains("$REPO/releases", substring = true)
    }
}
