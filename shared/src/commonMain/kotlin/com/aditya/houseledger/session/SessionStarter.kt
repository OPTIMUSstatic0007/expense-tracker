package com.aditya.houseledger.session

import com.aditya.houseledger.onboarding.HouseholdOnboarding
import com.aditya.houseledger.onboarding.LegacyImportFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val SAFE_UID = Regex("^[A-Za-z0-9_-]{1,128}$")

/** A uid ends up in file names (`houseledger-<uid>.db`, `restore_points/<uid>`), so only plain characters are allowed. */
fun isSafeUid(uid: String): Boolean = SAFE_UID.matches(uid)

/**
 * Turns the auth state into an account session: open it, onboard the household, sync, run the one-time legacy
 * import, sync again. Each distinct uid is processed once, one after another. A failing step is recorded in
 * [lastError] and never signs the user out or closes the session. [lastError] is cleared when a new user starts
 * processing, and again when a full run finishes cleanly.
 */
class SessionStarter(
    private val auth: AuthGateway,
    private val sessions: SessionManager,
    private val onboarding: (AccountSession) -> HouseholdOnboarding,
    private val importFlow: (AccountSession) -> LegacyImportFlow,
) {
    private val error = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = error.asStateFlow()

    private val phaseState = MutableStateFlow<StartPhase>(StartPhase.SignedOut)
    val phase: StateFlow<StartPhase> = phaseState.asStateFlow()
    private var openUid: String? = null

    /** Every run (from the auth collector or [retry]) goes through this lock, so runs never overlap. */
    private val runLock = Mutex()

    fun start(scope: CoroutineScope) {
        scope.launch {
            // A plain sequential collect: a run is never cancelled half way by the next emission.
            auth.user.distinctUntilChanged { old, new -> old?.uid == new?.uid }.collect { user ->
                runLock.withLock { if (user == null) signOut() else process(user) }
            }
        }
    }

    /**
     * Runs the whole start process again for the user who is signed in now (for example after an offline onboarding
     * or import failed). Waits for a run in progress; does nothing when signed out. Failures land in [lastError].
     */
    suspend fun retry() {
        runLock.withLock {
            val user = auth.user.value ?: return
            process(user)
        }
    }

    private suspend fun signOut() {
        openUid = null
        phaseState.value = StartPhase.SignedOut
        try {
            sessions.signOut()
            error.value = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error.value = "Sign-out cleanup failed: ${e.message ?: e::class.simpleName}"
        }
    }

    private suspend fun process(user: SignedInUser) {
        error.value = null
        // A retry for the account that is already open must not flip the screen back to "opening".
        if (openUid != user.uid) phaseState.value = StartPhase.Opening
        if (!isSafeUid(user.uid)) {
            // Never leave another account's session open under a different identity.
            runCatching { sessions.signOut() }
            error.value = "Refusing to open an account with an unsafe id"
            openUid = null
            phaseState.value = StartPhase.OpenFailed(user.uid, "Refusing to open an account with an unsafe id")
            return
        }
        try {
            val session = try {
                sessions.signIn(user)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = "${e::class.simpleName}: ${e.message ?: "failed"}"
                error.value = message
                openUid = null
                phaseState.value = StartPhase.OpenFailed(user.uid, message)
                return
            }
            openUid = user.uid
            phaseState.value = StartPhase.Open
            // The daily restore point must not block onboarding or import; a failure is recorded and the run goes on.
            try {
                session.points.createDailyIfMissing()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = "Daily restore point failed: ${e.message ?: e::class.simpleName}"
            }
            onboarding(session).resolve(user)
            session.engine.syncOnce()
            importFlow(session).runIfFirstTime(user)
            session.engine.syncOnce()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error.value = "${e::class.simpleName}: ${e.message ?: "failed"}"
        }
    }
}
