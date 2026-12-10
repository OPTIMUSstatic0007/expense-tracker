# HouseLedger Plan 3: Screens Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every release-1 screen the cutover needs, in Compose Multiplatform inside `:shared`: themes A (light) and B (dark), navigation, Home, the add sheet, entry detail and history, Recently deleted, search and filters, Insights, Data health, "Switching from the old app" with Compare, backup export and restore, the weekly automatic export with its reminder, and settings. It ends with the first build the owner installs for the cutover.

**Architecture:**
- Screens and their state holders live in `:shared` `commonMain` under `ui/` (spec §4.1). Each screen has a state holder (`…ViewModel` from the multiplatform lifecycle library) that turns repository flows into one immutable `…UiState`; composables only render state and send events.
- Anything the screens compute (day grouping, insights, the number pad, the data-health verdict, wallet adjustments) is a pure function in `commonMain` with unit tests. **Every total a screen shows comes from SQL over the full table** (spec anti-goal); state holders never sum loaded rows.
- Screen tests run on the laptop with Compose Multiplatform's `runComposeUiTest` in `desktopTest`, against a real in-memory database built by the Plan 1 test helpers.
- Platform needs (file picker, haptics, Keystore secrets, reduced-motion flag, dynamic colour, Google sign-in launch) are interfaces in `commonMain` (`platform/`), implemented in `:androidApp` and faked in tests.
- Plan 2's debug screen is removed at the end; its functions move into Data health.

**Tech Stack:** as Plans 1–2, plus Compose Multiplatform (JetBrains, newest stable that supports Kotlin 2.2.10) with `compose.material3`, `compose.foundation`, `compose.components.resources`, `compose.uiTest` (desktop tests); `org.jetbrains.androidx.navigation:navigation-compose`; `org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose`; `koin-compose` + `koin-compose-viewmodel`; AndroidX `datastore-preferences` (Android). Inter (OFL) bundled as a compose resource. If a version won't resolve with Kotlin 2.2.10, use the newest that does and say so in the commit message.

**Spec:** `docs/superpowers/specs/2026-12-10-houseledger-native-rewrite-design.md` §5.1, §5.2, §5.4, §7.4, §8, §9.2 (summary and remapping), §9.3, §10. Mockups: `docs/superpowers/specs/mockups/` (`visual-style.html` blocks **A** and **B** are the two themes; `add-entry.html`; `screens-overview.html`). Plans 1–2 built the data layer, sync and sign-in this plan uses.

> **Written before Plan 2 was built.** Before executing, compare each task's Interfaces block with the code Plan 2 actually produced (names in `session/`, `sync/`, `onboarding/`) and fix the plan text where they differ.

### Where this plan sits

| Plan | Ends with |
|---|---|
| 1 Data core (done) | Data rules tested on the laptop |
| 2 Identity and sync | Sign-in, legacy import and sync from a debug screen |
| **3 Screens (this)** | First installable build for the cutover |
| 4 Add-ons | Release 2.0.0 |

## Global Constraints

- Everything in Plans 1–2's Global Constraints still holds (package root, SDK levels, paise, no destructive migration, no hard deletes, history before entry overwrites, never touch `app/`/`backend/`, never stage `app/release/`, branch, never push, commit trailer, `git grep -n fallbackToDestructive -- shared androidApp` empty).
- **No total, balance or running figure is computed from loaded rows.** Day totals, month totals, filter totals and balances come from SQL over the full table.
- Money shows with `formatInr` (en-IN grouping, `₹1,23,456.50`). Amount input builds paise from digits; no `Double` anywhere in the UI.
- Nothing needs the internet except sign-in and sync: fonts and charts are bundled; charts are drawn with Compose `Canvas` (no chart library).
- Themes: light = style A, dark = style B, following the system with a manual switch (System / Light / Dark). Dynamic colour (Android 12+) may tint only the light theme's accent; dark keeps its green identity.
- Navigation: bottom bar Home · Insights · **+** · Budgets · More. In this plan Budgets shows its empty state ("No budgets yet"); Plan 4 fills it.
- Add sheet order (top to bottom): "type it" line (hidden until Plan 4 binds a parser), Expense/Income/Transfer switch, amount with its own number pad, category chips (most used first, "+ more"), wallet chips, **always-visible Note field**, date/payee/#tag chips, Save button showing the amount. Only amount and category are required (wallet defaults to the last used); transfer needs a different destination wallet.
- Errors show inline next to the field. Swipe down cancels, with a confirm when anything was entered.
- Undo delete: 5-second snackbar; Recently deleted keeps 30 days.
- Motion respects the system "remove animations" setting: with it on, every animation is instant.
- Accessibility: every control has a TalkBack label, touch targets ≥ 48 dp, text contrast ≥ 4.5:1 (large text ≥ 3:1) in both themes.
- Copy is plain and specific. No "Oops", no exclamation marks in errors.

## Review Focus

1. **A day whose entries straddle a page boundary of the Home list** must show the same day total as SQL over the whole table, and a filter's total must cover every match, not the loaded ones. Pinned in Task 3 (`dayTotalComesFromSqlAcrossPages`) and Task 8 (`filterTotalCoversAllMatches`).
2. **Many entries with the same `occurredAt`** (imports put many at the same second) must page with no duplicates and no gaps. Pinned in Task 3 (`keysetPagingHasNoDuplicatesOrGaps`).
3. **Typing an amount:** extra dots, more than two decimals, leading zeros, backspace through the dot, a 13-digit number. The amount must stay exact paise and never jump. Pinned in Task 5 (`numberPadEdgeCases`).
4. **Insights with an empty or zero previous month, the first day of a month, or a month with only transfers and adjustments** must not divide by zero or show "∞%"; transfers and adjustments never count as spending. Pinned in Task 9 (`insightsEdgeCases`).
5. **A restore that fails** (wrong password, damaged file, a file from a newer app, a different household) must say which, and must leave the database exactly as it was. Pinned in Task 11 (`failedRestoreChangesNothing`).

---

## File Structure

```
gradle/libs.versions.toml, shared/build.gradle.kts, androidApp/build.gradle.kts   (modify)
shared/src/commonMain/composeResources/font/Inter-*.ttf
shared/src/commonMain/kotlin/com/aditya/houseledger/
  platform/FileGateway.kt  Haptics.kt  SecretStore.kt  DeviceSettings.kt  PlatformUi.kt
  ui/theme/Tokens.kt  Theme.kt  Motion.kt
  ui/components/        MoneyText, AnimatedBalance, Chips, SyncDot, MemberAvatar, EmptyState, ConfirmDialog, UndoSnackbar
  ui/nav/AppNav.kt  Routes.kt  BottomBar.kt  RootScreen.kt
  ui/signin/SignInScreen.kt  OnboardingScreen.kt  RecoveryScreen.kt
  ui/home/HomeViewModel.kt  HomeScreen.kt  DayGrouping.kt
  ui/add/AmountInput.kt  AddEntryState.kt  AddEntryViewModel.kt  AddEntrySheet.kt
  ui/detail/EntryDetailViewModel.kt  EntryDetailScreen.kt  RecentlyDeletedScreen.kt
  ui/search/SearchViewModel.kt  SearchScreen.kt
  ui/insights/InsightsCalculator.kt  InsightsViewModel.kt  InsightsScreen.kt  Charts.kt
  ui/health/DataHealthVerdict.kt  DataHealthViewModel.kt  DataHealthScreen.kt  ImportReportScreen.kt  ConflictHistoryScreen.kt
  ui/switching/SwitchingScreen.kt  CompareViewModel.kt  WalletAdjuster.kt
  ui/backup/BackupExportViewModel.kt  BackupExportScreen.kt  RestoreViewModel.kt  RestoreScreen.kt  BackupReminder.kt
  ui/settings/SettingsScreen.kt  MoreScreen.kt  BudgetsPlaceholder.kt
  (modify) data/dao/LedgerDao.kt, ledger/LedgerRepository.kt, entries/EntryRepository.kt, backup/restore/RestoreEngine.kt
shared/src/jvmSharedMain/.../backup/file/BackupCodec.kt   (modify: recovery key validation on encode)
shared/src/desktopTest/...      ui tests (runComposeUiTest), view-model tests, FakeFileGateway, FakeSecretStore
androidApp/src/main/kotlin/com/aditya/houseledger/android/
  platform/AndroidFileGateway.kt  AndroidHaptics.kt  KeystoreSecretStore.kt  DataStoreDeviceSettings.kt  AndroidPlatformUi.kt
  work/WeeklyExportWorker.kt
  (modify) MainActivity.kt (hosts RootScreen), di/AppModule.kt, HouseLedgerApp.kt
  (delete) debug/DebugScreen.kt   (Task 13)
```

---

### Task 1: Compose Multiplatform foundation and themes

**Files:**
- Modify: `gradle/libs.versions.toml`, `shared/build.gradle.kts`, `androidApp/build.gradle.kts`
- Create: `ui/theme/Tokens.kt`, `ui/theme/Theme.kt`, `ui/theme/Motion.kt`, `platform/DeviceSettings.kt`, `platform/PlatformUi.kt`, `composeResources/font/Inter-*.ttf`, `androidApp/.../platform/DataStoreDeviceSettings.kt`, `androidApp/.../platform/AndroidPlatformUi.kt`
- Test: `commonTest/.../ui/theme/ContrastTest.kt`, `desktopTest/.../ui/theme/ThemeTest.kt`

**Interfaces:**
- Produces:
  - `enum class ThemeMode { SYSTEM, LIGHT, DARK }`; `interface DeviceSettings { val themeMode: Flow<ThemeMode>; suspend fun setThemeMode(m: ThemeMode) }` (device-level, not per account; Android: DataStore key `theme.mode`).
  - `interface PlatformUi { val reducedMotion: Boolean; fun dynamicLightAccent(): Color? }` (Android: `Settings.Global.ANIMATOR_DURATION_SCALE == 0f`; dynamic accent only on API 31+).
  - `object Tokens { val Light: HlColors; val Dark: HlColors }` with `data class HlColors(background, surface, card, textPrimary, textSecondary, accent, income, expense, budgetTrack, budgetFill, syncOk, syncPending, syncFailed, balanceGradientStart, balanceGradientEnd)`. Values are taken from `visual-style.html`: style **A** for `Light` (warm white surfaces, soft tinted cards, blue-violet gradient balance card), style **B** for `Dark` (pure black `#000000` background, glowing green money `#22c55e`/`#7ef0b0`, glowing budget bar).
  - `@Composable fun HouseLedgerTheme(mode: ThemeMode, platform: PlatformUi, content: @Composable () -> Unit)` providing `LocalHlColors`, Material 3 colour scheme, Inter typography and `LocalMotion`.
  - `class Motion(val reduced: Boolean) { fun <T> spec(normal: AnimationSpec<T>): AnimationSpec<T> }` (reduced → `snap()`).
- [ ] **Step 1: Write the failing tests:**
  - `ContrastTest.textMeetsAa`: for both palettes, `contrast(textPrimary, background) >= 4.5`, `contrast(textSecondary, card) >= 4.5`, `contrast(income, card) >= 3.0` (large money text), `contrast(expense, card) >= 3.0` (WCAG relative-luminance formula in the test).
  - `ThemeTest.followsSystemAndManual`: `runComposeUiTest` with `ThemeMode.DARK` → `LocalHlColors.current == Tokens.Dark`; `LIGHT` → `Light`; `SYSTEM` with system dark → `Dark`.
  - `ThemeTest.reducedMotionSnaps`: `Motion(reduced = true).spec(tween<Float>(300))` is a `SnapSpec`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*Contrast*" --tests "*ThemeTest*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.** Adjust a token that fails contrast rather than the threshold.
- [ ] **Step 4: Run `./gradlew :shared:desktopTest :androidApp:assembleDebug`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): Compose Multiplatform setup, theme A/B tokens, reduced motion"`

---

### Task 2: App shell, sign-in gate and navigation

**Files:**
- Create: `ui/nav/Routes.kt`, `ui/nav/AppNav.kt`, `ui/nav/BottomBar.kt`, `ui/nav/RootScreen.kt`, `ui/signin/SignInScreen.kt`, `ui/signin/OnboardingScreen.kt`, `ui/signin/RecoveryScreen.kt`, `ui/settings/MoreScreen.kt`, `ui/settings/BudgetsPlaceholder.kt`, `ui/components/EmptyState.kt`
- Modify: `androidApp/.../MainActivity.kt`, `androidApp/.../di/AppModule.kt`
- Test: `desktopTest/.../ui/nav/RootScreenTest.kt`

**Interfaces:**
- Consumes: Plan 2 `AuthGateway`, `SessionManager`, `SessionStarter` (`lastError`), `OnboardingResult`.
- Produces:
  - `@Serializable sealed interface Route` with `Home`, `Insights`, `Budgets`, `More`, `AddEntry(val editId: String? = null)`, `EntryDetail(val id: String)`, `RecentlyDeleted`, `Search`, `DataHealth`, `ImportReport`, `ConflictHistory`, `Switching`, `BackupExport`, `Restore(val source: String)`, `Settings`.
  - `@Composable fun RootScreen(...)`: signed out → `SignInScreen` (button calls a `signIn: () -> Unit` lambda the Android host supplies); signed in but onboarding not finished → `OnboardingScreen` (steps "Setting up your household", "Importing from the old app", with `lastError` and a Retry); database failed to open → `RecoveryScreen` (lists restore points of `restore_points/<uid>/`, "Export restore point", "Try again"; never offers to start empty, spec §7.1); otherwise `AppNav`.
  - Bottom bar with five items; the centre **+** opens `AddEntry` as a bottom sheet over the current tab. More lists: Data health, Backup, Switching from the old app, Settings.
- [ ] **Step 1: Write the failing tests:**
  - `signedOutShowsSignIn`, `onboardingShowsProgressThenHome`, `onboardingErrorShowsRetry`.
  - `bottomBarNavigates`: click Insights → Insights title visible; click + → add sheet visible; back → previous tab.
  - `recoveryScreenNeverOffersEmptyStart`: no node with text containing "Start fresh" or "empty".
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*RootScreen*"`.** Expected: FAIL.
- [ ] **Step 3: Implement** and host `RootScreen` from `MainActivity` (it supplies `signIn = { scope.launch { googleAuthGateway.signIn(this@MainActivity) } }`).
- [ ] **Step 4: Run `./gradlew :shared:desktopTest :androidApp:assembleDebug`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): sign-in gate, onboarding, recovery screen and bottom navigation"`

---

### Task 3: Home data: balances, keyset paging and SQL day totals

**Files:**
- Modify: `data/dao/LedgerDao.kt`, `ledger/LedgerRepository.kt`
- Create: `ui/home/DayGrouping.kt`, `ui/home/HomeViewModel.kt`, `ui/backup/BackupReminder.kt`
- Test: `desktopTest/.../ui/home/HomeViewModelTest.kt`, `commonTest/.../ui/home/DayGroupingTest.kt`, `commonTest/.../ui/backup/BackupReminderTest.kt`

**Interfaces:**
- Produces:
  - `LedgerDao`: `entriesPage(beforeAt: Long, beforeId: String, limit: Int): List<EntryEntity>` (alive rows with `(occurredAt, id) < (beforeAt, beforeId)` ordered `occurredAt DESC, id DESC`), `dayTotals(dates: List<String>): List<DayTotal>` (`DayTotal(date, spentPaise, addedPaise)`; EXPENSE → spent, INCOME → added, TRANSFER and ADJUSTMENT excluded), `observeChanges(): Flow<Int>` (a cheap query over `entries` so Room invalidates on writes).
  - `LedgerRepository.walletBalances(): List<WalletBalance(walletId, name, kind, balancePaise)>` (live, non-archived wallets, SQL per Plan 1's balance rule).
  - `data class DaySection(val date: String, val label: String, val entries: List<EntryEntity>, val total: DayTotal)`; `fun groupByDay(entries: List<EntryEntity>, totals: Map<String, DayTotal>, today: String): List<DaySection>` (labels "Today", "Yesterday", else `"Mon, 8 Dec"`; a day with no SQL total uses zeros, never a sum of its rows).
  - `fun backupReminderDue(lastOffPhoneAt: Long?, now: Long): Boolean` (true when null or older than 7 days).
  - `class HomeViewModel(session: AccountSession, ...)` with `state: StateFlow<HomeUiState>` (`greetingName`, `members`, `syncStatus`, `balancePaise`, `monthSpentPaise`, `monthAddedPaise`, `wallets`, `topBudget: BudgetProgress?` (null in this plan), `sections`, `canLoadMore`, `showBackupReminder`) and `fun loadMore()`. Page size 60.
- [ ] **Step 1: Write the failing tests:**
  - `dayTotalComesFromSqlAcrossPages` (Review Focus 1): 130 entries, day D has 10 entries split across pages 1 and 2 → after the first page only, D's section total equals the SQL `dayTotals` value, not the sum of its loaded rows.
  - `keysetPagingHasNoDuplicatesOrGaps` (Review Focus 2): 200 entries, 50 sharing one `occurredAt` → paging until done yields exactly 200 distinct ids in order.
  - `balanceAndMonthFiguresFromSql`, `transfersAndAdjustmentsNotSpending`.
  - `labels`: today, yesterday, older.
  - `reminderAfterSevenDays`: 6 days 23 h → false; 7 days 1 min → true; null → true.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*HomeViewModel*" --tests "*DayGrouping*" --tests "*BackupReminder*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): home state with SQL day totals and keyset paging"`

---

### Task 4: Home screen

**Files:**
- Create: `ui/home/HomeScreen.kt`, `ui/components/MoneyText.kt`, `ui/components/AnimatedBalance.kt`, `ui/components/SyncDot.kt`, `ui/components/MemberAvatar.kt`, `ui/components/UndoSnackbar.kt`, `ui/components/Chips.kt`
- Test: `desktopTest/.../ui/home/HomeScreenTest.kt`

**Interfaces:**
- Consumes: Task 3 `HomeUiState`, Plan 1 `EntryRepository.softDelete`/`undoDelete`.
- Produces: Home as in spec §10: greeting and household avatars with the live sync dot (green/amber/red; tapping it opens Data health); balance card that counts up/down when the balance changes (`AnimatedBalance`, instant under reduced motion); wallet chips with balances; budget bar slot (hidden while `topBudget == null`); backup reminder banner ("Your last off-phone backup was N days ago" + "Back up now"); day-grouped list with sticky headers and day totals; swipe left deletes with a 5-second undo snackbar, swipe right opens edit, tap opens detail; list items slide in on first load; empty states "Add your first entry" (no entries at all) and "Nothing in <Month>" (filtered month).
- [ ] **Step 1: Write the failing tests:**
  - `showsFormattedBalanceAndDayTotals`: seeded fixture → `₹44,583` balance text node; a header with its SQL day total.
  - `swipeLeftDeletesWithUndo`: swipe a row → row gone, snackbar "Entry deleted" with "Undo"; click Undo → row back, history has DELETE then UNDELETE.
  - `syncDotLabels`: semantics content description "Synced" / "Changes waiting to upload" / "Sync failed, open Data health".
  - `emptyHouseholdState`.
  - `reminderBannerShownWhenDue`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*HomeScreen*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): home screen with live balance, day list, swipe actions and undo"`

---

### Task 5: Add sheet state: number pad, defaults and validation

**Files:**
- Create: `ui/add/AmountInput.kt`, `ui/add/AddEntryState.kt`, `ui/add/AddEntryViewModel.kt`
- Modify: `data/dao/LedgerDao.kt` (category usage), `data/dao/SyncStateDao.kt` usage for last wallet
- Test: `commonTest/.../ui/add/AmountInputTest.kt`, `commonTest/.../ui/add/AddEntryStateTest.kt`, `desktopTest/.../ui/add/AddEntryViewModelTest.kt`

**Interfaces:**
- Produces:
  - `data class AmountInput(val text: String = "")` with `fun press(key: PadKey): AmountInput` (`PadKey.Digit(0..9)`, `Dot`, `Backspace`), `val paise: Long`, `val display: String` (en-IN grouped while typing). Rules: at most one dot; at most 2 decimals (extra digits ignored); leading zeros collapse ("007" → "7"); at most 11 digits before the dot (₹99,99,99,99,999); empty → 0.
  - `LedgerDao.categoryUsage(sinceDate: String): List<CategoryUse(categoryId, uses)>` (alive entries in the last 90 days).
  - `data class AddEntryState(kind, amount: AmountInput, categoryId, walletId, toWalletId, note, occurredAt, payee, tagNames: List<String>, errors: Map<Field, String>, editingId: String?)` with pure reducers and `fun validate(): Map<Field, String>`: `AMOUNT` "Enter an amount", `CATEGORY` "Pick a category" (expense/income), `TO_WALLET` "Pick a different wallet" (transfer). `val saveLabel: String` = `"Save ₹845"` (or `"Save"` at 0).
  - `class AddEntryViewModel(session, editId: String?)`: categories ordered by `categoryUsage` then `sortOrder` (archived hidden; filtered by kind: expense shows EXPENSE+BOTH, income shows INCOME+BOTH); wallet defaults to sync_state `ui.lastWalletId` (else the first wallet); `suspend fun save(): Boolean` → `EntryRepository.add` or `update` (tags by name: existing tag reused case-insensitively, else created), stores `ui.lastWalletId`; `val isDirty` for the cancel confirm.
- [ ] **Step 1: Write the failing tests:**
  - `numberPadEdgeCases` (Review Focus 3): `"1" "." "." "5"` → `"1.5"`/150; `"1.239"` → `"1.23"`/123; `"0" "0" "7"` → `"7"`; `"12.5" ⌫ ⌫` → `"12"`; 13 digits → stops at 11; `"."` first → `"0."`/0.
  - `validation`: expense without category → CATEGORY error; transfer to same wallet → TO_WALLET; amount 0 → AMOUNT.
  - `saveLabelShowsAmount`.
  - `categoriesMostUsedFirstAndFilteredByKind`, `walletDefaultsToLastUsed`, `editLoadsAndUpdatesWithHistory`, `tagsByNameReuseExisting`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*AmountInput*" --tests "*AddEntryState*" --tests "*AddEntryViewModel*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): add-entry state with exact number pad, defaults and inline validation"`

---

### Task 6: Add sheet UI

**Files:**
- Create: `ui/add/AddEntrySheet.kt`, `platform/Haptics.kt`, `androidApp/.../platform/AndroidHaptics.kt`
- Test: `desktopTest/.../ui/add/AddEntrySheetTest.kt`

**Interfaces:**
- Consumes: Task 5.
- Produces: the sheet in the Global Constraints order, springing up (snap under reduced motion); chips pop on select; light haptic on pad keys, save and delete (`interface Haptics { fun tick(); fun confirm() }`); swipe down or back with `isDirty` → "Discard this entry?" (Discard / Keep editing); the "type it" line slot renders only when a `QuickAddBinding` is provided (Plan 4).
- [ ] **Step 1: Write the failing tests:**
  - `typeAmountPickCategorySave`: tap 8,4,5 → Save shows "Save ₹845"; pick Groceries; Save → entry exists with 84500 in the last-used wallet; sheet closed.
  - `missingCategoryShowsInlineError`: Save without category → text "Pick a category" next to the chips, nothing saved.
  - `noteFieldAlwaysVisible`: the Note field is displayed without expanding anything.
  - `dismissWithChangesAsksToConfirm`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*AddEntrySheet*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): add-entry bottom sheet with number pad, chips and inline errors"`

---

### Task 7: Entry detail, history and Recently deleted

**Files:**
- Create: `ui/detail/EntryDetailViewModel.kt`, `ui/detail/EntryDetailScreen.kt`, `ui/detail/RecentlyDeletedScreen.kt`
- Modify: `entries/EntryRepository.kt` (`observeRecentlyDeleted(now: Flow<Long>)`)
- Test: `desktopTest/.../ui/detail/EntryDetailTest.kt`, `desktopTest/.../ui/detail/RecentlyDeletedTest.kt`

**Interfaces:**
- Produces:
  - `EntryRepository.observeRecentlyDeleted(now: Flow<Long>)`: entries deleted within 30 days of the latest `now` (fixes the Plan 1 follow-up where the cutoff was fixed at Flow creation). The UI passes a flow ticking every hour.
  - Detail: amount, kind, category, wallet(s), payee, note, date, tags, creator's coloured initial, "Edited by <name>, <time>", and a "History" list (each `entry_history` row: reason, time, what changed field by field) with "Use this version" (an `update` with that snapshot's fields, so it is a normal edit with history). Shared-element transition from the list row (none under reduced motion).
  - Recently deleted: rows deleted in the last 30 days, newest first, "Restore" per row (`undoDelete`).
- [ ] **Step 1: Write the failing tests:**
  - `historyShowsChangesAndRestoresOldVersion`: edit the note twice → history lists two EDIT rows with the old notes; "Use this version" on the first → note back, a new EDIT history row exists.
  - `recentlyDeletedAgesOut`: entry deleted at T; with `now` = T + 29 d it is listed, after `now` ticks to T + 31 d it is not.
  - `restoreFromRecentlyDeleted`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*EntryDetail*" --tests "*RecentlyDeleted*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): entry detail with history and use-this-version; recently deleted"`

---

### Task 8: Search and filters over the full database

**Files:**
- Create: `ui/search/SearchViewModel.kt`, `ui/search/SearchScreen.kt`
- Modify: `data/dao/LedgerDao.kt`, `ledger/LedgerRepository.kt`
- Test: `desktopTest/.../ui/search/SearchTest.kt`, `desktopTest/.../ledger/LedgerRepositoryTest.kt`

**Interfaces:**
- Produces:
  - `LedgerDao.years(): List<Int>` (distinct years of alive entries, newest first; replaces any hard-coded list, spec P9).
  - `LedgerRepository.searchTotals(filter: EntryFilter): MonthSummary` (SQL over every match, same WHERE as `buildEntrySearchQuery`).
  - Search screen: text box (payee, note, category name), chips for month, year (from `years()`), category, wallet, tag, kind, member; result list grouped by day with the filter's spent/added totals on top.
- [ ] **Step 1: Write the failing tests:**
  - `filterTotalCoversAllMatches` (Review Focus 1): 300 matching entries, list shows the first page → totals equal SQL over all 300.
  - `tagFilterRuns` (Plan 1 follow-up): entries tagged `#trip` and `#home` → filter by the `trip` tag id returns only those, through the raw-query path.
  - `yearsComeFromData`: entries in 2019 and 2027 → both offered.
  - `memberFilter`, `kindFilter`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*SearchTest*" --tests "*LedgerRepositoryTest*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): search and filters over the full database with SQL totals"`

---

### Task 9: Insights

**Files:**
- Create: `ui/insights/InsightsCalculator.kt`, `ui/insights/InsightsViewModel.kt`, `ui/insights/InsightsScreen.kt`, `ui/insights/Charts.kt`
- Modify: `data/dao/LedgerDao.kt` (`monthlyTotals(fromMonth, toMonth)`)
- Test: `commonTest/.../ui/insights/InsightsCalculatorTest.kt`, `desktopTest/.../ui/insights/InsightsScreenTest.kt`

**Interfaces:**
- Produces:
  - `LedgerDao.monthlyTotals(fromDate, toDate): List<MonthTotal(yearMonth, spentPaise, addedPaise)>`.
  - `object InsightsCalculator`:
    - `fun sixMonths(endMonth: String, totals: List<MonthTotal>): List<MonthTotal>` (fills missing months with zeros, oldest first).
    - `fun donut(spend: List<CategoryTotal>, names: Map<String, String>): List<Slice(label, paise, fraction)>` (top 5 by spend, the rest in "Other"; empty → empty).
    - `fun changes(current: List<CategoryTotal>, previous: List<CategoryTotal>, names, prevMonthName): List<String>`: a line per category whose spend changed by ≥ 10 % **and** ≥ ₹500; `"Groceries up 18% vs November"` / `"Rent down 12% vs November"`; previous 0 and current > 0 → `"New this month: Medical ₹1,200"`; at most 3 lines, largest absolute change first.
    - `fun forecast(spentSoFar: Long, today: LocalDate, month: String): Long?` = spent ÷ days elapsed × days in month for the current month (days elapsed counts today, so day 1 works); null for other months.
  - Insights screen: month header with swipe between months (`HorizontalPager`), any month or year (month/year picker), six-month bars and the category donut drawn with `Canvas` (bars and donut grow in; instant under reduced motion), change lines, forecast line "At this pace: ₹38,400 by 31 Dec".
- [ ] **Step 1: Write the failing tests:**
  - `insightsEdgeCases` (Review Focus 4): previous month 0 → "New this month" line, never "∞%"; both zero → no line; a month of only transfers and adjustments → zero spend, no lines, donut empty; forecast on day 1 = spent × days in month.
  - `changeThresholds`: +9 % or +₹400 → no line; +18 % and +₹900 → "up 18%".
  - `donutGroupsOther`, `sixMonthsFillsGaps`.
  - `InsightsScreenTest.swipeChangesMonth`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*Insights*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): insights with Canvas charts, plain-language changes and forecast"`

---

### Task 10: Data health, import summary and Switching from the old app

**Files:**
- Create: `ui/health/DataHealthVerdict.kt`, `ui/health/DataHealthViewModel.kt`, `ui/health/DataHealthScreen.kt`, `ui/health/ImportReportScreen.kt`, `ui/health/ConflictHistoryScreen.kt`, `ui/switching/WalletAdjuster.kt`, `ui/switching/CompareViewModel.kt`, `ui/switching/SwitchingScreen.kt`
- Test: `commonTest/.../ui/health/DataHealthVerdictTest.kt`, `desktopTest/.../ui/switching/WalletAdjusterTest.kt`, `desktopTest/.../ui/health/DataHealthScreenTest.kt`

**Interfaces:**
- Consumes: Plan 2 `SyncEngine.retry`, `syncStatus`, `CloudStore.countLive`, `BackupLog`, `LegacyImportFlow` (`reimport`, `lastReport`), `LegacyImporter.remapPaymentText`; Plan 1 `CsvExporter`, `RestorePoints.list`.
- Produces:
  - `data class HealthInputs(dirty: Int, failures: Int, lastSyncAt: Long?, lastOffPhoneAt: Long?, newestPointHealthy: Boolean?, now: Long)`; `fun verdict(i: HealthInputs): HealthVerdict` → `SAFE` (no dirty, no failures, synced within 24 h, off-phone backup within 7 days, newest point healthy), `ATTENTION` (anything pending or a backup older than 7 days) or `AT_RISK` (failures, or no healthy restore point), each with a list of plain reasons.
  - Data health screen (spec §5.4): ring that pulses when `SAFE` (static under reduced motion); phone vs cloud live-entry counts; last sync; last off-phone backup; unsynced count; failures with error text and **Retry** each; buttons Export backup, Restore from file, Export CSV (date range), restore points on this phone (each with Restore); "Re-import from old app" and the last import report; "Changes that lost a conflict" (history rows `REMOTE_OVERWRITE` and `IMPORT_CLASH`, each with "Use this version").
  - Import report screen: counts, clashes, unmatched payment texts each with a wallet picker (one tap → `remapPaymentText`), and bulk "Move all income defaulted to Bank" / "Move all expenses defaulted to Cash" to a picked wallet (entries whose `legacyPaymentText` is null and wallet is the default, imported by the legacy import).
  - `class WalletAdjuster(session)` with `suspend fun adjust(actual: Map<String, Long>): Int`: for each wallet whose SQL balance differs from the typed amount, add an `ADJUSTMENT` entry for the difference (signed, note "Balance set to ₹X"), returning how many were added; equal → nothing.
  - Switching screen: the §9.3 checklist (7 steps, ticks stored in sync_state `switching.step.<n>`), step 3 in bold warning ("Do not sign out of the old app: it deletes its data on sign-out"); Compare card with entry count, total added, total spent and balance (SQL over all entries, transfers and adjustments excluded from added/spent); "Import old CSV" (Plan 1 `CsvImporter`, through the file picker); "Set what's actually in each wallet today" → `WalletAdjuster`.
- [ ] **Step 1: Write the failing tests:**
  - `verdictTable`: all good → SAFE; a dirty row → ATTENTION with reason "1 change waiting to upload"; a failure → AT_RISK; backup 8 days old → ATTENTION; no healthy point → AT_RISK.
  - `adjusterAddsSignedDifferences`: Cash SQL ₹1,000, actual ₹1,250 → one ADJUSTMENT of +25000; Bank equal → none; afterwards SQL balance of Cash == 125000; spending totals unchanged.
  - `retryButtonRetriesFailure`, `remapFromReport` (screen tests with fakes).
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*DataHealth*" --tests "*WalletAdjuster*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): data health, import summary with remapping, switching checklist and compare"`

---

### Task 11: Backup export and restore screens

**Files:**
- Create: `platform/FileGateway.kt`, `platform/SecretStore.kt`, `ui/backup/BackupExportViewModel.kt`, `ui/backup/BackupExportScreen.kt`, `ui/backup/RestoreViewModel.kt`, `ui/backup/RestoreScreen.kt`, `androidApp/.../platform/AndroidFileGateway.kt`, `androidApp/.../platform/KeystoreSecretStore.kt`
- Modify: `backup/restore/RestoreEngine.kt` (`RestoreResult.beforeRestorePointHealthy`), `jvmSharedMain/.../backup/file/BackupCodec.kt` (validate the recovery key on encode)
- Test: `desktopTest/.../ui/backup/BackupExportTest.kt`, `desktopTest/.../ui/backup/RestoreTest.kt`

**Interfaces:**
- Produces:
  - `interface FileGateway { suspend fun createDocument(suggestedName: String, mime: String): FileRef?; suspend fun openDocument(mimes: List<String>): FileRef?; suspend fun write(ref: FileRef, bytes: ByteArray); suspend fun read(ref: FileRef): ByteArray }` (`FileRef(val uri: String, val displayName: String)`). Android: Storage Access Framework through `ActivityResultRegistry` (Downloads, Drive, a pendrive).
  - `interface SecretStore { suspend fun get(key: String): CharArray?; suspend fun put(key: String, value: CharArray); suspend fun remove(key: String) }`. Android: an AES-GCM key in Android Keystore encrypts the value, stored in DataStore.
  - Export flow: first export → set a password (≥ 8 characters, typed twice) and generate the recovery key (Plan 1 `RecoveryKey`), shown once with "I've stored it with the signing keystore" before continuing; sync_state `backup.recoveryKeyShownAt`. Later exports ask for the password only. Encode → write via `FileGateway` (`HouseLedger-<yyyy-MM-dd>.hlbackup`) → `BackupLog.recordOffPhoneExport(now)`. `BackupCodec.encode` rejects a recovery key that isn't a valid `RecoveryKey` (follow-up).
  - Restore flow: source = file (`FileGateway.openDocument`) or a restore point (`RestorePointManager.snapshotOf`); secret = password or recovery key; decode errors map to messages: `WrongSecret` "That password or recovery key doesn't open this backup", `Corrupt` "This file is damaged", `NotABackup` "This isn't a HouseLedger backup", `NewerFormat`/`NewerSchema` "This backup was made by a newer version of HouseLedger. Update the app first."; different household (compare `snapshot.manifest.householdId` with the local household before calling `preview`) → "This backup belongs to another household. Sign in with the account that made it." (no restore offered; Plan 2's onboarding already adopts the cloud household on a fresh install). Preview: entry count, date range, balance, and per mode "N deleted entries will come back" (`entriesToRevive`), Merge selected by default with one-line explanations of both modes. Apply → result counts; if `beforeRestorePointHealthy == false` show "The safety copy taken before this restore failed its check" in the result.
- [ ] **Step 1: Write the failing tests** (`FakeFileGateway`, `FakeSecretStore`, real codec at low iterations through its test hook):
  - `firstExportShowsRecoveryKeyOnceAndRecordsBackup`: key shown, confirm required; second export doesn't show it; `BackupLog.lastOffPhoneExport() == now`.
  - `passwordRulesInline`: 7 characters → "Use at least 8 characters"; mismatch → "The passwords don't match".
  - `failedRestoreChangesNothing` (Review Focus 5): wrong password, a truncated file, a newer-format file and a different-household file each show their message, and the database's entry count, history count and `points.list()` are unchanged (no "before restore" point is taken before the file is opened and accepted).
  - `restorePreviewShowsRevivalsPerMode` and `mergeIsDefault`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*BackupExport*" --tests "*RestoreTest*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.** The engine's "before restore" point is still taken by `apply`, after the user confirms.
- [ ] **Step 4: Run `./gradlew :shared:desktopTest :androidApp:assembleDebug`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): backup export with recovery key, restore with preview and clear failures"`

---

### Task 12: Weekly automatic export

**Files:**
- Create: `androidApp/.../work/WeeklyExportWorker.kt`
- Modify: `platform/FileGateway.kt` (folder support), `ui/backup/BackupExportScreen.kt` (setup), `androidApp/.../HouseLedgerApp.kt`
- Test: `androidApp/src/androidTest/.../work/WeeklyExportWorkerTest.kt`

**Interfaces:**
- Produces:
  - `FileGateway.pickFolder(): FolderRef?` (persisted `OPEN_DOCUMENT_TREE` permission) and `writeInFolder(folder: FolderRef, name: String, bytes: ByteArray)`.
  - Setup on the backup screen: "Automatic weekly backup" switch → pick a folder once → enter the backup password once (stored with `SecretStore` key `autoExport.password`; folder in DataStore `autoExport.folder`).
  - `WeeklyExportWorker`: unique periodic `"weekly-export"` (7 days, `KEEP`, storage-not-low); writes `HouseLedger-<yyyy-MM-dd>.hlbackup` into the folder, records `BackupLog.recordOffPhoneExport`; never deletes files in the user's folder. On failure (folder permission revoked, no password) it records sync_state `autoExport.lastError` with the reason, which Data health shows, and returns `success()` (it doesn't retry in a loop).
- [ ] **Step 1: Write the failing instrumented tests** (fake gateway and secret store through a Koin test module):
  - `writesBackupAndRecordsTime`, `missingFolderRecordsErrorAndSucceeds`, `noSessionDoesNothing`.
- [ ] **Step 2: Run `./gradlew :androidApp:connectedDebugAndroidTest`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run it.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(android): weekly automatic backup to a chosen folder"`

---

### Task 13: Settings and removing the debug screen

**Files:**
- Create: `ui/settings/SettingsScreen.kt`
- Delete: `androidApp/.../debug/DebugScreen.kt`
- Test: `desktopTest/.../ui/settings/SettingsScreenTest.kt`

**Interfaces:**
- Consumes: Plan 2 `AuthGateway.signOut`, `AccountDataRemover`.
- Produces: theme switch (System / Light / Dark); account section with "Sign out" (dialog: "Your data stays on this phone. Signing back in opens it again.") and "Remove this account's data from this phone" showing `RemovalCheck`: `BlockedDirty` → "N changes haven't uploaded yet. Sync first."; `NeedsRecentBackup` → "Make an off-phone backup first" with a button to the export flow; `Ready` → a confirm dialog that needs the word REMOVE typed; about: version name and code.
- [ ] **Step 1: Write the failing tests:** `themeSwitchPersists`, `signOutDialogSaysNothingIsDeleted`, `removeShowsBlockedWhenDirty`, `removeNeedsTypedConfirmation`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*SettingsScreen*"`.** Expected: FAIL.
- [ ] **Step 3: Implement**, delete the debug screen and route its remaining uses to Data health.
- [ ] **Step 4: Run `./gradlew :shared:desktopTest :androidApp:assembleDebug`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): settings with theme, safe sign-out and guarded data removal"`

---

### Task 14: Accessibility pass and the cutover build

**Files:**
- Create: `desktopTest/.../ui/AccessibilityTest.kt`
- Modify: `androidApp/build.gradle.kts` (version), any screen that fails the checks

**Interfaces:**
- Produces: `versionCode = 2`, `versionName = "2.0.0-beta1"`; a signed release APK.
- [ ] **Step 1: Write the failing test** `AccessibilityTest`, run over Home, add sheet, detail, search, insights, Data health, switching, backup, restore and settings with seeded data:
  - every node with a click action has a non-empty text or content description;
  - every clickable node is at least 48 × 48 dp;
  - with reduced motion on, `mainClock.autoAdvance = false` and one frame shows the final balance text (no count-up in progress).
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*AccessibilityTest*"`.** Expected: FAIL where labels or sizes are missing.
- [ ] **Step 3: Fix the screens** until it passes. Set the version.
- [ ] **Step 4: Final checks.** `./gradlew :shared:desktopTest :androidApp:assembleRelease :androidApp:connectedDebugAndroidTest`, `git grep -n fallbackToDestructive -- shared androidApp` (empty), `git status --short app/` (only the owner's `app/release` changes).
- [ ] **Step 5: Owner's pre-cutover run (spec §11)** on the phone and an emulator: install the release APK → sign in → import → Compare screen matches the old app's numbers → export a backup to Drive → install on a second device (emulator), sign in with a different test account, restore the backup there → counts match. Record the numbers in the PR description.
- [ ] **Step 6: Commit.** `git commit -m "chore(android): accessibility fixes and 2.0.0-beta1 cutover build"`
