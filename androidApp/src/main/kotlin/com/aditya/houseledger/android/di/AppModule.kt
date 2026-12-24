package com.aditya.houseledger.android.di

import com.aditya.houseledger.lock.LockState
import com.aditya.houseledger.platform.ExternalActions
import com.aditya.houseledger.android.platform.AndroidBiometricGate
import com.aditya.houseledger.android.widget.BalanceWidgetUpdater
import androidx.core.content.pm.PackageInfoCompat
import androidx.credentials.CredentialManager
import com.aditya.houseledger.android.auth.GoogleAuthGateway
import com.aditya.houseledger.android.cloud.FirestoreCloudStore
import com.aditya.houseledger.android.platform.AndroidFileGateway
import com.aditya.houseledger.android.platform.AndroidHaptics
import com.aditya.houseledger.android.platform.AndroidPlatformUi
import com.aditya.houseledger.android.platform.DataStoreDeviceSettings
import com.aditya.houseledger.android.platform.KeystoreSecretStore
import com.aditya.houseledger.android.session.AndroidSessionOpener
import com.aditya.houseledger.android.sync.ForegroundSync
import com.aditya.houseledger.android.work.DailyMaintenanceWorker
import com.aditya.houseledger.android.work.SyncScheduler
import com.aditya.houseledger.android.work.SyncWorker
import com.aditya.houseledger.android.work.WeeklyExportWorker
import com.aditya.houseledger.android.work.RecurringWorker
import com.aditya.houseledger.android.work.UpdateCheckWorker
import com.aditya.houseledger.android.platform.UrlConnectionHttpGetter
import com.aditya.houseledger.update.UpdateCheck
import com.aditya.houseledger.android.platform.AndroidNotifier
import com.aditya.houseledger.platform.Notifier
import androidx.work.WorkManager
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.core.SystemClock
import com.aditya.houseledger.core.UuidGenerator
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.legacy.LegacyImporter
import com.aditya.houseledger.onboarding.HouseholdOnboarding
import com.aditya.houseledger.onboarding.LegacyImportFlow
import com.aditya.houseledger.platform.BackupPlatform
import com.aditya.houseledger.platform.DeviceSettings
import com.aditya.houseledger.platform.Haptics
import com.aditya.houseledger.platform.PlatformUi
import com.aditya.houseledger.session.AccountDataRemover
import com.aditya.houseledger.ui.settings.SettingsHost
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SessionStarter
import com.aditya.houseledger.sync.CloudStore
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.datetime.TimeZone
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.dsl.workerOf
import org.koin.dsl.module

// Nothing account-bound lives here: it all hangs off the SessionManager's current AccountSession.
val appModule = module {
    single<Clock> { SystemClock }
    single<IdGenerator> { UuidGenerator }
    single { DatabaseFactory(androidContext()) }
    single<CloudStore> { FirestoreCloudStore(FirebaseFirestore.getInstance()) { FirebaseAuth.getInstance().currentUser?.uid } }
    single { FirebaseAuth.getInstance() }
    single { CredentialManager.create(androidContext()) }
    single { GoogleAuthGateway(androidContext(), get(), get()) }
    single<AuthGateway> { get<GoogleAuthGateway>() }
    single { AndroidSessionOpener(androidContext(), get(), get(), get(), get()) }
    single {
        val opener = get<AndroidSessionOpener>()
        SessionManager { user -> opener.open(user) }
    }
    single { SessionServices(get(), get()) }
    single {
        val services = get<SessionServices>()
        SessionStarter(
            auth = get(),
            sessions = get(),
            onboarding = services::onboarding,
            importFlow = services::importFlow,
        )
    }

    single { DataStoreDeviceSettings(androidContext()) }
    single<DeviceSettings> { get<DataStoreDeviceSettings>() }
    single {
        val context = androidContext()
        val settings = get<DataStoreDeviceSettings>()
        UpdateCheck(
            UrlConnectionHttpGetter(), context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
            get(), settings::putText, settings::getText,
        )
    }
    single<PlatformUi> { AndroidPlatformUi(androidContext()) }
    single<Haptics> { AndroidHaptics(androidContext()) }
    single { AndroidFileGateway(androidContext(), get()) }
    single { BackupPlatform(get<AndroidFileGateway>(), KeystoreSecretStore(androidContext())) }

    single { LockState(android.os.SystemClock::elapsedRealtime) }
    single { AndroidBiometricGate(androidContext()) }
    single { ExternalActions() }
    single { BalanceWidgetUpdater(androidContext(), get(), get(), get()) }
    single { AndroidNotifier(androidContext()) }
    single<Notifier> { get<AndroidNotifier>() }
    single { SyncScheduler(WorkManager.getInstance(androidContext())) }
    single { ForegroundSync(get(), get(), get()) }

    workerOf(::DailyMaintenanceWorker)
    workerOf(::SyncWorker)
    workerOf(::WeeklyExportWorker)
    workerOf(::RecurringWorker)
    workerOf(::UpdateCheckWorker)

    single {
        val context = androidContext()
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        // deleteDatabase also takes the -wal, -shm and -journal files. Restore points are elsewhere and stay.
        val remover = AccountDataRemover(get(), { uid ->
            val name = "houseledger-$uid.db"
            check(context.deleteDatabase(name) || !context.getDatabasePath(name).exists()) { "the database file could not be deleted" }
        }, get())
        SettingsHost(
            get(), get(), remover, get<BackupPlatform>().secrets,
            version = "${info.versionName.orEmpty()} (${PackageInfoCompat.getLongVersionCode(info)})",
            gate = get<AndroidBiometricGate>(),
        )
    }
}

/** Builds the per-session onboarding and import pieces; used by the session starter. */
class SessionServices(private val cloud: CloudStore, private val clock: Clock) {
    fun onboarding(session: AccountSession) = HouseholdOnboarding(session.db, cloud, session.bootstrap, clock)

    fun importer(session: AccountSession, householdId: String) = LegacyImporter(
        session.db, session.entries, session.bootstrap, session.points, householdId, session.user.uid,
        TimeZone.currentSystemDefault(), clock, session.ids, session.user,
    )

    fun importFlow(session: AccountSession) = LegacyImportFlow(cloud, {
        // Runs inside the import flow, after onboarding made the household.
        val hid = session.db.householdDao().firstId() ?: error("no household yet")
        importer(session, hid)
    }, session.db)
}
