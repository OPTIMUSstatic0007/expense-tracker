package com.aditya.houseledger.update

import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.platform.HttpGetter
import com.aditya.houseledger.platform.HttpResult
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UpdateCheckTest {
    private val repo = "https://github.com/OPTIMUSstatic0007/expense-tracker"
    private val saved = mutableMapOf<String, String>()
    private var now = 1_000_000_000L
    private var code = 200
    private var body = release("v2.1.0")
    private var offline = false
    private var requests = 0
    private val http = object : HttpGetter {
        override suspend fun get(url: String, headers: Map<String, String>): HttpResult {
            requests++
            if (offline) throw IllegalStateException("no network")
            return HttpResult(code, body)
        }
    }

    private fun release(tag: String, vararg assets: String = arrayOf("notes.txt", "Gharly.apk")) =
        """{"tag_name":"$tag","html_url":"$repo/releases/tag/$tag","assets":[${assets.joinToString { """{"name":"$it","browser_download_url":"$repo/releases/download/$tag/$it"}""" }}]}"""

    private fun checker(version: String = "2.0.0") =
        UpdateCheck(http, version, object : Clock { override fun nowMs() = now }, { k, v -> if (v == null) saved.remove(k) else saved[k] = v }, { saved[it] })

    @Test fun aNewerReleaseOffersItsApk() = runTest {
        assertEquals(UpdateInfo("2.1.0", "$repo/releases/download/v2.1.0/Gharly.apk", "$repo/releases/tag/v2.1.0"), checker().check(false))
    }

    @Test fun theSameVersionIsNoUpdate() = runTest {
        body = release("v2.0.0")
        assertNull(checker().check(false))
    }

    @Test fun withoutAnApkThePageIsOffered() = runTest {
        body = release("v2.1.0", "notes.txt")
        val info = checker().check(false)!!
        assertEquals(info.pageUrl, info.apkUrl)
    }

    @Test fun linksToAnywhereElseAreNotUsed() = runTest {
        body = release("v2.1.0").replace("$repo/releases/download", "https://example.com")
        val info = checker().check(false)!!
        assertEquals(info.pageUrl, info.apkUrl)
    }

    @Test fun failuresGiveNothingAndKeepWhatWasKnown() = runTest {
        val c = checker()
        val known = c.check(true)
        code = 403
        assertNull(c.check(true))
        code = 200; body = "<html>"
        assertNull(c.check(true))
        body = """{"tag_name":{},"html_url":[]}"""
        assertNull(c.check(true))
        offline = true
        assertNull(c.check(true))
        assertEquals(known, c.latest.value)
    }

    @Test fun oneRequestADayUnlessForced() = runTest {
        val c = checker()
        c.check(false); c.check(false)
        assertEquals(1, requests)
        c.check(true)
        assertEquals(2, requests)
        now += 24L * 60 * 60 * 1000
        c.check(false)
        assertEquals(3, requests)
    }

    @Test fun noConnectionDoesNotUseUpTheDay() = runTest {
        val c = checker()
        offline = true
        c.check(false)
        offline = false
        assertEquals("2.1.0", c.check(false)?.version)
    }

    @Test fun dismissedStaysHiddenUntilTheNextVersion() = runTest {
        checker().run { check(false); assertEquals("2.1.0", banner.value?.version); dismiss(); assertNull(banner.value) }
        checker().run {
            check(false)
            assertNull(banner.value)
            assertEquals("2.1.0", latest.value?.version)
            body = release("v2.2.0")
            check(true)
            assertEquals("2.2.0", banner.value?.version)
        }
    }

    @Test fun afterUpdatingTheOldNewsIsGone() = runTest {
        checker().check(false)
        assertNull(checker("2.1.0").run { check(false); banner.value })
    }
}
