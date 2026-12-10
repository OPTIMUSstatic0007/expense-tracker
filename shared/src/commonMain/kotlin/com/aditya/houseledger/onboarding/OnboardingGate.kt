package com.aditya.houseledger.onboarding

import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.legacy.LEGACY_FIRST_IMPORT_KEY
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Persisted facts about first-time setup of the open account. */
data class SetupState(val hasHousehold: Boolean, val importSettled: Boolean) {
    /** Setup is finished: a local household exists and the legacy import ran or found nothing to import. */
    val finished: Boolean get() = hasHousehold && importSettled
}

/**
 * Observes [SetupState] from the database: a local household, and either the legacy import ([LEGACY_FIRST_IMPORT_KEY])
 * or the check that found nothing to import ([LEGACY_CHECKED_KEY]). Facts only, never the outcome of the latest run,
 * so a later failing run (for example sync while offline) can never bring setup back.
 */
fun setupState(db: HouseLedgerDatabase): Flow<SetupState> = combine(
    db.householdDao().observeAll(),
    db.syncStateDao().observeAll(),
) { households, state ->
    SetupState(
        hasHousehold = households.isNotEmpty(),
        importSettled = state.any { it.key == LEGACY_FIRST_IMPORT_KEY || it.key == LEGACY_CHECKED_KEY },
    )
}.distinctUntilChanged()

fun onboardingFinished(db: HouseLedgerDatabase): Flow<Boolean> = setupState(db).map { it.finished }.distinctUntilChanged()
