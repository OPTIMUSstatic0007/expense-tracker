package com.aditya.houseledger.onboarding

import com.aditya.houseledger.data.HouseLedgerDatabase
import com.aditya.houseledger.data.entities.SyncStateEntity
import com.aditya.houseledger.legacy.LEGACY_FIRST_IMPORT_KEY
import com.aditya.houseledger.testing.FixedClock
import com.aditya.houseledger.testing.noonIst
import com.aditya.houseledger.testing.seedLedger
import com.aditya.houseledger.testing.testDb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class OnboardingGateTest {
    private lateinit var db: HouseLedgerDatabase

    @BeforeTest fun setUp() { db = testDb() }
    @AfterTest fun tearDown() { db.close() }

    @Test
    fun finishedNeedsHouseholdAndAnImportFact(): Unit = runBlocking {
        assertEquals(false, onboardingFinished(db).first())
        db.syncStateDao().upsert(SyncStateEntity(LEGACY_FIRST_IMPORT_KEY, "true"))
        assertEquals(false, onboardingFinished(db).first()) // no household yet
        seedLedger(db, FixedClock(noonIst("2026-12-10")))
        assertEquals(true, onboardingFinished(db).first())
    }

    @Test
    fun anEmptyLegacyCheckAlsoFinishesSetup(): Unit = runBlocking {
        seedLedger(db, FixedClock(noonIst("2026-12-10")))
        assertEquals(false, onboardingFinished(db).first())
        db.syncStateDao().upsert(SyncStateEntity(LEGACY_CHECKED_KEY, "true"))
        assertEquals(true, onboardingFinished(db).first())
    }
}
