package com.aditya.houseledger.android

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.WindowManager
import com.aditya.houseledger.android.platform.AndroidBiometricGate
import com.aditya.houseledger.lock.LockState
import com.aditya.houseledger.platform.ExternalActions
import com.aditya.houseledger.platform.LocalTextSharer
import com.aditya.houseledger.platform.TextSharer
import kotlinx.coroutines.flow.catch
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import com.aditya.houseledger.android.auth.GoogleAuthGateway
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
import com.aditya.houseledger.ui.settings.LocalSettingsHost
import com.aditya.houseledger.android.platform.AndroidNotifier
import com.aditya.houseledger.platform.LocalNotifier
import com.aditya.houseledger.ui.settings.SettingsHost
import com.aditya.houseledger.ui.theme.HouseLedgerTheme
import com.aditya.houseledger.update.LocalUpdateCheck
import com.aditya.houseledger.update.UpdateCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import java.io.File

class MainActivity : ComponentActivity() {
    private val auth: GoogleAuthGateway by inject()
    private val sessions: SessionManager by inject()
    private val starter: SessionStarter by inject()
    private val deviceSettings: DeviceSettings by inject()
    private val platform: PlatformUi by inject()
    private val haptics: Haptics by inject()
    private val fileGateway: AndroidFileGateway by inject()
    private val backupPlatform: BackupPlatform by inject()
    private val settingsHost: SettingsHost by inject()
    private val notifier: AndroidNotifier by inject()
    private val lock: LockState by inject()
    private val gate: AndroidBiometricGate by inject()
    private val external: ExternalActions by inject()
    private val updates: UpdateCheck by inject()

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
        notifier.attach(this)
        gate.attach(this)
        // Not after a rotation or a restore: the same intent is delivered again then.
        if (savedInstanceState == null) takeAction(intent)
        lifecycleScope.launch { deviceSettings.lockEnabled.catch { emit(true) }.collect(::hideFromRecents) }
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
            unlock = { if (gate.authenticate("Unlock $APP_NAME")) lock.onUnlocked() },
        )
        val inputs = rootInputs(auth, sessions, starter, lock.locked, external)
        val sharer = TextSharer { text ->
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
        }
        setContent {
            val mode by deviceSettings.themeMode.collectAsState(ThemeMode.SYSTEM)
            HouseLedgerTheme(mode, platform) {
                CompositionLocalProvider(LocalHaptics provides haptics, LocalBackupPlatform provides backupPlatform, LocalSettingsHost provides settingsHost, LocalNotifier provides notifier, LocalTextSharer provides sharer, LocalUpdateCheck provides updates) {
                    RootScreen(inputs, actions)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeAction(intent)
    }

    private fun takeAction(intent: Intent?) {
        val again = (intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (intent?.action == ACTION_ADD_ENTRY && !again) external.requestAddEntry()
    }

    /** With the lock on, the list of recent apps must not show the figures. */
    private fun hideFromRecents(hide: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!hide)
        else if (hide) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    companion object {
        const val ACTION_ADD_ENTRY = "com.aditya.houseledger.action.ADD_ENTRY"

        /** Opens the add sheet, in the app that is already open if there is one. */
        fun addEntryIntent(context: Context): Intent = Intent(context, MainActivity::class.java).setAction(ACTION_ADD_ENTRY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun addEntryPendingIntent(context: Context): PendingIntent =
            PendingIntent.getActivity(context, 2, addEntryIntent(context), PendingIntent.FLAG_IMMUTABLE)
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
        lock.visitingPicker()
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
