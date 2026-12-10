package com.aditya.houseledger.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.aditya.houseledger.backup.points.RestorePoint
import com.aditya.houseledger.onboarding.SetupState
import com.aditya.houseledger.onboarding.setupState
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SessionStarter
import com.aditya.houseledger.session.SignedInUser
import com.aditya.houseledger.session.StartPhase
import com.aditya.houseledger.ui.signin.OnboardingScreen
import com.aditya.houseledger.ui.signin.RecoveryScreen
import com.aditya.houseledger.ui.signin.SignInScreen
import kotlinx.coroutines.flow.StateFlow

/** What the root gate reads. Built from the real session objects with [rootInputs]; tests pass plain flows. */
class RootInputs(
    val user: StateFlow<SignedInUser?>,
    val phase: StateFlow<StartPhase>,
    val lastError: StateFlow<String?>,
    val session: StateFlow<AccountSession?>,
)

fun rootInputs(auth: AuthGateway, sessions: SessionManager, starter: SessionStarter) =
    RootInputs(auth.user, starter.phase, starter.lastError, sessions.current)

/** What the host (the Android activity) does for the root gate. */
class RootActions(
    val signIn: () -> Unit,
    /** Runs the start process again for the signed-in user (also what "Try again" does). */
    val retry: () -> Unit,
    /** Restore points kept under `restore_points/<uid>/`, listed without opening any database. */
    val listRestorePoints: suspend (uid: String) -> List<RestorePoint>,
    val exportRestorePoint: (uid: String, point: RestorePoint) -> Unit,
)

/**
 * The gate in front of the app: signed out shows sign-in; a failed database open shows recovery; an open session shows
 * onboarding until first-time setup is finished (judged from persisted facts, see [setupState]), then [AppNav].
 */
@Composable
fun RootScreen(
    inputs: RootInputs,
    actions: RootActions,
    modifier: Modifier = Modifier,
    debugContent: (@Composable () -> Unit)? = null,
) {
    val user by inputs.user.collectAsState()
    val phase by inputs.phase.collectAsState()
    val error by inputs.lastError.collectAsState()
    val session by inputs.session.collectAsState()
    val stores = viewModel { SessionStores() }
    val appVisible = user != null && phase is StartPhase.Open
    // Sign-out (or a failed open) stops the screens' view models; rotation never gets here.
    // Runs in the same apply pass that removes AppNav, so the view models stop before the database closes.
    DisposableEffect(appVisible) {
        if (!appVisible) stores.clear()
        onDispose {}
    }

    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("root")) {
        val signedIn = user
        val current = phase
        when {
            signedIn == null -> SignInScreen(onSignIn = actions.signIn, modifier = Modifier.safeDrawingPadding())
            current is StartPhase.OpenFailed -> RecoveryScreen(
                uid = current.uid,
                message = current.message,
                listRestorePoints = actions.listRestorePoints,
                onExport = { actions.exportRestorePoint(current.uid, it) },
                onTryAgain = actions.retry,
                modifier = Modifier.safeDrawingPadding(),
            )
            current is StartPhase.Open -> {
                val open = session
                val setup by produceState<SetupState?>(null, open) {
                    value = null
                    if (open != null) setupState(open.db).collect { value = it }
                }
                val s = setup
                when {
                    s == null -> Opening()
                    s.finished && open != null -> AppNav(open, stores, debugContent = debugContent)
                    else -> OnboardingScreen(setup = s, error = error, onRetry = actions.retry, modifier = Modifier.safeDrawingPadding())
                }
            }
            else -> Opening()
        }
    }
}

@Composable
private fun Opening() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}
