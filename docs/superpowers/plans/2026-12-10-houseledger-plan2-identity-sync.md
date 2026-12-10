# HouseLedger Plan 2: Identity and Sync Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The new app signs in with Google, keeps one local database per account, creates or adopts the account's household in Firestore, imports the old app's cloud data, and keeps the phone and the cloud in sync with failures that are retried and shown, all driven from a debug screen.

**Architecture:**
- Everything that decides anything lives in `:shared` `commonMain` and is tested on the laptop against a `FakeCloudStore`: the session (per-account database), cloud document mapping, the sync engine (push, pull, conflicts, failures, backoff), household onboarding, the legacy import flow and account data removal.
- Firestore, Firebase Auth, Credential Manager, Crashlytics and WorkManager live in `:androidApp` behind the `CloudStore` and `AuthGateway` interfaces (spec §5.5: release 2's Windows app must be able to bring its own cloud access).
- Security rules live in `firebase/` and are tested with the Firebase emulator; the Firestore implementation is tested against the same emulator.
- Screens are **not** in this plan. A single debug screen drives sign-in, import, sync and the counts.

**Tech Stack:** as Plan 1, plus Firebase Android BoM (newest 34.x), `firebase-auth`, `firebase-firestore`, `firebase-crashlytics` + Crashlytics Gradle plugin, `androidx.credentials` + `credentials-play-services-auth` + `com.google.android.libraries.identity.googleid`, `kotlinx-coroutines-play-services`, `androidx.lifecycle:lifecycle-process`, Google Services Gradle plugin 4.4.x (already in the root build). Node 24 + `firebase-tools` + `@firebase/rules-unit-testing` (dev only, in `firebase/`). If a listed version won't resolve or compile with Kotlin 2.2.10, use the newest that does and say so in the commit message.

**Spec:** `docs/superpowers/specs/2026-12-10-houseledger-native-rewrite-design.md`. Read §6, §7, §9.1, §9.2, §11 and §12 before starting. Plan 1 (`2026-12-10-houseledger-plan1-data-core.md`) built the data layer this plan uses; its follow-ups are in `2026-12-10-houseledger-plan1-followups.md`.

### Where this plan sits

| Plan | Delivers | Ends with |
|---|---|---|
| 1 Data core (done) | §4.3, §7.1, §8, §9.2 mapper, §8.3 CSV | Data rules tested on the laptop; daily restore points on Android |
| **2 Identity and sync (this)** | Keystore and Firebase registration (owner), legacy dump tool, per-account database, `CloudStore` + Firestore, security rules + emulator tests, sync engine (§7.2–7.4), WorkManager triggers, household onboarding, legacy import flow, Crashlytics, debug UI | App signs in, imports the legacy data and syncs (debug UI) |
| 3 Screens | Themes, navigation, all release-1 screens, backup/restore screens, weekly auto-export | First installable build for the cutover |
| 4 Add-ons | Management screens, recurring, budgets, quick-add, widget/tile/shortcut, app lock, invite/join, update check | Release 2.0.0 |

**This plan fixes the Firestore document shape (spec §12).** The first time the owner signs in with the real account (Owner checkpoint C), the documents written become real data. Every later change to a document's fields needs a `schema` bump and a reader that accepts both.

## Global Constraints

- Everything in Plan 1's Global Constraints still holds (package root `com.aditya.houseledger`, minSdk 26, compileSdk/targetSdk 36, JVM target 17, money is `Long` paise, epoch-ms times, local `occurredDate`, no `fallbackToDestructiveMigration`, no hard deletes of synced rows, history before every entry overwrite/delete, never touch `app/` or `backend/` sources, never `git add` under `app/release/`, stage by explicit path, branch `feature/native-rewrite`, never push, commit trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`).
- The fallback check is `git grep -n fallbackToDestructive -- shared androidApp` (must print nothing). Plan 1's `grep -rn` form matches build outputs.
- **Legacy `users/{uid}/transactions` is never written or deleted by the new app.** Read-only, for import and the dump tool.
- Firestore layout exactly as spec §6.1: `users/{uid}`, `households/{hid}`, `households/{hid}/{entries|wallets|categories|tags|budgets|recurring}/{id}`, `invites/{code}`.
- Every synced document carries `updatedAt` (server timestamp), `editedAt` (client ms), `editedBy` (uid), `deletedAt` (null or ms) and `schema` (int, `1` in this plan). `dirty` and `serverUpdatedAt` are local only and never written to the cloud.
- Conflicts: last writer wins per document by `editedAt`; on equal `editedAt` the larger `editedBy` string wins. The losing entry version goes to `entry_history`.
- Push backoff after a failure: 30 s, 2 min, 10 min, 1 h, then hourly. A failure is never dropped; it stays in `sync_failures` until the row pushes.
- Pull window: `updatedAt > cursor − 5 minutes` per collection, tombstones included.
- Signing out closes the database and deletes nothing. One database file per account: `houseledger-<uid>.db`.
- Secrets never enter git: `google-services.json` (already ignored), `keystore.properties`, `*.jks`/`*.keystore`, `tools/legacy-dump/service-account.json`.
- Test commands: `./gradlew :shared:desktopTest`, `./gradlew :androidApp:assembleDebug`, `./gradlew :androidApp:connectedDebugAndroidTest` (emulator or phone until Checkpoint C; once the owner's phone holds real data it runs on the EMULATOR only, never on the phone: the debug build shares the applicationId, and the test run uninstalls the app afterwards, which wipes `houseledger-<uid>.db`, the restore points and any unsynced rows; ruling R16), `cd firebase && npm test` (rules, starts the emulator itself).

## Review Focus

1. **An edit made while that row's push is in flight** must stay dirty and push again; it must never be marked clean by the earlier push's success. Pinned in Task 6 (`editDuringPushStaysDirty`).
2. **Signing in on a reinstalled phone or a second device** must adopt the household already in the cloud. It must not create a second household or duplicate default wallets and categories. Pinned in Task 8 (`reinstallAdoptsCloudHousehold`).
3. **Repeated pulls of the same documents** (the 5-minute overlap, listener plus periodic job) must be idempotent: no new history rows, no rows turned dirty, no cursor going backwards. Pinned in Task 7 (`repeatedPullIsIdempotent`).
4. **A device whose clock is wrong**, so its edit loses to an older-looking remote edit, must keep the losing version recoverable in `entry_history`, never silently gone. Pinned in Task 7 (`remoteWinKeepsLocalInHistory`) and Task 6 (`pushRemoteWonKeepsLocalInHistory`).
5. **Process death or sign-out in the middle of a sync** must never lose a dirty row or delete a file, and signing in as another account must open a different file with none of the first account's rows. Pinned in Task 4 (`switchingAccountsSwitchesFiles`) and Task 9 (`signOutWithDirtyRowsKeepsThemAndPushesOnReturn`).

---

## Owner checkpoints

The owner does these by hand; the executor stops and asks when it reaches one.

**Checkpoint A (before Task 1):**
1. Create the new release keystore (Android Studio → Build → Generate Signed App Bundle/APK → Create new), alias `houseledger`. Store the `.jks` file **and its passwords in at least two places off the laptop** (Google Drive and a pendrive). Losing it blocks every future update (spec §9.1).
2. Write `keystore.properties` in the repo root (gitignored by Task 1): `storeFile=<absolute path>`, `storePassword=…`, `keyAlias=houseledger`, `keyPassword=…`.
3. Firebase console → project `expensetrackercloud-10376` → Add app → Android → package `com.aditya.houseledger`, nickname "HouseLedger". Add the SHA-1 **and** SHA-256 of both the debug key (`./gradlew :androidApp:signingReport`) and the new release key. Download `google-services.json` into `androidApp/`.
4. Firebase console → Firestore → Rules: copy the current rules text into `firebase/legacy-rules-console-2026-12.txt` (Task 10 commits it as the record of what the old app needs).

**Checkpoint B (after Task 2, before Task 8 runs against real data):** run the legacy dump tool once and keep the JSON off the phone and off the laptop (spec §12 pre-step). In the old app: Database Center → Sync Now (nothing pending), then export CSV and keep it off the phone.

**Checkpoint C (after Task 14):** the end-to-end run on the owner's phone with the RELEASE-signed build (Task 14 Step 4; ruling R16).

---

## File Structure

```
.gitignore                                   (modify: keystore.properties, *.jks, *.keystore, service-account.json, firebase/node_modules)
gradle/libs.versions.toml                    (modify)
androidApp/build.gradle.kts                  (modify: google-services + crashlytics plugins, signing, deps)
tools/legacy-dump/package.json, dump.mjs, format.mjs, format.test.mjs, README.md
firebase/firebase.json, .firebaserc, firestore.rules, firestore.indexes.json, package.json
firebase/legacy-rules-console-2026-12.txt    (owner-supplied record)
firebase/test/rules.test.mjs
shared/src/commonMain/kotlin/com/aditya/houseledger/
  session/SignedInUser.kt          SignedInUser : CurrentUser
  session/AccountSession.kt        everything bound to one signed-in account
  session/SessionManager.kt        open/close sessions, current: StateFlow
  session/AccountDataRemover.kt    guarded "remove this account's data from this phone"
  session/BackupLog.kt             last off-phone backup time (sync_state)
  sync/CloudCollection.kt          enum of synced collections
  sync/CloudStore.kt               interface + RemoteDoc, PushOutcome, RemoteHousehold, UserProfile
  sync/CloudMapping.kt             entity <-> JsonObject per collection
  sync/ConflictRule.kt             remoteWins(...)
  sync/Backoff.kt                  retry delays
  sync/SyncEngine.kt               push, pull, syncOnce, retry
  sync/SyncStatus.kt               SYNCED / PENDING / FAILED flow
  onboarding/HouseholdOnboarding.kt create or adopt household
  onboarding/LegacyImportFlow.kt   first import + re-import, last report
  (modify) entries/EntryRepository.kt   applyRemote, markPushed, householdId supplier, idempotent delete/undo, add() keeps identity
  (modify) data/dao/*.kt                dirty queries, conditional markClean, failure queries
  (modify) household/HouseholdBootstrap.kt  adopt(...)
  (modify) money/Money.kt               legacyRupeesToPaise rounding documented
  (modify) backup/points/RestorePoints.kt + jvmSharedMain RestorePointManager  suspend vacuum, transaction guard
shared/src/commonTest/.../sync/FakeCloudStore.kt  (test double, used by desktopTest too via commonTest)
shared/src/desktopTest/.../session, sync, onboarding tests
androidApp/src/main/kotlin/com/aditya/houseledger/android/
  cloud/FirestoreCloudStore.kt     CloudStore on the Firebase SDK
  cloud/FirestoreJson.kt           JsonObject <-> Firestore map
  auth/GoogleAuthGateway.kt        Credential Manager + FirebaseAuth
  session/AndroidSessionOpener.kt  builds AccountSession for a uid (db file, points dir)
  work/SyncWorker.kt, work/SyncScheduler.kt, sync/ForegroundSync.kt
  debug/DebugScreen.kt             the only screen in this plan
  (modify) HouseLedgerApp.kt, di/AppModule.kt, MainActivity.kt, work/DailyMaintenanceWorker.kt
androidApp/src/androidTest/.../FirestoreCloudStoreTest.kt, SyncWorkerTest.kt
```

---

### Task 1: Release signing, Firebase plugins and repo hygiene

**Files:**
- Modify: `.gitignore`, `gradle/libs.versions.toml`, `androidApp/build.gradle.kts`
- Test: build verification only

**Interfaces:**
- Produces: release builds signed with the new key when `keystore.properties` exists; `R.string.default_web_client_id` generated from `androidApp/google-services.json`; Crashlytics collection off in debug builds.

- [ ] **Step 1: Confirm Owner checkpoint A is done** (`androidApp/google-services.json` and `keystore.properties` exist). If not, stop and ask.
- [ ] **Step 2: Add to `.gitignore`:** `keystore.properties`, `*.jks`, `*.keystore`, `tools/legacy-dump/service-account.json`, `firebase/node_modules/`, `firebase/*-debug.log`. Verify `git check-ignore androidApp/google-services.json keystore.properties` prints both paths.
- [ ] **Step 3: Wire the build.** Apply `com.google.gms.google-services` and `com.google.firebase.crashlytics` in `androidApp`. Add the Firebase BoM and the libraries listed in Tech Stack to `androidApp`. Add `signingConfigs.create("release")` that reads `keystore.properties` from the root project when the file exists, and use it for `buildTypes.release`. Set the manifest placeholder `crashlyticsEnabled` to `false` for debug and `true` for release, and reference it from `<meta-data android:name="firebase_crashlytics_collection_enabled" android:value="${crashlyticsEnabled}"/>`.
- [ ] **Step 4: Verify.** `./gradlew :androidApp:assembleDebug :androidApp:assembleRelease` → BUILD SUCCESSFUL. `apksigner verify --print-certs androidApp/build/outputs/apk/release/*.apk` shows the new key's SHA-256 (not the debug key). `git status --short` shows no secret files.
- [ ] **Step 5: Commit.** `git commit -m "build(android): release signing from keystore.properties, Firebase and Crashlytics plugins"`

---

### Task 2: Legacy Firestore dump tool

**Files:**
- Create: `tools/legacy-dump/package.json`, `tools/legacy-dump/dump.mjs`, `tools/legacy-dump/format.mjs`, `tools/legacy-dump/README.md`
- Test: `tools/legacy-dump/format.test.mjs`

**Interfaces:**
- Produces: `exports/legacy-firestore-<uid>-<yyyymmdd>.json` (gitignored `exports/`) with `{ "uid", "exportedAt", "count", "transactions": [ … every field of every doc, including deleted … ] }`.
- `format.mjs` exports `toDumpJson(uid, exportedAtMs, docs)` where `docs` is `[{ id, data }]`; Firestore `Timestamp` values become epoch ms, everything else is copied as is; output sorted by `id`.

- [ ] **Step 1: Write the failing test** (`node:test`):
  - `keepsDeletedDocsAndEveryField`: two docs, one with `deleted: true` and an unknown extra field → both present, extra field kept, `count == 2`.
  - `timestampsBecomeMillis`: a fake `{ toMillis: () => 1700000000000 }` value → `1700000000000`.
  - `sortedById`.
- [ ] **Step 2: Run `cd tools/legacy-dump && npm test`.** Expected: FAIL (module missing).
- [ ] **Step 3: Implement.** `dump.mjs <uid>` uses `firebase-admin` with `GOOGLE_APPLICATION_CREDENTIALS` or `./service-account.json`, reads `users/<uid>/transactions` with `.get()` only (no writes anywhere; the README says so and why), writes the file atomically (temp then rename) and prints the count. The README explains how to download a service-account key (Firebase console → Project settings → Service accounts) and to delete it after the dump.
- [ ] **Step 4: Run `npm test`.** Expected: PASS. `node dump.mjs` with no argument prints usage and exits non-zero.
- [ ] **Step 5: Commit.** `git commit -m "feat(tools): read-only legacy Firestore dump to JSON"` Then stop for **Owner checkpoint B**.

---

### Task 3: Plan 1 follow-ups the sync engine depends on

**Files:**
- Modify: `backup/points/RestorePoints.kt`, `jvmSharedMain/.../backup/points/RestorePointManager.kt`, `jvmSharedMain/.../data/SqliteFiles.kt`, `entries/EntryRepository.kt`, `money/Money.kt`, `androidApp/.../di/AppModule.kt`
- Test: `desktopTest/.../backup/points/RestorePointManagerTest.kt`, `desktopTest/.../entries/EntryRepositoryTest.kt`, `commonTest/.../money/MoneyTest.kt`

**Interfaces:**
- Produces:
  - `RestorePointManager(…, vacuum: suspend (HouseLedgerDatabase, String) -> Unit = SqliteFiles::vacuumInto)`; `SqliteFiles.vacuumInto` becomes `suspend` and uses the database's writer connection without `runBlocking`.
  - `RestorePoints.create` throws `IllegalStateException("restore point inside a transaction")` when called from inside `writeTx` (detect with a coroutine-context marker element that `writeTx` adds).
  - `EntryRepository(db, clock, ids, user, householdId: suspend () -> String, zone)`: the household id is read when a write needs it. `AppModule` passes `{ db.householdDao().firstId() ?: error("no household yet") }`, which removes the `runBlocking` from the factory (Task 4 then moves it into the session).
  - `EntryRepository.add` with an existing id keeps the stored row's `createdAt`, `createdBy` and `serverUpdatedAt`.
  - `softDelete` of an already-deleted entry and `undoDelete` of a live entry change nothing (no history, not dirty).
  - `legacyRupeesToPaise(amount)` = `(amount * 100).roundToLong()` (ties round up; amounts are positive), KDoc says so.
- [ ] **Step 1: Write the failing tests:**
  - `createInsideWriteTxIsRefused`: `db.writeTx { points.create(BEFORE_ACTION, "x") }` throws `IllegalStateException`; `points.list()` is unchanged.
  - `vacuumIsSuspendAndWorksFromCoroutine`: existing restore-point tests still pass with the suspend lambda.
  - `addWithExistingIdKeepsIdentity`: add entry X, set its `serverUpdatedAt = 5` via upsert, `add(draft.copy(id = X))` → `createdAt`, `createdBy`, `serverUpdatedAt == 5` unchanged, history has one EDIT row.
  - `softDeleteTwiceIsNoOp` and `undoLiveIsNoOp`: second call adds no history row and `editedAt` is unchanged.
  - `householdIdReadOnWrite`: a repository built before the household exists can add an entry after `HouseholdBootstrap.ensure()`.
  - `tiesRoundUp`: `legacyRupeesToPaise(0.125) == 13L`, `legacyRupeesToPaise(0.1 + 0.2) == 30L`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest`.** Expected: the new tests FAIL.
- [ ] **Step 3: Implement** the interfaces above.
- [ ] **Step 4: Run `./gradlew :shared:desktopTest :androidApp:assembleDebug`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "fix(shared): suspend vacuum with transaction guard, lazy household id, idempotent delete/undo"`

---

### Task 4: Session and per-account database

**Files:**
- Create: `session/SignedInUser.kt`, `session/AccountSession.kt`, `session/SessionManager.kt`, `androidApp/.../session/AndroidSessionOpener.kt`
- Modify: `androidApp/.../di/AppModule.kt`, `androidApp/.../HouseLedgerApp.kt`, `androidApp/.../work/DailyMaintenanceWorker.kt`
- Test: `desktopTest/.../session/SessionManagerTest.kt`

**Interfaces:**
- Produces:
  - `data class SignedInUser(override val uid: String, override val displayName: String, val email: String?) : CurrentUser`
  - `class AccountSession(val user: SignedInUser, val db: HouseLedgerDatabase, val entries: EntryRepository, val ledger: LedgerRepository, val points: RestorePoints, val bootstrap: HouseholdBootstrap, val clock: Clock, val ids: IdGenerator) : AutoCloseable` (Task 6 adds `engine`; `close()` closes the database only).
  - `class SessionManager(private val open: suspend (SignedInUser) -> AccountSession)` with `val current: StateFlow<AccountSession?>`, `suspend fun signIn(user: SignedInUser): AccountSession` (closes any other open session first; signing in as the already-open uid returns it), `suspend fun signOut()`, `fun requireCurrent(): AccountSession`.
  - Android: `AndroidSessionOpener(context, factory, clock, ids)` builds the session for `houseledger-<uid>.db` with `restore_points/<uid>/` and the pre-migration snapshot in `restore_points/<uid>/pre-migration/` (keep Plan 1 Task 11's order: snapshot before the database is built).
  - Koin: `SessionManager` is a `single`; nothing account-bound is a `single` any more. `LocalPlaceholderUser` is deleted. Until Task 12 lands, `HouseLedgerApp` signs in `SignedInUser("local", "Me", null)` at start so the app keeps working.
  - `DailyMaintenanceWorker` uses `sessionManager.current.value`; with no session it returns `Result.success()` and does nothing.
- [ ] **Step 1: Write the failing tests** (desktop opener writes into a temp dir):
  - `switchingAccountsSwitchesFiles`: sign in A, add an entry, sign in B → B's database has 0 entries, files `houseledger-A.db` and `houseledger-B.db` both exist; sign in A again → the entry is there.
  - `signOutDeletesNothing`: sign in A, add an entry, `signOut()` → `current.value == null`, `houseledger-A.db` still exists and still has the row when reopened.
  - `signInSameUidReturnsOpenSession`: two `signIn(A)` calls → same instance, opener called once.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*SessionManager*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.** `signIn`/`signOut` are serialised with a `Mutex`.
- [ ] **Step 4: Run `./gradlew :shared:desktopTest :androidApp:assembleDebug :androidApp:connectedDebugAndroidTest`.** Expected: PASS (update `DataCoreOnDeviceTest` to build its objects through a session).
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): per-account session; sign-out closes the database and deletes nothing"`

---

### Task 5: Cloud documents, the `CloudStore` interface and a fake

**Files:**
- Create: `sync/CloudCollection.kt`, `sync/CloudStore.kt`, `sync/CloudMapping.kt`, `sync/ConflictRule.kt`, `commonTest/.../sync/FakeCloudStore.kt`
- Test: `commonTest/.../sync/CloudMappingTest.kt`, `commonTest/.../sync/ConflictRuleTest.kt`, `commonTest/.../sync/FakeCloudStoreTest.kt`

**Interfaces:**
- Produces:
  - `enum class CloudCollection(val path: String) { ENTRIES("entries"), WALLETS("wallets"), CATEGORIES("categories"), TAGS("tags"), BUDGETS("budgets"), RECURRING("recurring") }`
  - `data class RemoteDoc(val id: String, val fields: JsonObject, val updatedAtMs: Long?)` (`fields` never contains `updatedAt`).
  - `sealed interface PushOutcome { data class Written(val serverUpdatedAtMs: Long) : PushOutcome; data class RemoteWon(val remote: RemoteDoc) : PushOutcome }`
  - `data class RemoteMember(val uid: String, val name: String, val colour: Long, val role: MemberRole, val joinedAt: Long)`
  - `data class RemoteHousehold(val id: String, val name: String, val ownerUid: String, val members: List<RemoteMember>, val createdAt: Long)`
  - `data class UserProfile(val uid: String, val displayName: String, val householdId: String?, val createdAt: Long)`
  - `interface CloudStore`:
    - `suspend fun push(hid: String, collection: CloudCollection, id: String, fields: JsonObject, remoteWins: (RemoteDoc) -> Boolean): PushOutcome` (one transaction: read, decide, write with `updatedAt` = server time)
    - `suspend fun pullSince(hid: String, collection: CloudCollection, sinceMs: Long): List<RemoteDoc>` (ordered by `updatedAt`, tombstones included)
    - `fun changes(hid: String): Flow<Unit>` (emits when any of the household's collections or its household doc changes)
    - `suspend fun readHousehold(hid: String): RemoteHousehold?`, `suspend fun createHousehold(h: RemoteHousehold)`
    - `suspend fun readUserProfile(uid: String): UserProfile?`, `suspend fun writeUserProfile(p: UserProfile)`
    - `suspend fun countLive(hid: String, collection: CloudCollection): Long` (documents with `deletedAt == null`)
    - `suspend fun readLegacyTransactions(uid: String): List<LegacyTransaction>`
  - `object CloudMapping` with, for each synced table, `toFields(row): JsonObject` and `fromDoc(hid, doc): Row`. Entries: `toFields(entry: EntryEntity, tagIds: List<String>)` and `entryFromDoc(hid, doc): Pair<EntryEntity, List<String>>`. Field names equal the entity property names; plus `editedAt`, `editedBy`, `deletedAt`, `schema = 1`, and `tagIds` for entries. `householdId`, `dirty` and `serverUpdatedAt` are not written; `fromDoc` sets `householdId = hid`, `dirty = false`, `serverUpdatedAt = doc.updatedAtMs`.
  - `object ConflictRule { fun remoteWins(remoteEditedAt: Long, remoteEditedBy: String, localEditedAt: Long, localEditedBy: String): Boolean }` = remote newer, or equal and `remoteEditedBy > localEditedBy`.
  - `FakeCloudStore(serverClock: () -> Long)` in commonTest: in-memory, honours `remoteWins`, stamps `updatedAt`, supports `failNext(collection, id, error)`, `setRemote(...)` and `writes` (log) for assertions.
- [ ] **Step 1: Write the failing tests:**
  - `everyTableRoundTrips`: for one row of each table (entry with two tags and a tombstone, wallet, category, tag, budget, recurring rule) `fromDoc(hid, RemoteDoc(id, toFields(row), 99))` equals the row with `dirty = false, serverUpdatedAt = 99`.
  - `fieldsNeverCarryLocalColumns`: no `dirty`, `serverUpdatedAt`, `householdId` or `updatedAt` key in any `toFields` output; `schema == 1`.
  - `unknownFieldsAreIgnored`: a doc with an extra field maps fine (forward compatibility).
  - `conflictRule`: newer remote wins; older loses; equal time → `"b" > "a"` wins for remote `"b"`; identical → local keeps (false).
  - `fakePushHonoursRemoteWins` and `fakePullIncludesTombstonesInOrder`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*CloudMapping*" --tests "*ConflictRule*" --tests "*FakeCloudStore*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): CloudStore interface, document mapping v1 and conflict rule"`

---

### Task 6: Sync engine: push, failures, backoff and status

**Files:**
- Create: `sync/Backoff.kt`, `sync/SyncEngine.kt`, `sync/SyncStatus.kt`
- Modify: `data/dao/*Dao.kt` (dirty queries, conditional clean, failure queries), `entries/EntryRepository.kt`, `session/AccountSession.kt`
- Test: `desktopTest/.../sync/SyncPushTest.kt`, `commonTest/.../sync/BackoffTest.kt`

**Interfaces:**
- Consumes: Task 5 `CloudStore`, `CloudMapping`, `ConflictRule`; Task 4 `AccountSession`.
- Produces:
  - In each synced DAO: `suspend fun getDirty(): List<Row>`, `fun observeDirtyCount(): Flow<Int>`, `@Query("UPDATE <table> SET dirty = 0, serverUpdatedAt = :serverUpdatedAt WHERE id = :id AND editedAt = :editedAt") suspend fun markClean(id: String, editedAt: Long, serverUpdatedAt: Long): Int`.
  - `SyncFailureDao`: `getAll()`, `observeCount(): Flow<Int>`, `delete(tableName, rowId)`, `dueBefore(now): List<SyncFailureEntity>`, `earliestNextAttempt(): Long?`.
  - `EntryRepository.applyRemote(remote: EntryEntity, tagIds: List<String>)`: if a local row exists and its content (everything except `sync.dirty` and `sync.serverUpdatedAt`) or tags differ, write history `REMOTE_OVERWRITE` first; then upsert with `dirty = false` and replace tags. No-op when identical.
  - `object Backoff { fun delayAfter(attempts: Int): Long }` → 1: 30_000, 2: 120_000, 3: 600_000, 4+: 3_600_000.
  - `class SyncEngine(db: HouseLedgerDatabase, cloud: CloudStore, entries: EntryRepository, clock: Clock, householdId: suspend () -> String)`:
    - `suspend fun push(force: Boolean = false): PushReport(pushed: Int, remoteWon: Int, failed: Int)`: for every dirty row of every collection whose failure row is absent or due (or `force`), call `cloud.push(...)` with `remoteWins = { ConflictRule.remoteWins(it.editedAt, it.editedBy, local.editedAt, local.editedBy) }`. `Written` → `markClean(id, local.editedAt, serverUpdatedAt)` and delete its failure row. `RemoteWon` → apply the remote through `applyRemote` (entries) or a DAO upsert with `dirty = false` (others) and delete the failure row. Exception → upsert `SyncFailureEntity(collection.path, id, message, attempts + 1, now, now + Backoff.delayAfter(attempts + 1))`; never rethrow for a single row.
    - `suspend fun retry(collection: CloudCollection, rowId: String)`: push that row now, ignoring backoff.
  - `enum class SyncStatus { SYNCED, PENDING, FAILED }` and `fun observeSyncStatus(db): Flow<SyncStatus>`: FAILED if any failure row, else PENDING if any dirty row, else SYNCED.
  - `AccountSession` gains `val engine: SyncEngine` and `val syncStatus: Flow<SyncStatus>`.
- [ ] **Step 1: Write the failing tests** (FakeCloudStore, fixed clock):
  - `pushWritesDirtyRowsAndCleansThem`: two dirty entries, a dirty wallet → 3 writes; all `dirty == false`; `serverUpdatedAt` set; tags present in the entry doc.
  - `editDuringPushStaysDirty` (Review Focus 1): make the fake's push advance the test clock and call `entries.update(...)` on the same row before returning `Written` → the row is still dirty with the new `editedAt`; a second `push()` writes the new version.
  - `pushRemoteWonKeepsLocalInHistory` (Review Focus 4): remote has a newer `editedAt` → local row replaced by remote, `dirty == false`, history has one `REMOTE_OVERWRITE` row holding the local version.
  - `failureIsRecordedWithBackoffAndRetried`: `failNext` → `sync_failures` row with `attempts = 1`, `nextAttemptAt = now + 30_000`; `push()` at now + 10 s skips it; at now + 31 s pushes it and deletes the failure row.
  - `failureNeverDroppedAfterManyAttempts`: fail 10 times → still one failure row, `attempts == 10`, row still dirty, `nextAttemptAt == lastAttemptAt + 3_600_000`.
  - `retryIgnoresBackoff`.
  - `statusFlow`: SYNCED → PENDING after an edit → FAILED after a failure → SYNCED after a successful retry.
  - `backoffTable` in commonTest.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*SyncPush*" --tests "*Backoff*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.** Read each dirty row, push it, then write the outcome; don't hold a database transaction open across a cloud call.
- [ ] **Step 4: Run `./gradlew :shared:desktopTest`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): sync push with conditional clean, recorded failures and backoff"`

---

### Task 7: Sync engine: pull, household doc and conflicts

**Files:**
- Modify: `sync/SyncEngine.kt`, `data/dao/SyncStateDao.kt`, `data/dao/MemberDao.kt`, `data/dao/HouseholdDao.kt`
- Test: `desktopTest/.../sync/SyncPullTest.kt`

**Interfaces:**
- Produces:
  - `suspend fun SyncEngine.pull(): PullReport(applied: Int, keptLocal: Int, unchanged: Int)`: per collection read cursor `sync.cursor.<path>` (default 0), `cloud.pullSince(hid, c, max(0, cursor − 300_000))`, then per doc: no local row → insert; local dirty and `!remoteWins` → keep local (`keptLocal`); otherwise apply (entries through `applyRemote`, others via upsert with `dirty = false`); content identical → `unchanged`, no write. Cursor = max(old cursor, max `updatedAtMs` seen). Also `readHousehold(hid)` → upsert `households` row and the `members` rows (insert-or-update; members missing from the cloud doc are deleted from the local `members` table, which is a local projection of the household doc).
  - `suspend fun SyncEngine.syncOnce(): SyncReport(push: PushReport, pull: PullReport)` = push, pull, then push again if the pull left new dirty rows or rows were edited during the run (at most 3 rounds). When a run ends with no exception from the cloud, write sync_state `sync.lastSuccessAt` = now.
- [ ] **Step 1: Write the failing tests:**
  - `pullInsertsNewDocsAndAdvancesCursor`.
  - `pullAppliesRemoteTombstone`: remote delete while offline → local `deletedAt` set, row shows in recently deleted, not dirty.
  - `remoteWinKeepsLocalInHistory` (Review Focus 4): local dirty edit with older `editedAt`, remote newer → remote applied, history `REMOTE_OVERWRITE` holds the local version, `dirty == false`.
  - `localNewerIsKeptAndPushedNext`: local dirty newer → kept, still dirty; `syncOnce()` pushes it.
  - `repeatedPullIsIdempotent` (Review Focus 3): pull twice with the overlap → second pull: `applied == 0`, no new history rows, no dirty rows, cursor unchanged.
  - `overlapCatchesLateTimestamp`: a doc whose `updatedAt` is 2 minutes before the cursor still arrives.
  - `householdDocUpdatesMembers`: remote household with a renamed member and a new member → local `members` table matches.
  - `offlineEditsThenReconnect` (spec §11): edits made while the fake throws on every call → status FAILED; fake back online → `syncOnce()` → all clean, status SYNCED.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*SyncPull*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `./gradlew :shared:desktopTest`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): sync pull with overlap window, tombstones, household members and conflict history"`

---

### Task 8: Household onboarding and the legacy import flow

**Files:**
- Create: `onboarding/HouseholdOnboarding.kt`, `onboarding/LegacyImportFlow.kt`
- Modify: `household/HouseholdBootstrap.kt` (add `adopt`), `legacy/LegacyImporter.kt` (`ImportReport` becomes `@Serializable`)
- Test: `desktopTest/.../onboarding/HouseholdOnboardingTest.kt`, `desktopTest/.../onboarding/LegacyImportFlowTest.kt`

**Interfaces:**
- Produces:
  - `suspend fun HouseholdBootstrap.adopt(h: RemoteHousehold)`: inserts the household and members rows only (no default wallets or categories; they arrive by pull).
  - `sealed interface OnboardingResult { data class Existing(val hid: String); data class Adopted(val hid: String); data class Created(val hid: String) }`
  - `class HouseholdOnboarding(db, cloud: CloudStore, bootstrap: HouseholdBootstrap, clock: Clock)` with `suspend fun resolve(user: SignedInUser): OnboardingResult`:
    1. a local household row exists → `Existing`;
    2. `readUserProfile(uid)?.householdId` names a household whose doc lists the user as a member → `adopt` it, set every `sync.cursor.*` to 0 → `Adopted` (the next `syncOnce` pulls everything);
    3. otherwise `bootstrap.ensure(user)`, then `createHousehold(RemoteHousehold(hid, name, uid, [owner member], now))`, then `writeUserProfile(UserProfile(uid, displayName, hid, now))` → `Created`. The default wallets and categories are dirty and push on the next sync.
  - `class LegacyImportFlow(cloud: CloudStore, importer: () -> LegacyImporter, db)` with `suspend fun runIfFirstTime(user: SignedInUser): ImportReport?` (null when `legacy.firstImportDone` is set or the legacy collection is empty) and `suspend fun reimport(user: SignedInUser): ImportReport`; both store the report JSON under sync_state key `legacy.lastReport` and expose `suspend fun lastReport(): ImportReport?`.
- [ ] **Step 1: Write the failing tests:**
  - `firstSignInCreatesHouseholdInCloud`: empty fake → `Created`; fake holds the household doc (owner member = user) and the profile with that `householdId`; local has 4 default wallets and the default categories, all dirty.
  - `reinstallAdoptsCloudHousehold` (Review Focus 2): fake has a profile + household + 4 wallets + categories + 3 entries; fresh local DB → `Adopted`; after `syncOnce()` local has exactly those wallets, categories and entries, and **no** extra default wallets or categories.
  - `existingLocalHouseholdIsKept`.
  - `profilePointingAtHouseholdUserIsNotIn`: profile names a household whose members don't include the user → falls through to `Created` (never adopts a household the user can't read).
  - `firstImportRunsOnceThenReimportUpdates`: legacy list of 3 → `runIfFirstTime` imports 3, second call returns null; change one legacy amount, `reimport` → `updated == 1`; `lastReport()` equals the last report.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*Onboarding*" --tests "*LegacyImportFlow*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `./gradlew :shared:desktopTest`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): create-or-adopt household onboarding and legacy import flow"`

---

### Task 9: Sign-out safety and "remove this account's data"

**Files:**
- Create: `session/BackupLog.kt`, `session/AccountDataRemover.kt`
- Test: `desktopTest/.../session/AccountDataRemoverTest.kt`, `desktopTest/.../session/SignOutTest.kt`

**Interfaces:**
- Produces:
  - `class BackupLog(db)` with `suspend fun recordOffPhoneExport(atMs: Long)` and `suspend fun lastOffPhoneExport(): Long?` (sync_state key `backup.lastOffPhoneAt`). Plan 3's backup export calls `recordOffPhoneExport`.
  - `sealed interface RemovalCheck { data class BlockedDirty(val dirtyRows: Int); data class NeedsRecentBackup(val lastBackupAt: Long?); data object Ready }`
  - `class AccountDataRemover(sessions: SessionManager, deleteDbFiles: (uid: String) -> Unit, clock: Clock)` with `suspend fun check(): RemovalCheck` (any dirty row → `BlockedDirty`; no off-phone export in the last 24 h → `NeedsRecentBackup`) and `suspend fun remove()` (re-checks; takes a `BEFORE_ACTION` point "before remove data"; signs out; deletes `houseledger-<uid>.db`, `-wal`, `-shm`). Restore points under `restore_points/<uid>/` are kept, so the "before" point survives.
- [ ] **Step 1: Write the failing tests:**
  - `signOutWithDirtyRowsKeepsThemAndPushesOnReturn` (Review Focus 5, spec §11): dirty entry, sign out, sign back in, `syncOnce()` → pushed.
  - `removalBlockedWhileDirty`, `removalNeedsBackupWithin24h` (backup 25 h old → `NeedsRecentBackup`; 23 h → `Ready`).
  - `removeKeepsBeforePointAndDeletesDbFilesOnly`: after `remove()` the db files are gone, the restore-points dir contains a healthy point labelled "before remove data", `current.value == null`.
  - `removeRechecks`: `check()` was Ready, then an edit makes a row dirty → `remove()` throws `IllegalStateException` and deletes nothing.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*AccountDataRemover*" --tests "*SignOut*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `./gradlew :shared:desktopTest`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(shared): guarded account data removal; sign-out keeps dirty rows"`

---

### Task 10: Firestore security rules with emulator tests

**Files:**
- Create: `firebase/firebase.json`, `firebase/.firebaserc` (`expensetrackercloud-10376`), `firebase/firestore.rules`, `firebase/firestore.indexes.json`, `firebase/package.json`, `firebase/test/rules.test.mjs`
- Commit: `firebase/legacy-rules-console-2026-12.txt` (owner-supplied in checkpoint A)

**Interfaces:**
- Produces: rules the app and Plan 4's invite flow rely on:
  - `users/{uid}/transactions/{id}`: exactly the access in the owner's console copy (the old app keeps working; spec §12). The new app only reads it.
  - `users/{uid}`: read/write only by `uid`.
  - `households/{hid}`: create when `ownerUid == auth.uid` and `members` has exactly the key `auth.uid` with role `OWNER`; read by members; update by members, except that changing `members` other than adding yourself needs the owner; **join** = an update whose only `members` change adds `auth.uid` with role `MEMBER`, carrying `joinCode` INSIDE the joiner's own member entry (`members.<uid>.joinCode`, never a top-level household field: the rules forbid top-level `joinCode`) such that `invites/{joinCode}` exists with `hid == hid` and `expiresAt > request.time` (ruling R10).
  - `households/{hid}/{collection}/{id}`: read/write only by members; writes must set `editedBy` to a uid that is a key of the household's `members` map (a restore can keep another member's last edit), `updatedAt == request.time` and `schema is int`; no deletes (soft deletes only).
  - `invites/{code}`: create by a member of `hid` with `createdBy == auth.uid` and `expiresAt <= request.time + 48h`; `get` by any signed-in user; no `list`; delete by its creator.
- [ ] **Step 1: Write the failing tests** (`node:test` + `@firebase/rules-unit-testing`, `initializeTestEnvironment` with `firestore.rules`):
  - `legacyOwnerCanReadAndWriteOwnTransactions`, `legacyOtherUserDenied`.
  - `ownerCreatesHousehold`, `createWithOtherOwnerDenied`, `createWithExtraMemberDenied`.
  - `memberReadsAndWritesEntries`, `nonMemberDenied` (read and write).
  - `writeWithNonMemberEditedByDenied`, `writeWithOtherMemberEditedByAllowed`, `writeWithClientUpdatedAtDenied`, `hardDeleteDenied`.
  - `joinWithValidInviteAllowed`, `joinWithExpiredInviteDenied`, `joinAddingSomeoneElseDenied`, `joinAsOwnerRoleDenied`.
  - `inviteListDenied`, `inviteCreateByNonMemberDenied`.
- [ ] **Step 2: Run `cd firebase && npm install && npm test`** (`npm test` = `firebase emulators:exec --only firestore "node --test test/"`). Expected: FAIL.
- [ ] **Step 3: Write `firestore.rules`.**
- [ ] **Step 4: Run `npm test`.** Expected: all PASS.
- [ ] **Step 5: Commit** (never `firebase deploy` from here; the owner deploys in Task 14). `git commit -m "feat(firebase): household security rules with emulator tests; keep legacy access"`

---

### Task 11: `FirestoreCloudStore` on the Firebase SDK

**Files:**
- Create: `androidApp/.../cloud/FirestoreCloudStore.kt`, `androidApp/.../cloud/FirestoreJson.kt`
- Test: `androidApp/src/androidTest/.../cloud/FirestoreCloudStoreTest.kt`

**Interfaces:**
- Consumes: Task 5 `CloudStore` and its data classes.
- Produces: `class FirestoreCloudStore(private val firestore: FirebaseFirestore) : CloudStore`. `FirestoreJson.toMap(JsonObject): Map<String, Any?>` (numbers as `Long`, arrays as lists) and `fromSnapshot(DocumentSnapshot): RemoteDoc` (`updatedAt` Timestamp → ms, removed from `fields`; `serverTimestamps` behaviour `ESTIMATE` for listener snapshots). `push` runs `firestore.runTransaction`; `pullSince` is `whereGreaterThan("updatedAt", Timestamp(sinceMs))` ordered by `updatedAt`; `changes` merges snapshot listeners on the six collections and the household doc and is cancelled with the flow; `countLive` uses `whereEqualTo("deletedAt", null).count()`; `readLegacyTransactions` reads `users/{uid}/transactions` with no filter and maps fields per Plan 1's `LegacyTransaction` (missing numbers → 0, missing `deleted` → false).
- [ ] **Step 1: Write the failing instrumented tests** (emulator host `10.0.2.2`, Firestore 8080, Auth 9099, rules from Task 10 loaded; each test signs up a fresh email user on the Auth emulator and creates its own household):
  - `pushWritesAndStampsServerTime`, `pushReturnsRemoteWonWithoutWriting`, `pullSinceReturnsTombstonesInOrder`, `changesEmitsOnRemoteWrite`, `countLiveIgnoresTombstones`, `legacyReadMapsFields` (seed `users/{uid}/transactions` through the emulator with the owner's own auth, including a `deleted: true` doc).
- [ ] **Step 2: Run** `cd firebase && npx firebase emulators:start --only firestore,auth` in one terminal, then `./gradlew :androidApp:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.aditya.houseledger.android.cloud.FirestoreCloudStoreTest`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the tests.** Expected: PASS. Stop the emulator.
- [ ] **Step 5: Commit.** `git commit -m "feat(android): Firestore CloudStore with emulator tests"`

---

### Task 12: Google sign-in and session start

**Files:**
- Create: `androidApp/.../auth/GoogleAuthGateway.kt`, `shared/.../session/AuthGateway.kt`, `shared/.../session/SessionStarter.kt` (commonMain)
- Modify: `androidApp/.../HouseLedgerApp.kt`, `androidApp/.../di/AppModule.kt`
- Test: `desktopTest/.../session/SessionStartTest.kt` (with a fake `AuthGateway`)

**Interfaces:**
- Produces:
  - `interface AuthGateway { val user: StateFlow<SignedInUser?>; suspend fun signOut() }` in commonMain.
  - `class GoogleAuthGateway(context, auth: FirebaseAuth, credentials: CredentialManager) : AuthGateway` with `suspend fun signIn(activity: Activity): Result<SignedInUser>`: `GetGoogleIdOption(serverClientId = R.string.default_web_client_id, filterByAuthorizedAccounts = false)`, then `GoogleIdTokenCredential` → `FirebaseAuth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null))`. `signOut()` = `auth.signOut()` + `credentials.clearCredentialState(...)`.
  - `class SessionStarter(auth: AuthGateway, sessions: SessionManager, onboarding: (AccountSession) -> HouseholdOnboarding, importFlow: (AccountSession) -> LegacyImportFlow)` with `fun start(scope)`: on each new signed-in user → `sessions.signIn(user)` → `onboarding.resolve(user)` → `session.engine.syncOnce()` → `importFlow.runIfFirstTime(user)` → `syncOnce()` again; on `null` → `sessions.signOut()`. Errors are kept in `val lastError: StateFlow<String?>` and never sign the user out.
  - `HouseLedgerApp` replaces the Task 4 `"local"` user with `SessionStarter.start(appScope)`.
- [ ] **Step 1: Write the failing test** `SessionStartTest`:
  - `signInOpensSessionOnboardsSyncsAndImportsOnce`: fake auth emits user A → session for A open, household `Created`, legacy imported once; emit A again (process restart) → no second import.
  - `signOutClosesSessionKeepsFile`.
  - `onboardingFailureKeepsUserSignedInAndRecordsError`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*SessionStart*"`.** Expected: FAIL.
- [ ] **Step 3: Implement** `SessionStarter`, `AuthGateway`, `GoogleAuthGateway`, the Koin wiring and app start.
- [ ] **Step 4: Run `./gradlew :shared:desktopTest :androidApp:assembleDebug`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(android): Credential Manager Google sign-in drives the account session"`

---

### Task 13: Sync triggers

**Files:**
- Create: `androidApp/.../work/SyncWorker.kt`, `androidApp/.../work/SyncScheduler.kt`, `androidApp/.../sync/ForegroundSync.kt`
- Modify: `androidApp/.../HouseLedgerApp.kt`, `androidApp/.../di/AppModule.kt`
- Test: `androidApp/src/androidTest/.../work/SyncWorkerTest.kt`

**Interfaces:**
- Produces:
  - `SyncWorker : CoroutineWorker` → `session.engine.syncOnce()`; no session → `success()`; failure rows left → `scheduleRetryAt(syncFailureDao.earliestNextAttempt())`, then `success()` (the engine's backoff owns retries).
  - `class SyncScheduler(workManager)` with `fun requestSoon()` (unique one-time `"sync-now"`, expedited with `OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST`, network required, `ExistingWorkPolicy.KEEP`), `fun schedulePeriodic()` (unique periodic `"sync-periodic"`, 15 min, network required, `KEEP`) and `fun scheduleRetryAt(epochMs: Long)` (unique one-time `"sync-retry"`, initial delay = `epochMs − now` floored at 0, `REPLACE`).
  - `ForegroundSync(sessions, scheduler)`: while `ProcessLifecycleOwner` is STARTED and a session is open, collect `cloud.changes(hid)` debounced 1 s → `syncOnce()`; and collect the session's total dirty count → `requestSoon()` whenever it rises. On app start: `schedulePeriodic()` and one `syncOnce()`.
- [ ] **Step 1: Write the failing instrumented test** with a Koin test module providing a session backed by `FakeCloudStore`:
  - `workerSyncsDirtyRows`: dirty entry → run `SyncWorker` via `TestListenableWorkerBuilder` → `Result.success()`, entry clean.
  - `workerWithoutSessionSucceedsAndDoesNothing`.
  - `failureSchedulesRetryWork`: fake fails the push → `WorkManagerTestInitHelper` shows `"sync-retry"` enqueued with ~30 s delay.
- [ ] **Step 2: Run `./gradlew :androidApp:connectedDebugAndroidTest`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `./gradlew :androidApp:connectedDebugAndroidTest`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(android): sync on change, every 15 minutes, on retry time and while in the foreground"`

---

### Task 14: Debug screen and the end-to-end run

**Files:**
- Create: `androidApp/.../debug/DebugScreen.kt`
- Modify: `androidApp/.../MainActivity.kt`

**Interfaces:**
- Consumes: everything above.
- Produces: the only screen of this plan. Shows: signed-in account (or a "Sign in with Google" button), household name and id, sync status dot (green/amber/red), phone vs cloud live-entry counts (`countLive`), last sync time (sync_state `sync.lastSuccessAt`, written by `syncOnce`), the failures list with a Retry button each, buttons "Sync now", "Import from old app" / "Re-import", the last import report (counts, clashes, unmatched payment texts with a wallet picker that calls `remapPaymentText`), "Sign out", and `SessionStarter.lastError`. Plain Material 3; Plan 3 replaces it.

- [ ] **Step 1: Build it** and run `./gradlew :androidApp:assembleDebug`. Expected: BUILD SUCCESSFUL.
- [ ] **Step 2: Emulator run with a test Google account** (not the owner's real account): sign in → household created in the cloud (check in the console) → add a test entry from a temporary debug button → it appears in Firestore with `schema = 1`, `editedBy = uid`, server `updatedAt` → delete it in the console's data (set `deletedAt`) → it disappears on the phone after Sync now. Sign out → sign in → nothing lost.
- [ ] **Step 3: Owner deploys the rules:** `cd firebase && npx firebase deploy --only firestore:rules` (owner runs it; it changes the live project). Then check the old app still syncs.
- [ ] **Step 4: Owner checkpoint C, on the owner's phone with the real account, using the RELEASE build (ruling R16).** The debug build shares the applicationId but has Crashlytics off, and `connectedDebugAndroidTest` uninstalls it after a run (wiping the account's database and restore points), so it never goes on the phone that holds real data.
  - Build and install: `./gradlew :androidApp:assembleRelease`, then `adb install androidApp/build/outputs/apk/release/androidApp-release.apk`.
  - From then on a debug install on that phone fails with a signature mismatch. That is by design: never uninstall the app to "fix" it (uninstalling deletes the real data). Debug builds and `connectedDebugAndroidTest` go to the emulator.
  - Owner order (the first legacy import runs automatically at sign-in, so the old app must have flushed everything before the new app signs in):
    1. Deploy the rules (Step 3).
    2. Open the old app → Database Center → Sync Now, so its queue (unsynced since July) flushes to `users/{uid}/transactions`.
    3. Compare the legacy Firestore count (console, or the dump tool's count) with the old app's own entry count; they must match before going on.
    4. Run the legacy dump (Checkpoint B) and keep the JSON off the phone and off the laptop.
    5. Test-account run of the release build (sign in with the test Google account: household created, a test entry syncs, sign out).
    6. Real-account sign-in on the release build; let it import. Compare the phone count and the cloud count, and the import report's counts with the old app's entry count. Record the numbers in the PR description.
- [ ] **Step 5: Final checks.** `./gradlew :shared:desktopTest :androidApp:assembleDebug :androidApp:connectedDebugAndroidTest` (connected tests on the emulator only, never on the owner's phone), `cd firebase && npm test`, `git grep -n fallbackToDestructive -- shared androidApp` (empty), `git status --short app/` (only the owner's `app/release` changes).
- [ ] **Step 6: Commit.** `git commit -m "feat(android): debug screen for sign-in, import and sync"`
