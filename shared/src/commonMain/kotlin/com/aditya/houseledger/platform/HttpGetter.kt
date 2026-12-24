package com.aditya.houseledger.platform

class HttpResult(val code: Int, val body: String)

/** A plain GET. Throws when there is no answer at all. */
interface HttpGetter {
    suspend fun get(url: String, headers: Map<String, String>): HttpResult
}
