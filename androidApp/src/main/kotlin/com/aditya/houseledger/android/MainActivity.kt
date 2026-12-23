package com.aditya.houseledger.android

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import com.aditya.houseledger.android.auth.GoogleAuthGateway
import com.aditya.houseledger.android.debug.DebugActions
import com.aditya.houseledger.android.debug.DebugController
import com.aditya.houseledger.android.debug.DebugScreen
import com.aditya.houseledger.android.platform.AndroidFileGateway
import com.aditya.houseledger.backup.points.RestorePoint
import com.aditya.houseledger.backup.points.RestorePointFiles
import com.aditya.houseledger.platform.BackupPlatform
import com.aditya.houseledger.platform.DeviceSettings
import com.aditya.houseledger.platform.Haptics
import com.aditya.houseledger.platform.LocalBackupPlatform
import com.aditya.houseledger.platform.LocalHaptics
import com.aditya.houseledger.platform.PlatformUi
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SessionStarter
import com.aditya.houseledger.session.isSafeUid
import com.aditya.houseledger.ui.APP_NAME
import com.aditya.houseledger.ui.nav.RootActions
import com.aditya.houseledger.ui.nav.RootScreen
import com.aditya.houseledger.ui.nav.rootInputs
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import java.io.File

class MainActivity : ComponentActivity() {
    private val controller: DebugController by inject()
    private val auth: GoogleAuthGateway by inject()
    private val sessions: SessionManager by inject()
    private val starter: SessionStarter by inject()
    private val deviceSettings: DeviceSettings by inject()
    private val platform: PlatformUi by inject()
    private val haptics: Haptics by inject()
    private val fileGateway: AndroidFileGateway by inject()
    private val backupPlatform: BackupPlatform by inject()

    /** The restore point the user chose to export, waiting for them to pick where to save it. */
    private var pendingExport: File? = null
    private val exportTarget = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val source = pendingExport
        pendingExport = null
        if (uri != null && source != null) copyTo(source, uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fileGateway.attach(this)
        val debugActions = DebugActions(
            signIn = { controller.signIn(this) },
            signOut = controller::signOut,
            syncNow = controller::syncNow,
            retrySetup = controller::retrySetup,
            addTestEntry = controller::addTestEntry,
            retryFailure = controller::retryFailure,
            importOrReimport = controller::importOrReimport,
            remap = controller::remap,
        )
        val actions = RootActions(
            signIn = {
                lifecycleScope.launch {
                    auth.signIn(this@MainActivity).onFailure {
                        Toast.makeText(this@MainActivity, "Sign-in failed. Check your connection and try again.", Toast.LENGTH_LONG).show()
                    }
                }
            },
            retry = { lifecycleScope.launch { starter.retry() } },
            listRestorePoints = { uid -> withContext(Dispatchers.IO) { RestorePointFiles.list(pointsDir(uid)) } },
            exportRestorePoint = { uid, point -> startExport(uid, point) },
        )
        val inputs = rootInputs(auth, sessions, starter)
        setContent {
            val mode by deviceSettings.themeMode.collectAsState(ThemeMode.SYSTEM)
            HouseLedgerTheme(mode, platform) {
                CompositionLocalProvider(LocalHaptics provides haptics, LocalBackupPlatform provides backupPlatform) {
                    RootScreen(inputs, actions, debugContent = {
                        val state by controller.state.collectAsState()
                        LaunchedEffect(Unit) { controller.refreshCloudCount() }
                        DebugScreen(state, debugActions)
                    })
                }
            }
        }
    }

    private fun pointsDir(uid: String) = File(filesDir, "restore_points/$uid")

    private fun startExport(uid: String, point: RestorePoint) {
        if (!isSafeUid(uid) || point.fileName.contains('/') || point.fileName.contains('\\')) return
        val file = File(pointsDir(uid), point.fileName)
        if (!file.isFile) {
            Toast.makeText(this, "That restore point is no longer on this phone.", Toast.LENGTH_LONG).show()
            return
        }
        pendingExport = file
        exportTarget.launch("${APP_NAME}-restore-point-${point.id}.db")
    }

    private fun copyTo(source: File, target: Uri) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openOutputStream(target)?.use { out -> source.inputStream().use { it.copyTo(out) } } != null
                } catch (e: java.io.IOException) {
                    false
                }
            }
            Toast.makeText(this@MainActivity, if (ok) "Restore point exported." else "Could not export the restore point.", Toast.LENGTH_LONG).show()
        }
    }
}
