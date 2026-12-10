package com.aditya.houseledger.session

import kotlinx.coroutines.flow.StateFlow

/** The sign-in state of the device's identity provider. [user] is null while signed out. */
interface AuthGateway {
    val user: StateFlow<SignedInUser?>
    suspend fun signOut()
}
