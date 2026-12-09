# HouseLedger Plan 1: Data Core Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the new app's local data foundation. It covers:
- the money and date rules;
- the Room schema v1 with the history safety net;
- totals computed in SQL;
- restore points;
- the encrypted `.hlbackup` file;
- restore (merge and replace);
- CSV;
- the legacy-import mapper.

All of it sits inside a new Kotlin Multiplatform `:shared` module and an Android shell that runs daily maintenance.

**Architecture:**
- `:shared` is a KMP module with an Android target and a `desktop` JVM target. The JVM target is added now **only so database tests run on the laptop** with the bundled SQLite driver; there is no Windows app yet.
- Logic with no platform needs lives in `commonMain`.
- Code that needs `java.io`, `javax.crypto`, zip or raw SQLite files lives in a `jvmSharedMain` source set used by both targets (both are JVMs): `SqliteFiles`, `RestorePointManager`, `BackupCodec`, `RecoveryKey`.
- Common code reaches restore points only through the `RestorePoints` interface (Task 6).
- `:androidApp` is a thin Android application. It wires the shared code and schedules a daily worker.
- Firebase, sign-in and screens are **not** in this plan.

**Tech Stack:** Kotlin 2.2.10 (keep the repo's version), AGP 9.2.1, Gradle 9.4.1, KSP 2.2.10-2.0.2, Room KMP 2.8.5 + `androidx.sqlite:sqlite-bundled` 2.7.1, kotlinx-serialization-json, kotlinx-datetime, kotlinx-coroutines, Koin 4.2.x, WorkManager, Jetpack Compose (Android shell only). If a listed version won't resolve or compile with Kotlin 2.2.10, use the newest version that does and note it in the commit message.

**Spec:** `docs/superpowers/specs/2026-12-10-houseledger-native-rewrite-design.md`. Read §4, §7, §8, §9.2 and §12 before starting.

### Where this plan sits (release 1 = four plans, written one at a time)

| Plan | Delivers | Ends with |
|---|---|---|
| **1 Data core (this)** | §4.3, §7.1, §8, §9.2 mapper, §8.3 CSV | All data rules tested on the laptop; Android shell runs daily restore points |
| 2 Identity and sync | New keystore and Firebase registration (owner steps), Credential Manager sign-in, per-account database, `CloudStore` and Firestore, security rules and emulator tests, sync engine (§7.2–7.4), WorkManager triggers, legacy Firestore reader and import flow, legacy dump tool, Crashlytics | App signs in, imports the legacy data and syncs (debug UI) |
| 3 Screens | Themes A/B, navigation, Home, add sheet, detail and edit, swipe and undo, Recently deleted, search and filters, Insights, Data health, Compare / "Switching from the old app", backup export and restore screens, weekly auto-export, reminder, settings | First installable build for the cutover |
| 4 Add-ons | Wallet, category and tag management, recurring, budgets and notifications, quick-add parser, widget, Quick Settings tile, shortcut, app lock, household invite and join, update check | Release 2.0.0 |

## Global Constraints

- Package root `com.aditya.houseledger`. Android applicationId `com.aditya.houseledger`, app label `HouseLedger`. `:shared` namespace `com.aditya.houseledger.shared`.
- minSdk 26, compileSdk/targetSdk 36, JVM target 17.
- Money is `Long` paise everywhere. `Double` appears only as input to the legacy mapper.
- Times are epoch milliseconds (`Long`). `occurredDate` is local `YYYY-MM-DD` (String), computed with the device time zone.
- Room: `exportSchema = true`, schema directory `shared/schemas` (committed). **`fallbackToDestructiveMigration` must never appear.** The check is `grep -rn fallbackToDestructive shared androidApp`, which must return nothing.
- No code path hard-deletes rows from `entries` (or any synced table). Deletion means setting `deletedAt`.
- Every overwrite or delete of an entry first copies the previous row into `entry_history`.
- Do not modify anything under `app/` or `backend/` (sources). Never `git add` files under `app/release/`. Stage files by explicit path.
- Work on branch `feature/native-rewrite`. Never push. Every commit message ends with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Test commands:
  - `./gradlew :shared:desktopTest` (laptop, no device);
  - `./gradlew :androidApp:assembleDebug`;
  - `./gradlew :androidApp:connectedDebugAndroidTest` (needs the owner's phone or an emulator).

## Review Focus

1. **Legacy amounts with floating-point noise** (`0.1 + 0.2`, `19.99`, `1339.9999999`) must become exact paise (30, 1999, 134000), never off by one. Covered by Task 2 and Task 10.
2. **Entries saved near midnight.** An entry at 23:30 IST must land on that IST day, not the UTC day; and a phone in another time zone uses its own zone. Covered by Task 2.
3. **A restore point taken while recent writes are still only in the WAL file** must contain those writes. Covered by Task 6.
4. **An interrupted write.** A crash or failure mid-way through writing a restore point or backup file must never leave a half file that is listed as a healthy point or accepted on restore. Covered by Task 6 (temp file + rename) and Task 7 (truncated file → `Corrupt`).
5. **CSV text with commas, quotes, newlines and emoji, and files re-saved by Excel** (UTF-8 BOM, CRLF line endings) must import without shifting columns. Covered by Task 9.

---

## File Structure

```
settings.gradle.kts                      (modify: drop :backend, add :shared, :androidApp)
gradle/libs.versions.toml                (modify: add new versions/libs/plugins)
.gitignore                               (modify)
docs/superpowers/specs/mockups/          (move mockups here from .superpowers)
shared/build.gradle.kts
shared/schemas/                          (Room-generated, committed)
shared/src/commonMain/kotlin/com/aditya/houseledger/
  core/Clock.kt                Clock, IdGenerator, CurrentUser
  money/Money.kt               formatInr, parseRupeesToPaise, legacyRupeesToPaise
  money/LocalDates.kt          toOccurredDate, yearMonth helpers
  data/Enums.kt                EntryKind, WalletKind, CategoryKind, MemberRole, HistoryReason, RecurringFrequency, RecurringMode
  data/SyncMeta.kt             @Embedded sync columns
  data/entities/*.kt           one file per entity
  data/dao/*.kt                EntryDao, WalletDao, CategoryDao, TagDao, BudgetDao, RecurringDao, HouseholdDao, HistoryDao, SyncStateDao, SyncFailureDao, LedgerDao
  data/HouseLedgerDatabase.kt  database, converters, VERSION, ALL_MIGRATIONS
  data/DatabaseFactory.kt      expect builder + preMigrationSnapshotIfNeeded
  entries/EntryRepository.kt   add/update/softDelete/undo/history
  entries/EntryDraft.kt
  household/HouseholdBootstrap.kt
  ledger/EntryFilter.kt        filter + buildEntrySearchQuery
  ledger/LedgerRepository.kt   balances, month summary, category totals, search
  backup/points/RestorePointPolicy.kt   pure retention + RestorePoint, PointKind
  backup/points/RestorePoints.kt        interface used by common code
  backup/snapshot/BackupSnapshot.kt     @Serializable data of all backed-up tables
  backup/snapshot/SnapshotExporter.kt
  backup/restore/RestoreEngine.kt
  csv/CsvCodec.kt              RFC-4180 read/write
  csv/CsvExporter.kt
  csv/CsvImporter.kt           new format + legacy old-app format
  legacy/LegacyTransaction.kt
  legacy/PaymentTextMapper.kt
  legacy/CategoryMatcher.kt
  legacy/LegacyImporter.kt
shared/src/jvmSharedMain/kotlin/com/aditya/houseledger/
  backup/file/BackupCodec.kt   .hlbackup encode/decode
  backup/file/RecoveryKey.kt
  data/SqliteFiles.kt          VACUUM INTO, integrity check, user_version read, preMigrationSnapshotIfNeeded
  backup/points/RestorePointManager.kt  implements RestorePoints
shared/src/androidMain/...     DatabaseFactory actual (Context-based path)
shared/src/desktopMain/...     DatabaseFactory actual (File-based path)
shared/src/commonTest/...      pure tests
shared/src/desktopTest/...     database/file tests + TestDb.kt, FixedClock.kt, Fixtures.kt
androidApp/build.gradle.kts
androidApp/src/main/AndroidManifest.xml
androidApp/src/main/kotlin/com/aditya/houseledger/android/
  HouseLedgerApp.kt            Application: Koin start, schedule worker
  MainActivity.kt              placeholder Compose screen
  di/AppModule.kt
  work/DailyMaintenanceWorker.kt
androidApp/src/androidTest/kotlin/com/aditya/houseledger/android/DataCoreOnDeviceTest.kt
```

---

### Task 1: Branch, modules and build skeleton

**Files:**
- Modify: `settings.gradle.kts`, `gradle/libs.versions.toml`, `build.gradle.kts`, `.gitignore`
- Create: `shared/build.gradle.kts`, `androidApp/build.gradle.kts`, `androidApp/src/main/AndroidManifest.xml`, `androidApp/src/main/kotlin/com/aditya/houseledger/android/MainActivity.kt`, `shared/src/commonMain/kotlin/com/aditya/houseledger/core/Clock.kt`
- Move: `.superpowers/brainstorm/1547-1796843582/content/{visual-style,add-entry,screens-overview}.html` → `docs/superpowers/specs/mockups/`
- Test: `shared/src/commonTest/kotlin/com/aditya/houseledger/core/ClockTest.kt`

**Interfaces:**
- Produces:
  - `interface Clock { fun nowMs(): Long }`
  - `object SystemClock : Clock`
  - `interface IdGenerator { fun newId(): String }`
  - `object UuidGenerator : IdGenerator` (random UUID v4, lowercase string)
  - `interface CurrentUser { val uid: String; val displayName: String }`

- [ ] **Step 1: Create the branch.** `git checkout -b feature/native-rewrite`. Expected: switched to the new branch. The existing uncommitted `app/release` changes stay unstaged.
- [ ] **Step 2: Repo hygiene.**
  - Add `.superpowers/`, `google-services.json`, `**/google-services.json`, `local.properties` to `.gitignore`.
  - Run `git rm --cached app/google-services.json local.properties`. The files stay on disk.
  - Move the three mockup files into `docs/superpowers/specs/mockups/`.
  - Change the spec's §10 mockup path to `docs/superpowers/specs/mockups/`.
- [ ] **Step 3: `settings.gradle.kts`.** Remove `include(":backend")` and add `include(":shared", ":androidApp")`.
- [ ] **Step 4: Version catalog and root plugins.** Add the following, and declare the new plugins `apply false` in the root `build.gradle.kts`:
  - versions `roomKmp = "2.8.5"`, `sqliteBundled = "2.7.1"`, `kotlinxDatetime`, `kotlinxSerializationJsonNew` (current), `coroutines`, `koin`;
  - libraries for `androidx.room:room-runtime`, `room-compiler`, `androidx.sqlite:sqlite-bundled`, `kotlinx-datetime`, `kotlinx-coroutines-core`/`-test`, `koin-core`/`koin-android`/`koin-androidx-workmanager`, `work-runtime-ktx`;
  - plugins `kotlin-multiplatform` (version.ref kotlin), `android-kmp-library` (`com.android.kotlin.multiplatform.library`, version.ref agp), `room` (`androidx.room`, version.ref roomKmp).
  - Keep the existing `room = "2.6.1"` entries; the old `:app` uses them.
- [ ] **Step 5: `shared/build.gradle.kts`.**
  - Plugins: kotlin-multiplatform, android-kmp-library, ksp, room, kotlin-serialization.
  - Targets: the Android target (namespace `com.aditya.houseledger.shared`, compileSdk 36, minSdk 26) and `jvm("desktop")`.
  - Source set `jvmSharedMain` with `dependsOn(commonMain)`; `androidMain` and `desktopMain` both `dependsOn(jvmSharedMain)`.
  - commonMain deps: room-runtime, sqlite-bundled, coroutines, serialization-json, datetime, koin-core.
  - commonTest: `kotlin("test")`, coroutines-test.
  - `room { schemaDirectory("$projectDir/schemas") }`.
  - KSP: `add("kspAndroid", room-compiler)`, `add("kspDesktop", room-compiler)`.
- [ ] **Step 6: `androidApp` module.**
  - `androidApp/build.gradle.kts`: android-application + kotlin-compose, `applicationId = "com.aditya.houseledger"`, `versionCode = 1`, `versionName = "2.0.0-dev"`, minSdk 26, depends on `project(":shared")`, Compose BOM, activity-compose, material3, work-runtime-ktx, koin-android, koin-androidx-workmanager.
  - No google-services plugin yet (Plan 2).
  - Manifest: `android:label="HouseLedger"`, `android:allowBackup="true"`, `MainActivity` as launcher.
  - `MainActivity` shows a centred Text "HouseLedger".
- [ ] **Step 7: Write `ClockTest`.** `uuidGeneratorProducesDistinctLowercaseIds`: generate 1,000 ids; assert all distinct, each matches `^[0-9a-f-]{36}$`.
- [ ] **Step 8: Implement `Clock.kt`.** Contents as in Interfaces. `UuidGenerator` uses `kotlin.uuid.Uuid.random().toString()` (opt in to `ExperimentalUuidApi`).
- [ ] **Step 9: Verify the build.**
  - Run `./gradlew :shared:desktopTest :androidApp:assembleDebug :app:assembleDebug`. Expected: BUILD SUCCESSFUL, ClockTest passes.
  - If **only** `:app` fails because of the catalog or plugin changes, revert the change that caused it rather than editing `app/`.
- [ ] **Step 10: Commit.**
  ```bash
  git add .gitignore settings.gradle.kts build.gradle.kts gradle/libs.versions.toml shared androidApp docs/superpowers
  git commit -m "build: add shared KMP module and androidApp shell; untrack config files"
  ```

---

### Task 2: Money and local dates

**Files:**
- Create: `shared/src/commonMain/kotlin/com/aditya/houseledger/money/Money.kt`, `money/LocalDates.kt`
- Test: `shared/src/commonTest/kotlin/com/aditya/houseledger/money/MoneyTest.kt`, `LocalDatesTest.kt`

**Interfaces:**
- Produces:
  - `fun formatInr(paise: Long, showPlus: Boolean = false): String`
  - `fun parseRupeesToPaise(text: String): Long?`
  - `fun legacyRupeesToPaise(amount: Double): Long`
  - `fun toOccurredDate(epochMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()): String`
  - `fun yearMonthOf(occurredDate: String): String` (`"2026-12-10"` → `"2026-12"`)
  - `fun monthRange(yearMonth: String): Pair<String, String>` (first and last date, inclusive)

- [ ] **Step 1: Write the failing tests.**
```kotlin
// MoneyTest
@Test fun formatsIndianGroupingAndDropsZeroPaise() {
    assertEquals("₹845", formatInr(84_500))
    assertEquals("₹24,860.50", formatInr(2_486_050))
    assertEquals("₹1,23,456", formatInr(12_345_600))
    assertEquals("₹1,00,00,000.05", formatInr(1_000_000_005))
    assertEquals("₹0", formatInr(0))
    assertEquals("−₹845", formatInr(-84_500))            // U+2212 minus, as in the mockups
    assertEquals("+₹42,000", formatInr(4_200_000, showPlus = true))
}
@Test fun parsesUserInput() {
    assertEquals(84_500L, parseRupeesToPaise("845"))
    assertEquals(84_550L, parseRupeesToPaise("845.5"))
    assertEquals(123_456_00L, parseRupeesToPaise("1,23,456"))
    assertNull(parseRupeesToPaise("845.555"))
    assertNull(parseRupeesToPaise("abc"))
    assertNull(parseRupeesToPaise(""))
}
@Test fun legacyDoublesBecomeExactPaise() {          // Review Focus 1
    assertEquals(30L, legacyRupeesToPaise(0.1 + 0.2))
    assertEquals(1_999L, legacyRupeesToPaise(19.99))
    assertEquals(134_000L, legacyRupeesToPaise(1339.9999999))
    assertEquals(84_500L, legacyRupeesToPaise(845.0))
}
// LocalDatesTest                                     // Review Focus 2
@Test fun occurredDateUsesGivenZone() {
    val ms = 1_796_841_000_000L // 2026-12-09T18:30:00Z = 2026-12-10 00:00 IST
    assertEquals("2026-12-10", toOccurredDate(ms, TimeZone.of("Asia/Kolkata")))
    assertEquals("2026-12-09", toOccurredDate(ms, TimeZone.UTC))
    assertEquals("2026-12-09", toOccurredDate(ms - 1_800_000, TimeZone.of("Asia/Kolkata"))) // 23:30 IST
}
@Test fun monthHelpers() {
    assertEquals("2026-12", yearMonthOf("2026-12-10"))
    assertEquals("2028-02-01" to "2028-02-29", monthRange("2028-02"))
}
```
- [ ] **Step 2: Run them and confirm they fail.** Run `./gradlew :shared:desktopTest --tests "*MoneyTest*" --tests "*LocalDatesTest*"`. Expected: compilation FAIL, unresolved `formatInr`.
- [ ] **Step 3: Implement.**
  - `formatInr`: groups the last 3 digits, then pairs; shows `.xx` only when paise ≠ 0.
  - `parseRupeesToPaise`: strips commas and spaces, allows at most 2 decimals, uses `Long` arithmetic only.
  - `legacyRupeesToPaise` = `kotlin.math.round(amount * 100).toLong()`.
  - Dates use kotlinx-datetime.
- [ ] **Step 4: Run the tests.** Same command. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): money formatting/parsing in paise and local date helpers"`

---

### Task 3: Room schema v1

**Files:**
- Create: `data/Enums.kt`, `data/SyncMeta.kt`, `data/entities/*.kt`, `data/dao/*.kt` (CRUD for each), `data/HouseLedgerDatabase.kt`, `data/DatabaseFactory.kt` (expect) plus the android and desktop actuals
- Test: `shared/src/desktopTest/kotlin/com/aditya/houseledger/testing/{TestDb.kt,FixedClock.kt}`, `desktopTest/.../data/SchemaTest.kt`, `commonTest/.../data/MigrationsCoverageTest.kt`

**Interfaces:**
- Produces:
  - **Enums,** stored by `name` via `@TypeConverter`:
    - `EntryKind { EXPENSE, INCOME, TRANSFER, ADJUSTMENT }`
    - `WalletKind { CASH, BANK, UPI, CARD, OTHER }`
    - `CategoryKind { EXPENSE, INCOME, BOTH }`
    - `MemberRole { OWNER, MEMBER }`
    - `HistoryReason { EDIT, DELETE, UNDELETE, REMOTE_OVERWRITE, RESTORE, LEGACY_IMPORT, IMPORT_CLASH }`
    - `RecurringFrequency { MONTHLY, WEEKLY }`
    - `RecurringMode { AUTO, ASK }`
  - `@Serializable data class SyncMeta(editedAt: Long, editedBy: String, deletedAt: Long? = null, dirty: Boolean = true, serverUpdatedAt: Long? = null)`, embedded with no prefix.
  - **Entities.** Every one is `@Serializable`, and all except household, members, entry_history, sync_state and sync_failures embed `sync: SyncMeta`:
    - `EntryEntity(id: String PK, householdId, kind: EntryKind, amountPaise: Long, walletId: String, toWalletId: String?, categoryId: String?, payee: String = "", note: String = "", occurredAt: Long, occurredDate: String, createdBy: String, createdAt: Long, recurringRuleId: String?, legacyPaymentText: String?, sync)`. Indices: `occurredDate`, `deletedAt`, `dirty`, `walletId`, `categoryId`.
    - `WalletEntity(id PK, householdId, name, kind: WalletKind, openingBalancePaise: Long = 0, sortOrder: Int, archived: Boolean = false, sync)`
    - `CategoryEntity(id PK, householdId, name, emoji, kind: CategoryKind, sortOrder: Int, archived: Boolean = false, sync)`
    - `TagEntity(id PK, householdId, name, sync)`
    - `EntryTagEntity(entryId, tagId)` with a composite PK
    - `BudgetEntity(id PK, householdId, categoryId, monthlyLimitPaise: Long, startMonth: String, sync)`
    - `RecurringRuleEntity(id PK, householdId, kind, amountPaise, walletId, toWalletId?, categoryId?, payee, note, frequency, dayOfMonth: Int?, dayOfWeek: Int?, mode, nextDueDate: String, active: Boolean, sync)`
    - `HouseholdEntity(id PK, name, ownerUid, createdAt)`
    - `MemberEntity(householdId, uid, displayName, colour: Long, role: MemberRole, joinedAt)` with PK (householdId, uid)
    - `EntryHistoryEntity(historyId: Long autoGenerate PK, entryId, reason: HistoryReason, snapshotJson: String, recordedAt: Long)` with index `entryId`
    - `SyncStateEntity(key: String PK, value: String)`
    - `SyncFailureEntity(tableName, rowId, error, attempts: Int, lastAttemptAt: Long, nextAttemptAt: Long)` with PK (tableName, rowId)
  - **Database:**
    - `@Database(version = 1, exportSchema = true) @ConstructedBy(HouseLedgerDatabaseConstructor::class) abstract class HouseLedgerDatabase : RoomDatabase`
    - `companion object { const val VERSION = 1; val ALL_MIGRATIONS: List<Migration> = emptyList() }`
    - `expect object HouseLedgerDatabaseConstructor : RoomDatabaseConstructor<HouseLedgerDatabase>`
  - `expect class DatabaseFactory { fun builder(fileName: String): RoomDatabase.Builder<HouseLedgerDatabase>; fun pathOf(fileName: String): String }`
    - The Android actual takes `Context`; the desktop actual takes a base `File` directory.
    - Callers finish the builder with `.setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).addMigrations(*ALL_MIGRATIONS.toTypedArray()).build()`, via `fun RoomDatabase.Builder<HouseLedgerDatabase>.configured(): HouseLedgerDatabase` in commonMain.
  - **Test helpers:**
    - `fun testDb(file: File? = null): HouseLedgerDatabase` (in memory when `file` is null)
    - `class FixedClock(var now: Long) : Clock`

- [ ] **Step 1: Write the failing tests.**
  - `SchemaTest.insertAndReadEveryTable`: insert one row into each table through its DAO and read it back equal. Also `schemaJsonExported`: assert `File("schemas/com.aditya.houseledger.data.HouseLedgerDatabase/1.json").exists()` (path relative to the `shared` project dir).
  - `MigrationsCoverageTest.migrationsAreContiguous`: for each `n` in `1 until VERSION`, assert exactly one migration with `startVersion == n && endVersion == n + 1`. With VERSION = 1, the loop is empty and the test passes. It protects every later schema change.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*SchemaTest*"`.** Expected: FAIL (classes missing).
- [ ] **Step 3: Implement** the enums, converters, entities, DAOs (insert / upsert / get-by-id / observe-all; `EntryDao` also has `getByIds(ids)`), the database, the factory actuals and `configured()`.
- [ ] **Step 4: Run `./gradlew :shared:desktopTest`.** Expected: PASS, and `shared/schemas/.../1.json` exists.
- [ ] **Step 5: Run `grep -rn fallbackToDestructive shared androidApp`.** Expected: no output.
- [ ] **Step 6: Commit,** including `shared/schemas`. `git commit -m "feat(shared): Room schema v1 for entries, wallets, categories, household, history, sync state"`

---

### Task 4: Entry repository with history and soft delete

**Files:**
- Create: `entries/EntryDraft.kt`, `entries/EntryRepository.kt`
- Test: `desktopTest/.../entries/EntryRepositoryTest.kt`

**Interfaces:**
- Consumes: Task 1 `Clock`, `IdGenerator`, `CurrentUser`; Task 2 `toOccurredDate`; Task 3 DAOs and entities.
- Produces:
  - `data class EntryDraft(kind: EntryKind, amountPaise: Long, walletId: String, toWalletId: String? = null, categoryId: String? = null, payee: String = "", note: String = "", occurredAt: Long, tagIds: List<String> = emptyList(), recurringRuleId: String? = null, legacyPaymentText: String? = null, id: String? = null)`
  - `class InvalidEntry(val reason: String) : IllegalArgumentException(reason)`
  - `class EntryRepository(db: HouseLedgerDatabase, clock: Clock, ids: IdGenerator, user: CurrentUser, householdId: String, zone: TimeZone = TimeZone.currentSystemDefault())`, with:
    - `suspend fun add(draft: EntryDraft): String`
    - `suspend fun update(updated: EntryEntity)`
    - `suspend fun softDelete(id: String)`
    - `suspend fun undoDelete(id: String)`
    - `suspend fun upsertAsLocalEdit(entity: EntryEntity, reason: HistoryReason, keepEditedAt: Boolean = false)`. Used by restore (`keepEditedAt = false` → editedAt = now) and by legacy import (`keepEditedAt = true`).
    - `fun observeRecentlyDeleted(): Flow<List<EntryEntity>>` (deletedAt ≥ now − 30 days)
    - `suspend fun historyOf(entryId: String): List<EntryHistoryEntity>`
    - `suspend fun pruneHistory()` (deletes history older than 90 days)
  - Constants: `RECENTLY_DELETED_DAYS = 30`, `HISTORY_RETENTION_DAYS = 90`.

- [ ] **Step 1: Write the failing tests.** Use a `FixedClock` starting at 1_796_843_400_000 and a fake `CurrentUser("u1")`.
  - `addSetsSyncMetaAndDate`: the added entry has `dirty == true`, `editedBy == "u1"`, `editedAt == now`, `occurredDate` computed in the repo's zone, `createdBy == "u1"`.
  - `addValidates`: an amount ≤ 0 for EXPENSE throws `InvalidEntry`. EXPENSE/INCOME without `categoryId` throws. TRANSFER with `toWalletId == walletId` or null throws. ADJUSTMENT with amount 0 throws; ADJUSTMENT with −5000 succeeds.
  - `updateCopiesPreviousIntoHistory`: add, advance the clock 1 min, update the note → `historyOf(id)` has 1 row with reason EDIT whose `snapshotJson` decodes to the old note. The entry has `editedAt` = new now and `dirty == true`.
  - `softDeleteKeepsRowAndRecordsHistory`: after `softDelete`, `getById` is non-null with `deletedAt == now` and `dirty == true`; history has a DELETE row. `undoDelete` clears `deletedAt` and adds an UNDELETE history row.
  - `recentlyDeletedWindow`: delete at t0; at t0 + 29 days the list contains it; at t0 + 31 days it doesn't, but the row still exists in the table.
  - `pruneHistoryKeeps90Days`: history rows 91 days old are removed; 89-day-old ones stay.
  - `upsertAsLocalEditRestoreStampsNow`: an entity with editedAt = t0 − 10 days, reason RESTORE → stored editedAt == now, dirty == true, and history holds the previous local row if one existed.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*EntryRepositoryTest*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
  - Every write runs inside `db.useWriterConnection { it.immediateTransaction { … } }` (or `withTransaction`), so the history row and the entry change commit together.
  - `snapshotJson` is `Json.encodeToString(EntryEntity)`.
  - Tags are written to `entry_tags`; replacing the tag set on update is a delete-then-insert for that entry.
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): entry repository with soft delete, undo and history safety net"`

---

### Task 5: Household bootstrap, balances and search over the full table

**Files:**
- Create: `household/HouseholdBootstrap.kt`, `ledger/EntryFilter.kt`, `ledger/LedgerRepository.kt`, `data/dao/LedgerDao.kt`
- Test: `desktopTest/.../testing/Fixtures.kt`, `desktopTest/.../ledger/LedgerRepositoryTest.kt`, `desktopTest/.../household/HouseholdBootstrapTest.kt`

**Interfaces:**
- Consumes: Tasks 3 and 4.
- Produces:
  - `class HouseholdBootstrap(db, clock, ids)` with `suspend fun ensure(user: CurrentUser): String`, which returns the householdId. If none exists it creates:
    - household `"${user.displayName}'s home"`;
    - an OWNER member;
    - wallets Cash/CASH, Bank/BANK, UPI/UPI, Card/CARD (sortOrder 0–3);
    - categories, by `(name, emoji, kind)`:
      - Groceries 🛒 EXPENSE
      - Electricity ⚡ EXPENSE
      - Water 💧 EXPENSE
      - Gas 🔥 EXPENSE
      - Maintenance 🔧 EXPENSE
      - Medical 💊 EXPENSE
      - Rent 🏠 EXPENSE
      - Miscellaneous 📦 EXPENSE
      - Salary 💼 INCOME
      - Deposit 🏦 INCOME

    It is idempotent: a second call creates nothing.
  - `data class EntryFilter(fromDate: String? = null, toDate: String? = null, categoryIds: Set<String> = emptySet(), walletIds: Set<String> = emptySet(), tagIds: Set<String> = emptySet(), kinds: Set<EntryKind> = emptySet(), createdBy: String? = null, text: String? = null)`
  - `fun buildEntrySearchQuery(filter: EntryFilter): RoomRawQuery`
    - Excludes `deletedAt IS NOT NULL`.
    - Orders by `occurredAt DESC, id DESC`.
    - `text` matches payee, note or category name with `LIKE '%…%'`, case-insensitive, and escapes `%` and `_`.
  - `class LedgerRepository(db)` with:
    - `suspend fun totalBalance(): Long`
    - `suspend fun walletBalance(walletId: String): Long`
    - `suspend fun monthSummary(yearMonth: String): MonthSummary(spentPaise: Long, addedPaise: Long)`
    - `suspend fun categorySpend(fromDate: String, toDate: String): List<CategoryTotal(categoryId: String, totalPaise: Long)>`
    - `fun search(filter: EntryFilter): Flow<List<EntryEntity>>`
  - **Balance rules (spec §9.2 and the adjustment kind):**
    - `totalBalance` = Σ opening + Σ INCOME − Σ EXPENSE + Σ ADJUSTMENT. Transfers net to zero.
    - `walletBalance` = opening + INCOME − EXPENSE − transfers out + transfers in + ADJUSTMENT, all for that wallet.
    - `monthSummary` and `categorySpend` count only EXPENSE (spent) and INCOME (added).
    - All of them ignore deleted rows.

- [ ] **Step 1: Write `Fixtures.kt`.** `suspend fun seedLedger(db): Ids`, run after `ensure()`:
  - Bank opening 5_000_00.
  - INCOME 42_000_00 Bank 2026-12-09 Salary.
  - EXPENSE 845_00 UPI 2026-12-10 Groceries, payee "DMart".
  - EXPENSE 62_00 Cash 2026-12-10 Groceries, note "Milk".
  - EXPENSE 1_340_00 Bank 2026-12-09 Electricity, payee "MSEB".
  - TRANSFER 2_000_00 Bank→Cash 2026-12-05.
  - ADJUSTMENT −50_00 Cash 2026-12-01.
  - EXPENSE 100_00 Cash 2023-11-15 Medical.
  - EXPENSE 20_00 UPI 2027-01-02 Groceries.
  - EXPENSE 999_99 Cash 2026-12-08, then soft-deleted.
- [ ] **Step 2: Write the failing tests.**
```kotlin
@Test fun balances() = runTest {
    assertEquals(44_58_300L, ledger.totalBalance())
    assertEquals(1_78_800L, ledger.walletBalance(ids.cash))
    assertEquals(43_66_000L, ledger.walletBalance(ids.bank))
    assertEquals(-86_500L, ledger.walletBalance(ids.upi))
}
@Test fun monthSummariesAnyYear() = runTest {
    assertEquals(MonthSummary(2_24_700, 42_00_000), ledger.monthSummary("2026-12"))
    assertEquals(MonthSummary(10_000, 0), ledger.monthSummary("2023-11"))
    assertEquals(MonthSummary(2_000, 0), ledger.monthSummary("2027-01"))
}
@Test fun searchCoversWholeTable() = runTest {
    assertEquals(1, ledger.search(EntryFilter(text = "dmart")).first().size)
    assertEquals(3, ledger.search(EntryFilter(categoryIds = setOf(ids.groceries))).first().size)
    assertEquals(0, ledger.search(EntryFilter(text = "100%")).first().size) // % escaped, no crash
    assertTrue(ledger.search(EntryFilter()).first().none { it.sync.deletedAt != null })
}
```
  Add `HouseholdBootstrapTest`: `ensure` twice → 1 household, 4 wallets, 10 categories, 1 OWNER member.
- [ ] **Step 3: Run `./gradlew :shared:desktopTest --tests "*Ledger*" --tests "*HouseholdBootstrap*"`.** Expected: FAIL.
- [ ] **Step 4: Implement.** Totals are single SQL `SUM(CASE …)` queries in `LedgerDao`; nothing is summed in Kotlin.
- [ ] **Step 5: Run the tests.** Expected: PASS.
- [ ] **Step 6: Commit.** `git commit -m "feat(shared): household bootstrap, SQL balances and full-table search"`

---

### Task 6: Restore points

**Files:**
- Create: `commonMain/.../backup/points/RestorePointPolicy.kt`, `commonMain/.../backup/points/RestorePoints.kt`, `jvmSharedMain/.../backup/points/RestorePointManager.kt`, `jvmSharedMain/.../data/SqliteFiles.kt` (also holds `preMigrationSnapshotIfNeeded`)
- Test: `commonTest/.../backup/points/RestorePointPolicyTest.kt`, `desktopTest/.../backup/points/RestorePointManagerTest.kt`, `desktopTest/.../data/PreMigrationSnapshotTest.kt`

**Interfaces:**
- Consumes: Task 3 database, Task 1 `Clock`.
- Produces:
  - `enum class PointKind { SCHEDULED, BEFORE_ACTION }`
  - `@Serializable data class RestorePoint(id: String, kind: PointKind, label: String, createdAt: Long, fileName: String, healthy: Boolean, sizeBytes: Long)`
  - `object RestorePointPolicy { fun idsToKeep(points: List<RestorePoint>, nowMs: Long, zone: TimeZone): Set<String> }`
  - `interface RestorePoints { suspend fun create(kind: PointKind, label: String): RestorePoint; suspend fun list(): List<RestorePoint> }` in commonMain
  - `class RestorePointManager(db: HouseLedgerDatabase, factory: DatabaseFactory, dir: String, clock: Clock, ids: IdGenerator, zone: TimeZone) : RestorePoints` with:
    - `suspend fun create(kind: PointKind, label: String): RestorePoint`
    - `suspend fun createDailyIfMissing(): RestorePoint?`
    - `suspend fun list(): List<RestorePoint>` (newest first)
    - `suspend fun prune(): List<RestorePoint>` (returns those removed)
    - `suspend fun snapshotOf(point: RestorePoint, appVersion: String): BackupSnapshot` opens the point file read-only and runs `SnapshotExporter` on it. It is used by restore and arrives in Task 7, once `SnapshotExporter` exists; add it there.
    - The index lives in `dir/points.json`.
  - In `SqliteFiles` (jvmShared):
    - `fun vacuumInto(db: HouseLedgerDatabase, targetPath: String)`
    - `fun integrityOk(path: String): Boolean` (opens with `BundledSQLiteDriver`, `PRAGMA integrity_check` == "ok")
    - `fun userVersion(path: String): Int`
  - `fun preMigrationSnapshotIfNeeded(dbPath: String, targetVersion: Int, pointsDir: String, clock: Clock): String?` returns the snapshot path, or null.

- **Retention algorithm (implement exactly):**
  1. Unhealthy points never fill a bucket. They are kept for 30 days for inspection, then pruned.
  2. The newest healthy point (any kind) is always kept.
  3. BEFORE_ACTION points: keep those with `createdAt ≥ now − 30 days`, at most the 10 newest.
  4. SCHEDULED healthy points, bucketed in `zone`:
     - the newest point per calendar day, for the 7 most recent days that have a point;
     - the newest per ISO week, for the 4 most recent weeks that have a point;
     - the newest per calendar month, for the 12 most recent months that have a point.

     Keep the union of all three.

- [ ] **Step 1: Write the failing tests.**
  - `RestorePointPolicyTest.yearOfDailyPoints`:
    - Input: one healthy SCHEDULED point at 12:00 UTC on every day from 2026-01-01 to 2026-12-10, `now` = 2026-12-10T13:00Z, zone UTC.
    - Expected kept dates, exactly:
      - Dec 4–10;
      - Nov 22 and Nov 29;
      - Nov 30, Oct 31, Sep 30, Aug 31, Jul 31, Jun 30, May 31, Apr 30, Mar 31, Feb 28, Jan 31.
    - Total: 20.
  - `corruptNewestDoesNotCount`: the newest point is unhealthy → the previous healthy one is kept as the day bucket and as the "newest healthy".
  - `allCorruptExceptOldOne`: a single healthy point 200 days old, all newer ones unhealthy → the old one is kept.
  - `beforeActionLimits`: 12 BEFORE_ACTION points within 30 days → the 10 newest are kept. One 31 days old → dropped.
  - `RestorePointManagerTest.pointIncludesWalOnlyWrites` (Review Focus 3): file DB in a temp dir; add 3 entries (no checkpoint); `create(SCHEDULED, "daily")`; open the point file as a database → 3 entries; `healthy == true`.
  - `interruptedWriteIsNotIndexed` (Review Focus 4): make `vacuumInto` throw, by pointing at a read-only directory or using an injected failing writer → `create` throws, `list()` is empty, and no `*.tmp` file remains.
  - `createDailyIfMissing` returns null on the second call on the same local day.
  - `PreMigrationSnapshotTest`: a file with `user_version = 1` and target 2 → snapshot made and integrity OK; target 1 → null; missing file → null.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*RestorePoint*" --tests "*PreMigration*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
  - `create`: `VACUUM INTO 'dir/<id>.db.tmp'` → `integrityOk` → atomic rename to `<id>.db` → append to the index, written as `points.json.tmp` then renamed.
  - VACUUM must run outside a transaction. Use `useWriterConnection { it.execSQL(...) }`.
  - `preMigrationSnapshotIfNeeded` opens the file with the raw bundled driver, runs `PRAGMA wal_checkpoint(TRUNCATE)`, then `VACUUM INTO`.
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): restore points with GFS retention and pre-migration snapshot"`

---

### Task 7: The `.hlbackup` file

**Files:**
- Create: `commonMain/.../backup/snapshot/BackupSnapshot.kt`, `commonMain/.../backup/snapshot/SnapshotExporter.kt`, `jvmSharedMain/.../backup/file/BackupCodec.kt`, `jvmSharedMain/.../backup/file/RecoveryKey.kt`
- Modify: `jvmSharedMain/.../backup/points/RestorePointManager.kt` (add `snapshotOf`)
- Test: `desktopTest/.../backup/file/BackupCodecTest.kt`, `desktopTest/.../backup/file/RecoveryKeyTest.kt`, `desktopTest/.../backup/points/SnapshotOfPointTest.kt`

**Interfaces:**
- Consumes: Task 3 entities, Task 5 fixtures (in tests).
- Produces:
  - `@Serializable data class BackupSnapshot(manifest: BackupManifest, household: List<HouseholdEntity>, members: List<MemberEntity>, wallets: List<WalletEntity>, categories: List<CategoryEntity>, tags: List<TagEntity>, entryTags: List<EntryTagEntity>, entries: List<EntryEntity>, budgets: List<BudgetEntity>, recurringRules: List<RecurringRuleEntity>)`
    - It includes deleted rows (tombstones).
    - It excludes `entry_history`, `sync_state` and `sync_failures` (call: they are device-local).
  - `@Serializable data class BackupManifest(formatVersion: Int = 1, schemaVersion: Int, appVersion: String, householdId: String, createdAt: Long, counts: Map<String, Int>, sha256: Map<String, String> = emptyMap())`
  - `class SnapshotExporter(db)` with `suspend fun export(appVersion: String, clock: Clock): BackupSnapshot`
  - `object BackupCodec` with:
    - `fun encode(snapshot: BackupSnapshot, password: CharArray, recoveryKey: String, iterations: Int = 310_000): ByteArray`
    - `fun decode(bytes: ByteArray, secret: CharArray): BackupSnapshot`. It tries the password slot, then the recovery slot, and throws `BackupError`.
    - There is deliberately no way to read the manifest without the secret: it is inside the encryption.
  - `sealed class BackupError : Exception { object WrongSecret; object Corrupt; data class NewerSchema(val fileSchema: Int, val appSchema: Int); object NotABackup }`
  - `object RecoveryKey` with:
    - `fun generate(): String`: 24 chars of Crockford base32 (`0123456789ABCDEFGHJKMNPQRSTVWXYZ`), shown as 6 dash-separated groups of 4.
    - `fun normalize(input: String): String`: uppercase, strip spaces and dashes, map `O`→`0` and `I`/`L`→`1`.
    - `fun isValid(normalized: String): Boolean`: exactly 24 chars, all in the alphabet.
- **File layout (exact):**
  - `"HLBK"` (4 bytes ASCII)
  - `formatVersion` (1 byte = 1)
  - `headerLen` (4 bytes big-endian)
  - `headerJson` (UTF-8)
  - `iv` (12 bytes)
  - `ciphertext+tag`: AES-256-GCM, 128-bit tag, AAD = every byte before the iv.
  - Header: `{"kdf":"PBKDF2-HMAC-SHA256","iterations":N,"keys":[{"type":"password","salt":b64(16B),"iv":b64(12B),"wrapped":b64(48B)},{"type":"recovery",…}]}`.
  - Each `wrapped` is the 32-byte random data key encrypted with AES-GCM under PBKDF2(secret, salt, N, 256).
  - Plaintext: a zip with `manifest.json` plus one JSON file per list (`entries.json`, `wallets.json`, …). `manifest.sha256[file]` is the hex SHA-256 of each JSON file's bytes.

- [ ] **Step 1: Write the failing tests.** Use `iterations = 1_000` in tests for speed, plus one test at the default value.
  - `roundTripWithPassword`: seed the fixture, export, encode, decode with the password → equal snapshot. Entry count 9 including the tombstone.
  - `roundTripWithRecoveryKey`: decode with `RecoveryKey.normalize` applied to a lower-case, space-separated version of the key → equal.
  - `wrongPassword` → `BackupError.WrongSecret`.
  - `flippedCiphertextByte` → `Corrupt`. `truncatedFile` (drop the last 10 bytes) → `Corrupt` (Review Focus 4).
  - `newerSchema`: encode a snapshot whose manifest says `schemaVersion = HouseLedgerDatabase.VERSION + 1` → `NewerSchema`.
  - `notABackup`: random 100 bytes → `NotABackup`.
  - `checksumMismatch`: build the zip with a wrong sha256 entry via an internal test hook → `Corrupt`.
  - `defaultIterationsIs310k`: encode with the default; the header JSON contains `"iterations":310000`.
  - `RecoveryKeyTest`:
    - `generate()` matches `^([0-9A-HJKMNP-TV-Z]{4}-){5}[0-9A-HJKMNP-TV-Z]{4}$`;
    - `normalize("ab0o-il1x") == "AB00111X"`;
    - `isValid(normalize(generate()))` is true;
    - `isValid("U".repeat(24))` is false.
  - `SnapshotOfPointTest`: create a point from the fixture, then `snapshotOf(point)`'s entries equal `SnapshotExporter.export`'s entries.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*BackupCodec*" --tests "*RecoveryKey*"`.** Expected: FAIL.
- [ ] **Step 3: Implement** with `javax.crypto` (`PBKDF2WithHmacSHA256`, `AES/GCM/NoPadding`), `java.util.zip`, `java.security.SecureRandom` and `MessageDigest`. Wipe password char arrays after use.
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): encrypted .hlbackup format with password and recovery key"`

---

### Task 8: Restore engine (merge and replace)

**Files:**
- Create: `backup/restore/RestoreEngine.kt`
- Test: `desktopTest/.../backup/restore/RestoreEngineTest.kt`

**Interfaces:**
- Consumes:
  - Task 4 `EntryRepository.upsertAsLocalEdit`;
  - Task 6 `RestorePoints.create(BEFORE_ACTION, "before restore")`;
  - Task 7 `BackupSnapshot` (a snapshot from a restore point comes from `RestorePointManager.snapshotOf`; the engine doesn't open files).
- Produces:
  - `enum class RestoreMode { MERGE, REPLACE }`
  - `data class RestorePreview(entryCount: Int, deletedCount: Int, firstDate: String?, lastDate: String?, totalBalancePaise: Long, householdId: String)`
  - `data class RestoreResult(added: Int, replaced: Int, unchanged: Int, softDeleted: Int, beforeRestorePointId: String)`
  - `class RestoreEngine(db, entries: EntryRepository, points: RestorePoints, clock: Clock, user: CurrentUser)` with:
    - `fun preview(snapshot: BackupSnapshot): RestorePreview` (`entryCount` = non-deleted entries; balance computed from the snapshot with the same rules as Task 5)
    - `suspend fun apply(snapshot: BackupSnapshot, mode: RestoreMode): RestoreResult`
- **Rules (spec §8.2):**
  - Always create the "before restore" point first. If that fails, abort and change nothing.
  - **MERGE,** per synced row, in this order:
    1. **Missing locally → insert (`added`).** "Missing" also covers a row that is soft-deleted locally but alive in the backup; that row is brought back. Restore exists to undo accidental deletes.
    2. Present and alive, and the backup's `editedAt` > the local `editedAt` → overwrite (`replaced`).
    3. Otherwise leave it as it is (`unchanged`).
  - **REPLACE:** MERGE, plus soft-delete every local non-deleted row whose id is absent from the backup.
  - Every inserted, overwritten or soft-deleted row gets `editedAt = now`, `editedBy = user.uid`, `dirty = true`. Entries go through `upsertAsLocalEdit(…, RESTORE)` so history is kept.
  - Refuse a snapshot whose `householdId` differs from the local household. Throw `IllegalStateException("different household")`. Plan 3 shows this.

- [ ] **Step 1: Write the failing tests** (fixture DB, snapshot taken, then local changes):
  - `mergeRestoresDeletedAndEditedRows`: after the snapshot, delete entry A, edit entry B's note, add entry C. In the test's copy of the snapshot, change entry D's note and set its `editedAt` to now + 1 h. MERGE result:
    - A is back with deletedAt null, `dirty == true` and `editedAt == now`;
    - B keeps the local edit (local editedAt newer);
    - D has the backup's note;
    - C stays;
    - the result counts are `added = 1` (A), `replaced = 1` (D), `softDeleted = 0`.
  - `replaceSoftDeletesRowsMissingFromBackup`: same setup, REPLACE → C is soft-deleted (still present, deletedAt = now) and shows in recently deleted.
  - `restoreMakesBeforePointFirst`: `points.list()` gains one BEFORE_ACTION point labelled "before restore"; when the point creation is made to fail, the DB is unchanged.
  - `previewNumbers`: preview of the fixture snapshot → entryCount 8, deletedCount 1, firstDate "2023-11-15", lastDate "2027-01-02", totalBalancePaise 44_58_300.
  - `refusesOtherHousehold`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*RestoreEngine*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.** Do the whole apply in one transaction, after the point has been created.
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): restore engine with merge/replace that writes restored rows as local edits"`

---

### Task 9: CSV export and import

**Files:**
- Create: `csv/CsvCodec.kt`, `csv/CsvExporter.kt`, `csv/CsvImporter.kt`, `legacy/PaymentTextMapper.kt`, `legacy/CategoryMatcher.kt`
- Test: `commonTest/.../csv/CsvCodecTest.kt`, `commonTest/.../legacy/PaymentTextMapperTest.kt`, `desktopTest/.../csv/CsvImportExportTest.kt`

**Interfaces:**
- Consumes: Tasks 4 and 5.
- Produces:
  - `object CsvCodec` with `fun write(rows: List<List<String>>): String` (every field quoted, `"` doubled, `\r\n` line ends, UTF-8 BOM prefix) and `fun read(text: String): List<List<String>>` (RFC 4180; tolerates a BOM, `\n` or `\r\n`, unquoted fields, quoted newlines).
  - **New export columns, exact order:** `Date, Time, Kind, Amount, Wallet, To wallet, Category, Payee, Note, Tags, Added by, Id`.
    - Amount is rupees with 2 decimals, negative for ADJUSTMENT < 0.
    - Kind is `EntryKind.name`.
    - Tags are joined with a space, each prefixed with `#`.
  - `class CsvExporter(db)` with `suspend fun export(fromDate: String?, toDate: String?): String` (non-deleted rows only)
  - `object PaymentTextMapper` with `fun walletKindFor(text: String): WalletKind?`:
    - trim and lowercase;
    - `cash` → CASH;
    - `upi|gpay|google pay|phonepe|phone pe|paytm|bhim` → UPI;
    - `card|debit|credit|debit card|credit card` → CARD;
    - `bank|neft|imps|rtgs|transfer|bank transfer|net banking` → BANK;
    - blank → null; anything else → null.
  - `class CategoryMatcher(categories: List<CategoryEntity>)` with `fun find(name: String): CategoryEntity?` (case-insensitive, trimmed) and the constant `DEFAULT_NEW_CATEGORY_EMOJI = "🏷️"`
  - `data class CsvImportReport(imported: Int, duplicatesSkipped: Int, unmatchedPaymentTexts: Map<String, Int>, rowsRejected: List<Int>)`
  - `class CsvImporter(db, entries: EntryRepository, bootstrap: HouseholdBootstrap, points: RestorePoints, householdId: String, zone: TimeZone)` with `suspend fun import(text: String): CsvImportReport`
    - It detects the format by its header row.
    - New format: header equals the export columns; dedupe by `Id`.
    - Old-app format: lines before the header `Date,Entry Type,Category,Expense Type,Paid To,Notes,Debit,Credit,Balance` are skipped. Each row maps as:
      - date `yyyy-MM-dd` → `occurredAt` = 12:00 local on that date (call: the CSV has no time);
      - `Entry Type` Debit/Credit → EXPENSE/INCOME;
      - the amount is Debit or Credit parsed with `parseRupeesToPaise`;
      - the category is matched or created;
      - `Expense Type` → wallet through `PaymentTextMapper`; for blank or unmatched values, apply Task 10's defaults and keep the original text in `legacyPaymentText`;
      - Paid To → payee;
      - Notes → note.
    - Duplicate key for the old format: `(occurredDate, amountPaise, category name lowercase, payee lowercase)` against existing non-deleted entries.
    - Rows that fail parsing are listed by 1-based line number in `rowsRejected`; they are not imported and don't stop the import.
    - A "before import" restore point is created first, through `points`.

- [ ] **Step 1: Write the failing tests.**
  - `CsvCodecTest.roundTripsHardText` (Review Focus 5): a row with `He said "hi", ok`, a value with a newline, `₹845 🛒`, and an empty field → `read(write(rows)) == rows`.
  - `readsExcelSavedFile`: `"﻿a,b\r\n\"x,1\",2\r\n"` → `[[a,b],[x,1,2]]`.
  - `PaymentTextMapperTest`: `"GPay"`→UPI, `" Cash "`→CASH, `"Debit Card"`→CARD, `"NEFT"`→BANK, `""`→null, `"Mom"`→null.
  - `CsvImportExportTest.exportThenImportNewFormatIsNoOp`: fixture → export → import into the same DB → `imported 0, duplicatesSkipped 8`.
  - `importsOldAppCsv`: feed a literal old-app CSV containing:
    - the 3-line header block, totals and blank lines;
    - `"2026-11-02","Debit","Groceries","UPI","DMart","Ration, oil",845.00,0.00,…`
    - `"2026-11-01","Credit","Salary","","Office","",0.00,42000.00,…` (blank Expense Type);
    - `"2026-11-03","Debit","Medical","Mom","Chemist","",150.00,0.00,…` (unknown method).

    Expected:
    - 3 imported, with amounts 84500, 4200000 and 15000;
    - the first row's note is `Ration, oil` (the comma didn't shift columns);
    - the Credit row is in Bank, the unknown row is in the Other wallet with `legacyPaymentText == "Mom"`;
    - `unmatchedPaymentTexts == mapOf("Mom" to 1)`;
    - importing the same file again → 0 imported, 3 duplicates.
  - `badRowIsReportedNotFatal`: one row with amount `abc` → appears in `rowsRejected`; the other rows import.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*Csv*" --tests "*PaymentText*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.** The "Other" wallet (kind OTHER) is created on first need, via the same helper Task 10 uses: `suspend fun ensureOtherWallet(): String`. Put it in `household/HouseholdBootstrap.kt`.
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): CSV export and import incl. old-app CSV format"`

---

### Task 10: Legacy import mapper

**Files:**
- Create: `legacy/LegacyTransaction.kt`, `legacy/LegacyImporter.kt`
- Test: `desktopTest/.../legacy/LegacyImporterTest.kt`

**Interfaces:**
- Consumes:
  - Task 9 `PaymentTextMapper`, `CategoryMatcher`, `ensureOtherWallet`;
  - Task 4 `upsertAsLocalEdit(…, keepEditedAt = true)`;
  - Task 6 `RestorePoints`;
  - Task 2 `legacyRupeesToPaise`.
- Produces:
  - `data class LegacyTransaction(id: String, amount: Double, type: String, category: String, note: String, createdAt: Long, updatedAt: Long, deleted: Boolean)`. Plan 2's Firestore reader produces these.
  - `data class ImportReport(created: Int, updated: Int, unchanged: Int, tombstoned: Int, rejected: Int, clashes: List<String>, unmatchedPaymentTexts: Map<String, Int>, incomeDefaultedToBank: Int, expenseDefaultedToCash: Int, beforeImportPointId: String)`
  - `class LegacyImporter(db, entries: EntryRepository, bootstrap: HouseholdBootstrap, points: RestorePoints, householdId: String, ownerUid: String, zone: TimeZone)` with:
    - `suspend fun import(legacy: List<LegacyTransaction>): ImportReport`
    - `suspend fun remapPaymentText(text: String, walletId: String): Int`. It moves every entry with `legacyPaymentText == text` that is still in the Other wallet, and returns the count.
  - The SyncStateEntity key `"legacy.firstImportDone"` = `"true"` is written after the first successful import.
- **Mapping (spec §9.2, exact):**
  - Entry id = legacy id. `type` "Debit" → EXPENSE, "Credit" → INCOME; any other value is skipped and counted in `rejected` (no crash).
  - Amount via `legacyRupeesToPaise`.
  - Category matched case-insensitively, created with `DEFAULT_NEW_CATEGORY_EMOJI` if missing. Kind EXPENSE for Debit and INCOME for Credit.
  - `note` parsed as a JSON object: `notes` → note, `paidTo` → payee, `expenseType` → wallet.
    - Invalid JSON → the whole string goes to note, and the wallet is the blank default.
    - Matched kind → the household wallet of that kind (the first by sortOrder).
    - Blank → Bank for INCOME (`incomeDefaultedToBank++`), Cash for EXPENSE (`expenseDefaultedToCash++`).
    - Unmatched → Other wallet; `unmatchedPaymentTexts[text]++`.
    - The original non-blank text is always stored in `legacyPaymentText`.
  - `occurredAt = createdAt`, `occurredDate` via `toOccurredDate(createdAt, zone)`, `createdBy = ownerUid`, `createdAt = createdAt`.
  - `editedAt = updatedAt`, `editedBy = ownerUid`, `dirty = true`.
  - **First import** (state key absent): skip `deleted == true`.
  - **Re-import:**
    - deleted legacy row whose entry exists locally and isn't deleted → soft-delete it (`tombstoned++`), unless the local `editedAt` > legacy `updatedAt` (then it's a clash);
    - existing entry with local `editedAt` > legacy `updatedAt` → keep local, write the legacy-mapped version to history with IMPORT_CLASH, add to `clashes`;
    - otherwise, if the mapped content differs → overwrite with LEGACY_IMPORT history (`updated++`);
    - identical content → `unchanged++`, no write.
  - A "before import" restore point is created first.

- [ ] **Step 1: Write the failing tests** (after `ensure()`, with literal `LegacyTransaction`s):
  - `mapsFieldsAndAmounts`: Debit 845.0, category "groceries", note `{"notes":"Ration","expenseType":"GPay","paidTo":"DMart"}` → EXPENSE 84500, Groceries category (the existing one, not a duplicate), UPI wallet, payee DMart, note Ration, `legacyPaymentText` "GPay", dirty, `editedAt == updatedAt`.
  - `floatNoise`: amount `0.1 + 0.2` → 30 (Review Focus 1).
  - `badJsonGoesToNote`: note `"just text"` → note "just text", EXPENSE in Cash, `expenseDefaultedToCash == 1`.
  - `blankIncomeGoesToBank`: Credit with `expenseType ""` → Bank, `incomeDefaultedToBank == 1`.
  - `unknownMethodGoesToOther`: `"Mom"` → Other wallet created (kind OTHER), `unmatchedPaymentTexts == {"Mom":1}`. `remapPaymentText("Mom", cashId)` returns 1 and the entry moves to Cash.
  - `unknownCategoryCreated`: "Pets" → new category, emoji 🏷️, kind EXPENSE.
  - `firstImportSkipsDeleted`.
  - `reimportIsIdempotent`: the same list twice → the second run is `created 0, updated 0, unchanged n`.
  - `reimportCarriesOldAppDelete`: second run with row X now `deleted = true`, newer `updatedAt` → X soft-deleted, `tombstoned == 1`.
  - `reimportKeepsNewerLocalEdit`: edit X locally (clock after the legacy updatedAt); re-import with a changed amount → local kept, `clashes == [X]`, history has IMPORT_CLASH.
  - `makesBeforeImportPoint`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*LegacyImporter*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the whole suite, `./gradlew :shared:desktopTest`.** Expected: all PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): legacy Firestore transaction import mapper with clash handling"`

---

### Task 11: Android shell wiring and daily maintenance

**Files:**
- Create: `androidApp/src/main/kotlin/com/aditya/houseledger/android/HouseLedgerApp.kt`, `di/AppModule.kt`, `work/DailyMaintenanceWorker.kt`, `androidApp/src/androidTest/kotlin/com/aditya/houseledger/android/DataCoreOnDeviceTest.kt`
- Modify: `androidApp/src/main/AndroidManifest.xml` (`android:name=".HouseLedgerApp"`), `androidApp/build.gradle.kts` (androidTest deps: androidx.test runner/ext-junit, work-testing, coroutines-test)

**Interfaces:**
- Consumes: everything above.
- Produces:
  - `class LocalPlaceholderUser : CurrentUser` (uid `"local"`, displayName `"Me"`). Plan 2 replaces it with the signed-in user.
  - The database file is `houseledger-<uid>.db`. Before building, `preMigrationSnapshotIfNeeded` is called with `targetVersion = HouseLedgerDatabase.VERSION`.
  - The restore points directory is `filesDir/restore_points/<uid>/`.
  - `class DailyMaintenanceWorker : CoroutineWorker` does `createDailyIfMissing()`, then `prune()`, then `entries.pruneHistory()`. Each step is wrapped so one failure doesn't skip the others; `Result.retry()` if any failed.
  - It is scheduled from `HouseLedgerApp.onCreate` as unique periodic work `"daily-maintenance"`, every 24 h, `ExistingPeriodicWorkPolicy.KEEP`, constraint `setRequiresStorageNotLow(true)`.
  - App start also runs `createDailyIfMissing()` once, off the main thread.

- [ ] **Step 1: Write the on-device test.** `DataCoreOnDeviceTest`, with `@RunWith(AndroidJUnit4::class)`:
  - `createsDbAddsEntryAndHealthyPoint`: build the DB in a test file name, `ensure()`, add one EXPENSE, `create(SCHEDULED, "test")` → `healthy`, and the point file opens with 1 entry.
  - `maintenanceWorkerSucceeds`: run `DailyMaintenanceWorker` with `TestListenableWorkerBuilder` → `Result.success()`, and `list()` has 1 point.
- [ ] **Step 2: Run `./gradlew :androidApp:connectedDebugAndroidTest`** with the phone connected (USB debugging) or an emulator. Expected: FAIL (classes missing). If no device is available, record that in the task report and continue; the owner runs it later.
- [ ] **Step 3: Implement** the Koin module (`single` of DatabaseFactory, database, Clock, IdGenerator, CurrentUser, EntryRepository, LedgerRepository, RestorePointManager, HouseholdBootstrap), the Application class and the worker (`KoinWorkerFactory`).
- [ ] **Step 4: Run the tests.** `./gradlew :androidApp:assembleDebug :androidApp:connectedDebugAndroidTest`. Expected: BUILD SUCCESSFUL, 2 tests passed.
- [ ] **Step 5: Run the final checks.**
  - `./gradlew :shared:desktopTest :androidApp:assembleDebug`. Expected: PASS.
  - `grep -rn fallbackToDestructive shared androidApp`. Expected: no output.
  - `git status --short app/`. Expected: only the owner's pre-existing `app/release` changes.
- [ ] **Step 6: Commit.** `git commit -m "feat(android): app shell with Koin wiring and daily restore-point maintenance"`
