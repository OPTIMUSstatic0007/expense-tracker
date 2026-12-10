package com.aditya.houseledger.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Holds the one open [AccountSession]. Switching accounts closes the old database first; nothing is deleted. */
class SessionManager(private val open: suspend (SignedInUser) -> AccountSession) {
    private val lock = Mutex()
    private val state = MutableStateFlow<AccountSession?>(null)
    val current: StateFlow<AccountSession?> = state.asStateFlow()

    suspend fun signIn(user: SignedInUser): AccountSession = lock.withLock {
        val existing = state.value
        if (existing != null && existing.user.uid == user.uid) return existing
        existing?.let {
            state.value = null
            it.shutdown()
        }
        open(user).also { state.value = it }
    }

    suspend fun signOut() = lock.withLock {
        val existing = state.value ?: return@withLock
        state.value = null
        existing.shutdown()
    }

    /** Signs out only if [guard] approves the open session, evaluated under the session lock just before closing. */
    suspend fun signOutIf(guard: suspend (AccountSession) -> Boolean): Boolean = lock.withLock {
        val existing = state.value ?: return@withLock false
        if (!guard(existing)) return@withLock false
        state.value = null
        existing.shutdown()
        true
    }

    fun requireCurrent(): AccountSession = state.value ?: throw IllegalStateException("not signed in")
}
