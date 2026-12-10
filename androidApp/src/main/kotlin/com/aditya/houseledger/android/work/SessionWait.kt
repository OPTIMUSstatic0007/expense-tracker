package com.aditya.houseledger.android.work

import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.SessionManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * WorkManager can start a worker before SessionStarter has restored the session after a process start. Firebase
 * restores the signed-in user from disk, so a present user with no session yet means "the session is coming":
 * wait up to [timeoutMs] for it. No signed-in user at all means there is nothing to wait for.
 */
suspend fun SessionManager.awaitCurrent(auth: AuthGateway, timeoutMs: Long = SESSION_WAIT_MS): AccountSession? {
    current.value?.let { return it }
    if (auth.user.value == null) return null
    return withTimeoutOrNull(timeoutMs) { current.first { it != null } }
}

const val SESSION_WAIT_MS = 30_000L
