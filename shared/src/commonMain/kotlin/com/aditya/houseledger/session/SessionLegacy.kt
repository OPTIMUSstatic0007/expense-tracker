package com.aditya.houseledger.session

import com.aditya.houseledger.csv.CsvExporter
import com.aditya.houseledger.csv.CsvImporter
import com.aditya.houseledger.legacy.LegacyImporter
import com.aditya.houseledger.onboarding.LegacyImportFlow
import kotlinx.datetime.TimeZone

/** The household id, or a plain failure when the account has none yet. */
private suspend fun AccountSession.householdIdOrFail(): String = db.householdDao().firstId() ?: error("no household yet")

/** The importer of the old app's data for this account (re-import, payment-text remapping). */
suspend fun AccountSession.legacyImporter(zone: TimeZone = TimeZone.currentSystemDefault()): LegacyImporter = LegacyImporter(
    db, entries, bootstrap, points, householdIdOrFail(), user.uid, zone, clock, ids, user,
)

/** Reads the old app's data from the cloud and imports it. The importer is built when the import runs. */
fun AccountSession.legacyImportFlow(zone: TimeZone = TimeZone.currentSystemDefault()): LegacyImportFlow =
    LegacyImportFlow(cloud, { kotlinx.coroutines.runBlocking { legacyImporter(zone) } }, db)

/** CSV export and import for this account. */
fun AccountSession.csvExporter(zone: TimeZone = TimeZone.currentSystemDefault()): CsvExporter = CsvExporter(db, zone)

suspend fun AccountSession.csvImporter(zone: TimeZone = TimeZone.currentSystemDefault()): CsvImporter =
    CsvImporter(db, entries, bootstrap, points, householdIdOrFail(), zone, clock, ids, user)
