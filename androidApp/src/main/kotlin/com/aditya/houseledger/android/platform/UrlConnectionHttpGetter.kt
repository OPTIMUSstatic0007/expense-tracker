package com.aditya.houseledger.android.platform

import com.aditya.houseledger.platform.HttpGetter
import com.aditya.houseledger.platform.HttpResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

class UrlConnectionHttpGetter : HttpGetter {
    override suspend fun get(url: String, headers: Map<String, String>): HttpResult = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "HouseLedger-Android")
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            val code = connection.responseCode
            HttpResult(code, if (code == HttpURLConnection.HTTP_OK) connection.inputStream.bufferedReader().use { it.readText() } else "")
        } finally {
            connection.disconnect()
        }
    }

    private companion object { const val TIMEOUT_MS = 10_000 }
}
