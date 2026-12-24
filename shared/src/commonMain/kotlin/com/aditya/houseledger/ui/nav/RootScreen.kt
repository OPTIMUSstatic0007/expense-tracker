package com.aditya.houseledger.ui.nav

import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.aditya.houseledger.platform.ExternalActions
import com.aditya.houseledger.ui.lock.LockScreen
import kotlinx.coroutines.flow.MutableStateFlow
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
    /** Null until the lock setting has been read. */
    val locked: StateFlow<Boolean?> = MutableStateFlow(false),
    val external: ExternalActions = ExternalActions(),
)

fun rootInputs(auth: AuthGateway, sessions: SessionManager, starter: SessionStarter, locked: StateFlow<Boolean?>, external: ExternalActions) =
    RootInputs(auth.user, starter.phase, starter.lastError, sessions.current, locked, external)

/** What the host (the Android activity) does for the root gate. */
class RootActions(
    val signIn: () -> Unit,
    /** Runs the start process again for the signed-in user (also what "Try again" does). */
    val retry: () -> Unit,
    /** Restore points kept under `restore_points/<uid>/`, listed without opening any database. */
    val listRestorePoints: suspend (uid: String) -> List<RestorePoint>,
    val exportRestorePoint: (uid: String, point: RestorePoint) -> Unit,
    /** Asks for the fingerprint or screen lock and opens the app when that worked. */
    val unlock: suspend () -> Unit = {},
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
) {
    val user by inputs.user.collectAsState()
    val phase by inputs.phase.collectAsState()
    val error by inputs.lastError.collectAsState()
    val session by inputs.session.collectAsState()
    val locked by inputs.locked.collectAsState()
    // Keeps the tab, an open sheet and what was typed while the lock screen replaces the app.
    val kept = rememberSaveableStateHolder()
    val stores = viewModel { SessionStores() }
    val appVisible = user != null && phase is StartPhase.Open && session != null
    // Sign-out, removing the account's data (its session closes first) or a failed open stops the screens' view models; rotation never gets here.
    // Runs in the same apply pass that removes AppNav, so the view models stop before the database closes.
    DisposableEffect(appVisible) {
        if (!appVisible) stores.clear()
        val uid = user?.uid
        onDispose { if (appVisible && uid != null && inputs.user.value?.uid != uid) kept.removeState(uid) }
    }

    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("root")) {
        val signedIn = user
        val current = phase
        when {
            signedIn == null -> SignInScreen(onSignIn = actions.signIn, modifier = Modifier.safeDrawingPadding())
            locked == null -> Opening()
            locked == true -> LockScreen(actions.unlock, Modifier.safeDrawingPadding())
            current is StartPhase.OpenFailed -> RecoveryScreen(
                uid = current.uid,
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
                    s.finished && open != null -> kept.SaveableStateProvider(open.user.uid) { AppNav(open, stores, external = inputs.external) }
                    else -> OnboardingScreen(setup = s, failed = error != null, onRetry = actions.retry, modifier = Modifier.safeDrawingPadding())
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
