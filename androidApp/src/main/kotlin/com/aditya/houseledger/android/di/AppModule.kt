package com.aditya.houseledger.android.di

import androidx.credentials.CredentialManager
import com.aditya.houseledger.android.auth.GoogleAuthGateway
import com.aditya.houseledger.android.cloud.FirestoreCloudStore
import com.aditya.houseledger.android.session.AndroidSessionOpener
import com.aditya.houseledger.android.sync.ForegroundSync
import com.aditya.houseledger.android.work.DailyMaintenanceWorker
import com.aditya.houseledger.android.work.SyncScheduler
import com.aditya.houseledger.android.work.SyncWorker
import androidx.work.WorkManager
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.core.SystemClock
import com.aditya.houseledger.core.UuidGenerator
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.legacy.LegacyImporter
import com.aditya.houseledger.onboarding.HouseholdOnboarding
import com.aditya.houseledger.onboarding.LegacyImportFlow
import com.aditya.houseledger.session.AuthGateway
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.session.SessionStarter
import com.aditya.houseledger.sync.CloudStore
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.dsl.workerOf
import org.koin.dsl.module

// Nothing account-bound lives here: it all hangs off the SessionManager's current AccountSession.
val appModule = module {
    single<Clock> { SystemClock }
    single<IdGenerator> { UuidGenerator }
    single { DatabaseFactory(androidContext()) }
    single<CloudStore> { FirestoreCloudStore(FirebaseFirestore.getInstance()) }
    single { FirebaseAuth.getInstance() }
    single { CredentialManager.create(androidContext()) }
    single { GoogleAuthGateway(androidContext(), get(), get()) }
    single<AuthGateway> { get<GoogleAuthGateway>() }
    single { AndroidSessionOpener(androidContext(), get(), get(), get(), get()) }
    single {
        val opener = get<AndroidSessionOpener>()
        SessionManager { user -> opener.open(user) }
    }
    single {
        val cloud = get<CloudStore>()
        val clock = get<Clock>()
        SessionStarter(
            auth = get(),
            sessions = get(),
            onboarding = { session -> HouseholdOnboarding(session.db, cloud, session.bootstrap, clock) },
            importFlow = { session ->
                LegacyImportFlow(cloud, {
                    // Runs inside the import flow, after onboarding made the household.
                    val hid = runBlocking { session.db.householdDao().firstId() ?: error("no household yet") }
                    LegacyImporter(
                        session.db, session.entries, session.bootstrap, session.points, hid, session.user.uid,
                        TimeZone.currentSystemDefault(), clock, session.ids, session.user,
                    )
                }, session.db)
            },
        )
    }

    single { SyncScheduler(WorkManager.getInstance(androidContext())) }
    single { ForegroundSync(get(), get(), get()) }

    workerOf(::DailyMaintenanceWorker)
    workerOf(::SyncWorker)
}
