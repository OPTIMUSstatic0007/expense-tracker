package com.aditya.houseledger.update

import androidx.compose.runtime.staticCompositionLocalOf
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.platform.HttpGetter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A release newer than this app. [apkUrl] is the release page when the release has no app file. */
data class UpdateInfo(val version: String, val apkUrl: String, val pageUrl: String)

/** What the last look at GitHub ended with. */
enum class UpdateOutcome { NEWER, UP_TO_DATE, NOT_CHECKED, FAILED }

/** Asks GitHub whether a newer release exists. Only the version is compared here; nothing about the user is sent. */
class UpdateCheck(
    private val http: HttpGetter,
    val currentVersion: String,
    private val clock: Clock,
    private val store: suspend (String, String?) -> Unit,
    private val load: suspend (String) -> String?,
) {
    private val lock = Mutex()
    private var loaded = false
    private val _latest = MutableStateFlow<UpdateInfo?>(null)
    private val _banner = MutableStateFlow<UpdateInfo?>(null)

    /** The newer release that is known of. */
    val latest: StateFlow<UpdateInfo?> = _latest

    /** The same, unless it was dismissed. */
    val banner: StateFlow<UpdateInfo?> = _banner

    /** At most one request a day unless [force]. Null when there is nothing newer or it could not be found out. */
    suspend fun check(force: Boolean): UpdateInfo? =
        if (refresh(force) == UpdateOutcome.FAILED) null else _latest.value

    suspend fun refresh(force: Boolean): UpdateOutcome = lock.withLock {
        restore()
        val now = clock.nowMs()
        val last = load(LAST_CHECK)?.toLongOrNull()
        if (!force && last != null && now - last in 0 until DAY_MS) return@withLock UpdateOutcome.NOT_CHECKED
        val answer = try {
            http.get(LATEST_URL, mapOf("Accept" to "application/vnd.github+json"))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withLock UpdateOutcome.FAILED
        }
        store(LAST_CHECK, now.toString())
        val release = (if (answer.code == 200) parse(answer.body) else null) ?: return@withLock UpdateOutcome.FAILED
        val newer = release.takeIf { Versions.compare(it.version, currentVersion) > 0 }
        store(VERSION, newer?.version)
        store(APK, newer?.apkUrl)
        store(PAGE, newer?.pageUrl)
        show(newer)
        if (newer != null) UpdateOutcome.NEWER else UpdateOutcome.UP_TO_DATE
    }

    /** Hides the banner until a later version than this one appears. */
    suspend fun dismiss() = lock.withLock {
        val version = _latest.value?.version ?: return@withLock
        store(DISMISSED, version)
        _banner.value = null
    }

    private suspend fun restore() {
        if (loaded) return
        val version = load(VERSION)
        val apk = load(APK)
        val page = load(PAGE)
        // The app may have been updated since this was stored.
        if (version != null && apk != null && page != null && Versions.compare(version, currentVersion) > 0) show(UpdateInfo(version, apk, page))
        loaded = true
    }

    private suspend fun show(info: UpdateInfo?) {
        _latest.value = info
        _banner.value = info?.takeIf { it.version != load(DISMISSED) }
    }

    private fun parse(body: String): UpdateInfo? = try {
        val release = Json.parseToJsonElement(body).jsonObject
        fun text(key: String) = release[key]?.jsonPrimitive?.contentOrNull
        val tag = text("tag_name")
        val page = text("html_url")?.takeIf(::trusted)
        if (tag == null || page == null) null else {
            val apk = release["assets"]?.jsonArray?.map { it.jsonObject }
                ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull?.endsWith(".apk") == true }
                ?.get("browser_download_url")?.jsonPrimitive?.contentOrNull?.takeIf(::trusted)
            UpdateInfo(tag.removePrefix("v"), apk ?: page, page)
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun trusted(url: String) = url.startsWith("$REPO_URL/")

    companion object {
        private const val REPO = "OPTIMUSstatic0007/expense-tracker"
        private const val REPO_URL = "https://github.com/$REPO"
        const val RELEASES_URL = "$REPO_URL/releases"
        const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val LAST_CHECK = "update.lastCheckAt"
        private const val VERSION = "update.version"
        private const val APK = "update.apkUrl"
        private const val PAGE = "update.pageUrl"
        private const val DISMISSED = "update.dismissed"
    }
}

val LocalUpdateCheck = staticCompositionLocalOf<UpdateCheck?> { null }
