package com.aditya.houseledger.android.auth

import android.app.Activity
import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.aditya.houseledger.android.R
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.SignedInUser
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

/** Google sign-in through Credential Manager and Firebase Auth. [user] mirrors the FirebaseAuth state. */
class GoogleAuthGateway(
    private val context: Context,
    private val auth: FirebaseAuth,
    private val credentials: CredentialManager,
) : AuthGateway {
    private val state = MutableStateFlow(auth.currentUser?.toSignedInUser())
    override val user: StateFlow<SignedInUser?> = state.asStateFlow()

    init {
        // The gateway is a process-lifetime singleton, so the listener is never removed.
        auth.addAuthStateListener { state.value = it.currentUser?.toSignedInUser() }
    }

    suspend fun signIn(activity: Activity): Result<SignedInUser> = try {
        val option = GetGoogleIdOption.Builder()
            .setServerClientId(context.getString(R.string.default_web_client_id))
            .setFilterByAuthorizedAccounts(false)
            .build()
        val response = credentials.getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build())
        val credential = response.credential
        if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            throw IllegalStateException("Unexpected credential type")
        }
        val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
        val result = auth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await()
        Result.success(result.user?.toSignedInUser() ?: throw IllegalStateException("No user returned"))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    override suspend fun signOut() {
        auth.signOut()
        credentials.clearCredentialState(ClearCredentialStateRequest())
    }
}

private fun FirebaseUser.toSignedInUser() = SignedInUser(
    uid = uid,
    displayName = displayName?.takeIf { it.isNotBlank() } ?: email?.takeIf { it.isNotBlank() } ?: "Me",
    email = email,
)
