package com.aditya.houseledger.android.di

import com.aditya.houseledger.android.cloud.UnconfiguredCloudStore
import com.aditya.houseledger.android.session.AndroidSessionOpener
import com.aditya.houseledger.android.work.DailyMaintenanceWorker
import com.aditya.houseledger.core.Clock
import com.aditya.houseledger.core.IdGenerator
import com.aditya.houseledger.core.SystemClock
import com.aditya.houseledger.core.UuidGenerator
import com.aditya.houseledger.data.DatabaseFactory
import com.aditya.houseledger.session.SessionManager
import com.aditya.houseledger.sync.CloudStore
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.dsl.workerOf
import org.koin.dsl.module

// Nothing account-bound lives here: it all hangs off the SessionManager's current AccountSession.
val appModule = module {
    single<Clock> { SystemClock }
    single<IdGenerator> { UuidGenerator }
    single { DatabaseFactory(androidContext()) }
    // Placeholder until the Firestore store arrives; nothing on Android pushes yet.
    single<CloudStore> { UnconfiguredCloudStore() }
    single { AndroidSessionOpener(androidContext(), get(), get(), get(), get()) }
    single {
        val opener = get<AndroidSessionOpener>()
        SessionManager { user -> opener.open(user) }
    }

    workerOf(::DailyMaintenanceWorker)
}
