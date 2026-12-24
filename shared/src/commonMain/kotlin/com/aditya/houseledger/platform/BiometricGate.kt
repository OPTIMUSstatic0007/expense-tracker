package com.aditya.houseledger.platform

/** The phone's own fingerprint, face or screen-lock check. */
interface BiometricGate {
    /** False when the phone has no screen lock, so there is nothing to check against. */
    fun canAuthenticate(): Boolean

    /** True when the person proved it is their phone; false when they cancelled or failed. */
    suspend fun authenticate(title: String): Boolean
}

object NoBiometricGate : BiometricGate {
    override fun canAuthenticate() = false
    override suspend fun authenticate(title: String) = true
}
