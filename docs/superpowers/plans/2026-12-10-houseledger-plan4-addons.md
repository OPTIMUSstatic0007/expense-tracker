# HouseLedger Plan 4: Add-ons and Release 2.0.0 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The convenience features the owner picked: managing wallets, categories and tags; recurring entries; monthly budgets with notifications; smart quick-add; the widget, Quick Settings tile and app shortcut; the optional app lock; household invite and join; and the update check. It ends with the release 2.0.0 APK on GitHub.

**Architecture:**
- The same split as Plan 3. Rules (recurring periods, budget thresholds, the quick-add parser, lock timing, version comparison, invite codes, the join merge) are pure or repository code in `:shared` `commonMain`, tested on the laptop. Screens are Compose Multiplatform in `ui/`. Android-only pieces sit behind `commonMain` interfaces and live in `:androidApp`: notifications, the Glance widget, the tile, the shortcut, BiometricPrompt, the HTTP fetch and WorkManager.
- New cloud operations for the household (invites, join, member removal, rename) extend Plan 2's `CloudStore`, and are tested against `FakeCloudStore` and the Firestore emulator under Plan 2's rules.
- No database schema change is needed: Plan 1 already created every table these features use. If a task finds it does need one, it adds a Room migration to version 2 with a migration test; destructive fallback stays forbidden.

**Tech Stack:** as Plans 1–3, plus `androidx.glance:glance-appwidget` + `glance-material3`, `androidx.biometric:biometric`, `androidx.appcompat` (BiometricPrompt needs a `FragmentActivity`), `androidx.core` notifications. The update check uses `HttpURLConnection` behind an interface, so no HTTP library is added. If a version won't resolve with Kotlin 2.2.10, use the newest that does and say so in the commit message.

**Spec:** `docs/superpowers/specs/2026-12-10-houseledger-native-rewrite-design.md` §5.3, §5.4 (update check), §6, §10 (More menu, empty states), §11, §12. Plan 1 follow-ups: `2026-12-10-houseledger-plan1-followups.md` ("Plan 4").

> **Written before Plans 2–3 were built.** Before executing, compare each task's Interfaces block with the code those plans actually produced (`CloudStore`, `AccountSession`, `Route`, `AddEntryViewModel`, `Notifier` placement) and fix the plan text where they differ.

### Where this plan sits

| Plan | Ends with |
|---|---|
| 1 Data core (done) | Data rules tested on the laptop |
| 2 Identity and sync | Sign-in, legacy import and sync from a debug screen |
| 3 Screens | First installable build for the cutover |
| **4 Add-ons (this)** | Release 2.0.0 |

## Global Constraints

- Everything in Plans 1–3's Global Constraints still holds (paise, no `Double`, SQL totals only, no destructive migration, no hard deletes of synced rows, history before entry overwrites, never touch `app/`/`backend/`, never stage `app/release/`, branch `feature/native-rewrite`, never push, commit trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`, `git grep -n fallbackToDestructive -- shared androidApp` empty, plain copy, accessibility and reduced motion as in Plan 3).
- **One exception to "no hard deletes", in Task 8 only:** when the user moves to another household, the old household's rows are removed **from this phone's database**. They stay in the cloud under the old household id and in a restore point taken just before. Nothing in the cloud is deleted.
- Recurring entry ids are `"<ruleId>:<period>"`, where period is `yyyy-MM` for monthly rules and the ISO week `yyyy-'W'ww` for weekly rules. The same period is never added twice, even if that entry was deleted.
- Budget notifications fire at 80 % and 100 %, at most once per budget per month per threshold on each device.
- App lock is off by default. When on, the app locks after **1 minute** in the background by default (choices: immediately, 1 minute, 5 minutes) and on every cold start.
- Invite codes are 6 characters from `ABCDEFGHJKLMNPQRSTUVWXYZ23456789` (no 0/O/1/I), generated with a secure random source, valid for 48 hours.
- There is no "delete household" action anywhere (spec §6).
- The update check reads `https://api.github.com/repos/OPTIMUSstatic0007/expense-tracker/releases/latest` at most once per 24 hours plus on demand. It only opens the APK's download URL in the browser; it never installs anything.
- Nothing except sign-in, sync and the update check uses the network. The quick-add parser runs on the device with no AI service.

## Review Focus

1. **The recurring worker running twice, late, across a month end, or on two phones at once** must leave exactly one entry per rule per period, and must never bring back a recurring entry the user deleted. A rule on day 31 must land on the last day of shorter months. Pinned in Task 2 (`recurringEdgeCases`, `twoDevicesSamePeriodOneEntry`).
2. **A budget crossed by an edit, an undo, a backdated entry or a sync from the other phone** must notify once at each threshold. It must not notify again after dropping below and rising again in the same month, and a new month starts fresh. Pinned in Task 3 (`thresholdsNotifyOncePerMonth`).
3. **Quick-add phrases where the amount comes first, has commas or decimals, or where a word is both a payee and a category**, such as "845 dmart groceries", "1,200.50 rent", "got 5000 from dad" or "petrol 500 card", must give the expected kind, amount, wallet, category and payee. Words the parser does not know go to the payee and never block saving. Pinned in Task 4 (`phraseTable`).
4. **Joining a household when the user already has entries** must never lose them. "Merge" copies every live entry into the joined household, matching wallets and categories by name. Leaving early or a failed join must leave the old household intact. Pinned in Task 8 (`joinWithEntriesMergesAll`, `failedJoinChangesNothing`).
5. **App lock when the phone is rotated, the add sheet is opened from the widget or tile, or the app is backgrounded for 59 against 61 seconds** must lock exactly when the policy says and never show data before unlocking. Pinned in Task 6 (`lockPolicyTimings`, `externalAddEntryWaitsForUnlock`).

---

## File Structure

```
shared/src/commonMain/kotlin/com/aditya/houseledger/
  manage/WalletRepository.kt  CategoryRepository.kt  TagNames.kt
  recurring/RecurringSchedule.kt  RecurringRepository.kt  RecurringMaterializer.kt
  budgets/BudgetRepository.kt  BudgetThresholds.kt
  quickadd/QuickAddParser.kt  QuickAddAliases.kt
  lock/LockPolicy.kt  LockState.kt
  household/InviteCodes.kt  HouseholdService.kt  HouseholdMerge.kt
  update/UpdateCheck.kt  Versions.kt
  platform/Notifier.kt  HttpGetter.kt  BiometricGate.kt  ExternalActions.kt
  ui/manage/WalletsScreen.kt  CategoriesScreen.kt  TagsScreen.kt
  ui/recurring/RecurringScreen.kt  RecurringEditor.kt
  ui/budgets/BudgetsScreen.kt  BudgetEditor.kt   (replaces BudgetsPlaceholder)
  ui/household/HouseholdScreen.kt  InviteSheet.kt  JoinScreen.kt  RemovedFromHouseholdScreen.kt
  ui/lock/LockScreen.kt
  ui/settings/AboutScreen.kt
  (modify) ledger/LedgerRepository.kt, data/dao/LedgerDao.kt, sync/CloudStore.kt, ui/add/*, ui/home/*, ui/nav/*, csv/CsvExporter.kt, csv/CsvImporter.kt
shared/src/commonTest/... and desktopTest/...   tests per task
androidApp/src/main/kotlin/com/aditya/houseledger/android/
  platform/AndroidNotifier.kt  UrlConnectionHttpGetter.kt  AndroidBiometricGate.kt
  work/RecurringWorker.kt  UpdateCheckWorker.kt
  widget/BalanceWidget.kt  BalanceWidgetReceiver.kt
  tile/AddEntryTileService.kt
  (modify) MainActivity.kt (FragmentActivity, intent actions), AndroidManifest.xml, res/xml/shortcuts.xml, res/xml/balance_widget_info.xml
  (modify) cloud/FirestoreCloudStore.kt (household operations)
```

---

### Task 1: Wallets, categories and tags management

**Files:**
- Create: `manage/WalletRepository.kt`, `manage/CategoryRepository.kt`, `manage/TagNames.kt`, `ui/manage/WalletsScreen.kt`, `ui/manage/CategoriesScreen.kt`, `ui/manage/TagsScreen.kt`
- Modify: `data/dao/LedgerDao.kt` (balance queries), `csv/CsvExporter.kt`, `csv/CsvImporter.kt`, `ui/nav/Routes.kt`, `ui/settings/MoreScreen.kt`
- Test: `desktopTest/.../manage/WalletRepositoryTest.kt`, `desktopTest/.../manage/CategoryRepositoryTest.kt`, `commonTest/.../manage/TagNamesTest.kt`, `desktopTest/.../ui/manage/ManageScreensTest.kt`

**Interfaces:**
- Produces:
  - `class WalletRepository(session)`: `add(name, kind, openingBalancePaise): String`, `rename(id, name)`, `setOpeningBalance(id, paise)`, `reorder(idsInOrder: List<String>)`, `archive(id)`, `unarchive(id)`. Every write sets `editedAt`/`editedBy`/`dirty` like entries. A blank name or a duplicate live name (case-insensitive) throws `InvalidEntry("A wallet with that name already exists")`. Archiving is the only removal (no soft delete from the UI).
  - `class CategoryRepository(session)`: the same shape for categories (`add(name, emoji, kind)`, `rename`, `setEmoji`, `setKind`, `reorder`, `archive`, `unarchive`). An archived category stays on its old entries and is hidden from the add sheet.
  - `object TagNames { fun normalise(raw: String): String? }`: trims, drops a leading `#`, lowercases, turns runs of whitespace into `-`, keeps letters (any script), digits, `-` and `_`, and returns null when nothing is left. Used everywhere a tag name is created (add sheet, CSV import, quick-add). This fixes the Plan 1 follow-up: tags exported as `#a #b` can no longer contain spaces.
  - Tags screen: list with entry counts, rename (merges into an existing tag of the same name: its entries are retagged, as an edit with history), and "Show entries" (opens Search filtered by the tag).
  - `LedgerDao` balance queries skip opening balances of soft-deleted wallets (`deletedAt IS NOT NULL`). Archived wallets still count, because the money is still there (Plan 1 follow-up).
  - More menu gains Wallets, Categories, Tags.
- [ ] **Step 1: Write the failing tests:**
  - `duplicateWalletNameRejected`, `reorderPersistsAndMarksDirty`, `archivedWalletHiddenFromAddSheetButCountsInBalance`.
  - `deletedWalletOpeningBalanceNotCounted`: wallet with ₹1,000 opening, soft-deleted (through sync, as a remote tombstone) → total balance excludes it.
  - `categoryArchiveKeepsOldEntries`: archived category still shows on its entries and in Search filters, not in the add sheet.
  - `TagNamesTest`: `"#Trip "` → `"trip"`; `"goa trip"` → `"goa-trip"`; `"दिवाली"` → `"दिवाली"`; `"###"` → null; `"a  b"` → `"a-b"`.
  - `csvRoundTripTagWithSpace`: a tag created from `"goa trip"` exports and re-imports as the same single tag.
  - `renameTagIntoExistingMerges`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*WalletRepository*" --tests "*CategoryRepository*" --tests "*TagNames*" --tests "*ManageScreens*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.** Reorder uses drag handles with a TalkBack alternative ("Move up" / "Move down" actions).
- [ ] **Step 4: Run `./gradlew :shared:desktopTest`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat: manage wallets, categories and tags; tag names without spaces"`

---

### Task 2: Recurring entries

**Files:**
- Create: `recurring/RecurringSchedule.kt`, `recurring/RecurringRepository.kt`, `recurring/RecurringMaterializer.kt`, `platform/Notifier.kt`, `ui/recurring/RecurringScreen.kt`, `ui/recurring/RecurringEditor.kt`, `androidApp/.../platform/AndroidNotifier.kt`, `androidApp/.../work/RecurringWorker.kt`
- Modify: `androidApp/.../HouseLedgerApp.kt`, `androidApp/src/main/AndroidManifest.xml` (`POST_NOTIFICATIONS`)
- Test: `commonTest/.../recurring/RecurringScheduleTest.kt`, `desktopTest/.../recurring/RecurringMaterializerTest.kt`, `androidApp/src/androidTest/.../work/RecurringWorkerTest.kt`

**Interfaces:**
- Produces:
  - `object RecurringSchedule`: `fun periodOf(rule: RecurringRuleEntity, date: LocalDate): String` (`"2026-12"` or `"2026-W50"`), `fun occurrenceDate(rule, period: String): LocalDate` (monthly: `dayOfMonth`, clamped to the month's last day; weekly: that ISO week's `dayOfWeek`, 1 = Monday), `fun next(rule, after: LocalDate): LocalDate`.
  - `class RecurringRepository(session)`: `add/update/pause/resume/archive` of rules (sync fields as entries), `observeDue(today): Flow<List<DueItem(rule, period, date)>>` for ASK rules whose `nextDueDate <= today`.
  - `class RecurringMaterializer(session, notifier: Notifier, zone)` with `suspend fun run(today: LocalDate): MaterializeReport(added: Int, asked: Int)`. For each active rule, while `nextDueDate <= today`:
    - **AUTO:** the entry id is `"${rule.id}:$period"`. If no row with that id exists in **any** state (alive or deleted), add the entry through `EntryRepository.add(draft.copy(id = …, recurringRuleId = rule.id, occurredAt = noon of occurrenceDate))`. Then advance `nextDueDate`.
    - **ASK:** leave `nextDueDate` as it is and call `notifier.recurringDue(rule, period)` once per period (sync_state `recurring.asked.<ruleId>.<period>`).
  - `suspend fun RecurringMaterializer.confirm(ruleId, period)` (adds that period's entry as above and advances) and `skip(ruleId, period)` (advances only).
  - `interface Notifier { fun recurringDue(rule: RecurringRuleEntity, period: String); fun budgetThreshold(category: String, percent: Int, spentPaise: Long, limitPaise: Long) }`. On Android: channels "Recurring" and "Budgets"; the recurring notification has **Add** and **Skip** actions handled by a broadcast receiver that calls `confirm`/`skip`. On Android 13+ the permission is asked the first time a rule or budget is saved, not at launch.
  - `RecurringWorker`: unique periodic `"recurring-daily"` (24 h, `KEEP`) plus one run at app start; it runs `run(today)` for the open session and does nothing without one.
  - Recurring screen (from More): rules with next date, amount and mode; the due list for ASK rules with Add/Skip; editor with kind, amount pad (Plan 3 `AmountInput`), wallet(s), category, payee, note, frequency, day, mode and start date.
- [ ] **Step 1: Write the failing tests:**
  - `recurringEdgeCases` (Review Focus 1): monthly rule on day 31 → 31 Jan, 28 Feb (29 in 2028), 31 Mar; worker runs twice on the same day → one entry; phone off from 5 Jan to 20 Mar → entries for Jan, Feb and Mar, each once; the Feb entry deleted, worker runs again → not recreated.
  - `twoDevicesSamePeriodOneEntry` (Review Focus 1): two databases sharing one `FakeCloudStore` both materialise December, then both run `syncOnce()` → each database has exactly one live entry with id `"<rule>:2026-12"`.
  - `weeklyPeriodsUseIsoWeeks`: 2026-12-31 is in `2026-W53`; 2027-01-04 is in `2027-W01`.
  - `askRuleNotifiesOnceAndWaits`: ASK rule due → one notification, `nextDueDate` unchanged; run again → no second notification; `confirm` → entry added, date advanced; `skip` for the next period → no entry, date advanced.
  - `pausedRuleDoesNothing`.
  - `workerRunsMaterializer` (instrumented, fake notifier).
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*Recurring*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `./gradlew :shared:desktopTest :androidApp:connectedDebugAndroidTest`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat: recurring entries with idempotent periods, ask-me notifications and daily worker"`

---

### Task 3: Monthly budgets and notifications

**Files:**
- Create: `budgets/BudgetRepository.kt`, `budgets/BudgetThresholds.kt`, `ui/budgets/BudgetsScreen.kt`, `ui/budgets/BudgetEditor.kt`
- Delete: `ui/settings/BudgetsPlaceholder.kt`
- Modify: `ui/home/HomeViewModel.kt` (`topBudget`), `ui/home/HomeScreen.kt`, `androidApp/.../work/RecurringWorker.kt` (also checks budgets daily)
- Test: `commonTest/.../budgets/BudgetThresholdsTest.kt`, `desktopTest/.../budgets/BudgetRepositoryTest.kt`, `desktopTest/.../ui/budgets/BudgetsScreenTest.kt`

**Interfaces:**
- Produces:
  - `data class BudgetProgress(budgetId, categoryId, categoryName, emoji, limitPaise, spentPaise) { val percent: Int }` (`spent * 100 / limit`, floor; spending from SQL `categorySpend` for the month, expense entries only).
  - `class BudgetRepository(session)`: `set(categoryId, monthlyLimitPaise, startMonth)` (one live budget per category; setting again updates it), `remove(id)` (soft delete), `observeProgress(month): Flow<List<BudgetProgress>>` (ordered by percent descending, then name), `topBudget(month)` = the first of those.
  - `object BudgetThresholds { fun crossed(previousNotified: Int, percent: Int): Int? }` returns 80 or 100 when `percent` has reached a threshold above `previousNotified`, else null (100 wins when both are reached at once).
  - `class BudgetWatcher(session, notifier, clock, zone)` with `suspend fun check()`: for each budget this month read sync_state `budget.notified.<budgetId>.<yyyy-MM>` (default 0); when `crossed(...)` is non-null, notify and store it. Called after every entry write (collected from the ledger change flow, debounced 500 ms), after each sync, and daily by the worker.
  - Budgets tab: per-category bars that fill on appear (instant under reduced motion), amber at ≥ 80 %, red at ≥ 100 %, "₹2,150 left" / "₹350 over"; empty state "No budgets yet" with "Set a budget". Home shows the top budget bar (Plan 3's slot).
- [ ] **Step 1: Write the failing tests:**
  - `thresholdsNotifyOncePerMonth` (Review Focus 2): limit ₹10,000; spend reaches ₹8,100 → one 80 % notification; an undo drops it to ₹7,000 and an edit brings it back to ₹8,500 → no second notification; ₹10,200 → one 100 % notification; next month at ₹8,000 → notifies 80 % again; a backdated entry into last month doesn't notify for this month.
  - `jumpStraightPastHundredNotifiesOnce`: ₹0 → ₹12,000 in one entry → one 100 % notification, no 80 % one.
  - `remoteEntryTriggersCheck`: an entry arriving by pull crosses 80 % → one notification.
  - `transfersDoNotCountAsSpending`.
  - `budgetsScreenEmptyStateAndBars`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*Budget*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `./gradlew :shared:desktopTest`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat: monthly category budgets with 80% and 100% notifications"`

---

### Task 4: Smart quick-add

**Files:**
- Create: `quickadd/QuickAddParser.kt`, `quickadd/QuickAddAliases.kt`
- Modify: `data/dao/LedgerDao.kt` (payee learning), `ui/add/AddEntryViewModel.kt`, `ui/add/AddEntrySheet.kt` (binds Plan 3's "type it" slot)
- Test: `commonTest/.../quickadd/QuickAddParserTest.kt`, `desktopTest/.../ui/add/QuickAddBindingTest.kt`

**Interfaces:**
- Produces:
  - `data class QuickAddContext(wallets: List<WalletEntity>, categories: List<CategoryEntity>, payeeCategory: Map<String, String>)` (`payeeCategory`: lowercased payee → category id, the most used category for that payee in the last 180 days, from `LedgerDao.payeeCategories(sinceDate)`).
  - `data class QuickAddResult(kind: EntryKind, amountPaise: Long?, walletId: String?, categoryId: String?, payee: String, tagNames: List<String>)`.
  - `object QuickAddParser { fun parse(text: String, ctx: QuickAddContext): QuickAddResult }`. Rules, in order:
    1. Tokens split on whitespace; lowercase comparisons.
    2. **Amount:** the first token that is a number (`845`, `845.50`, `1,200`, `₹845`, `rs845`, `845rs`) becomes paise through `parseRupeesToPaise`. Later numbers go to the payee.
    3. **Tags:** tokens starting with `#` go to `tagNames` through `TagNames.normalise`.
    4. **Income:** any of `salary, received, got, refund, credited, income` makes the kind INCOME. Otherwise it is EXPENSE. These words don't go to the payee. "from" right after an income word is dropped too.
    5. **Wallet:** a token equal to a live wallet's name (one or two words) wins. Otherwise the kind aliases from `QuickAddAliases` apply: `upi, gpay, phonepe, paytm, bhim → UPI`; `cash → CASH`; `card, credit, debit → CARD`; `bank, neft, imps, netbanking → BANK`. They pick the first live wallet of that kind.
    6. **Category:** a token equal to a category name (singular or plural) or an alias wins. The aliases in `QuickAddAliases` are `grocery, kirana, vegetables, dmart → Groceries`; `light, bijli → Electricity`; `cylinder, lpg → Gas`; `doctor, medicine, pharmacy → Medical`. Only categories that exist and are live, matching the kind, are used.
    7. **Payee:** the leftover tokens in their original order and case. If no category was found, `payeeCategory[payee.lowercase()]` supplies it.
  - Add sheet: the "type it" field fills the form live as the user types, without saving. Fields the user changed by hand are not overwritten. Unmatched words stay in the payee.
- [ ] **Step 1: Write the failing test** `phraseTable` (Review Focus 3), with the default wallets and categories plus a learned `dmart → Groceries`:

| Input | kind | amount | wallet | category | payee |
|---|---|---|---|---|---|
| `groceries 845 upi dmart` | EXPENSE | 84500 | UPI | Groceries | `dmart` |
| `845 dmart` | EXPENSE | 84500 | null | Groceries (learned) | `dmart` |
| `1,200.50 rent` | EXPENSE | 120050 | null | Rent | `` |
| `got 5000 from dad` | INCOME | 500000 | null | null | `dad` |
| `salary 45000 bank` | INCOME | 4500000 | Bank | Salary | `` |
| `petrol 500 card` | EXPENSE | 50000 | Card | null | `petrol` |
| `gpay 250 milk #home` | EXPENSE | 25000 | UPI | null | `milk`, tags `[home]` |
| `₹99 chai 2 cups` | EXPENSE | 9900 | null | null | `chai 2 cups` |
| `` (empty) | EXPENSE | null | null | null | `` |

  Also `archivedCategoryIgnored` and `customWalletNameWins` (a wallet named "HDFC" matches `hdfc`).
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*QuickAdd*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `./gradlew :shared:desktopTest`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat: on-device quick-add parser with aliases and payee learning"`

---

### Task 5: Widget, Quick Settings tile and app shortcut

**Files:**
- Create: `platform/ExternalActions.kt`, `androidApp/.../widget/BalanceWidget.kt`, `androidApp/.../widget/BalanceWidgetReceiver.kt`, `androidApp/.../tile/AddEntryTileService.kt`, `androidApp/src/main/res/xml/balance_widget_info.xml`, `androidApp/src/main/res/xml/shortcuts.xml`
- Modify: `androidApp/src/main/AndroidManifest.xml`, `androidApp/.../MainActivity.kt`, `ui/nav/RootScreen.kt`
- Test: `androidApp/src/androidTest/.../ExternalEntryPointsTest.kt`

**Interfaces:**
- Produces:
  - Intent action `com.aditya.houseledger.action.ADD_ENTRY`. `MainActivity` turns it into `ExternalAction.AddEntry`, and `RootScreen` opens the add sheet once the user is signed in, onboarded and unlocked (Task 6).
  - Widget: Glance, 2×1 minimum. It shows the household's total balance (SQL), "Updated <time>" and a **+** button that sends the add action. It refreshes after entry writes and syncs (`BalanceWidget().updateAll(context)`, debounced 2 s) and on its 30-minute update period. With app lock on, the balance shows as `₹ ••••`. Signed out, it shows "Sign in to HouseLedger".
  - Tile: `AddEntryTileService` labelled "Add entry". On API 34+ `onClick` uses `startActivityAndCollapse(PendingIntent)`; below that, an `Intent`.
  - Static shortcut "Add entry" (`shortcuts.xml`) with the same action.
- [ ] **Step 1: Write the failing instrumented tests:**
  - `addActionOpensSheet`: launch `MainActivity` with the action → the add sheet's amount field is displayed.
  - `widgetShowsBalanceAndMasksWhenLocked`: Glance `runGlanceAppWidgetUnitTest` (or a `GlanceAppWidgetHostRule`) with a seeded session → text `₹44,583`; with lock enabled → `₹ ••••`.
  - `tileClickStartsAddAction`: call `onClick` on the service with a test context → the started intent has the action.
- [ ] **Step 2: Run `./gradlew :androidApp:connectedDebugAndroidTest`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run it.** Expected: PASS. Check by hand on the emulator: add the widget, the tile and the long-press shortcut.
- [ ] **Step 5: Commit.** `git commit -m "feat(android): balance widget, quick settings tile and add-entry shortcut"`

---

### Task 6: App lock

**Files:**
- Create: `lock/LockPolicy.kt`, `lock/LockState.kt`, `platform/BiometricGate.kt`, `ui/lock/LockScreen.kt`, `androidApp/.../platform/AndroidBiometricGate.kt`
- Modify: `androidApp/.../MainActivity.kt` (extends `FragmentActivity`), `ui/nav/RootScreen.kt`, `ui/settings/SettingsScreen.kt`, `platform/DeviceSettings.kt` (`lockEnabled`, `lockTimeout`)
- Test: `commonTest/.../lock/LockPolicyTest.kt`, `desktopTest/.../ui/lock/LockFlowTest.kt`

**Interfaces:**
- Produces:
  - `enum class LockTimeout(val ms: Long) { IMMEDIATELY(0), ONE_MINUTE(60_000), FIVE_MINUTES(300_000) }` (default `ONE_MINUTE`).
  - `data class LockPolicy(val enabled: Boolean, val timeout: LockTimeout) { fun shouldLock(backgroundedAt: Long?, now: Long, coldStart: Boolean): Boolean }`. Disabled → false. Cold start → true. Otherwise true when `now − backgroundedAt >= timeout.ms`. A configuration change such as rotation is not a background.
  - `class LockState(policy: Flow<LockPolicy>, clock)` with `val locked: StateFlow<Boolean>`, `onBackground()`, `onForeground(coldStart)`, `onUnlocked()`. It is driven by `ProcessLifecycleOwner`, not by the Activity, so rotation doesn't count.
  - `interface BiometricGate { fun canAuthenticate(): Boolean; suspend fun authenticate(title: String): Boolean }`. Android: `BiometricPrompt` with `BIOMETRIC_STRONG or DEVICE_CREDENTIAL`.
  - While locked, `RootScreen` draws only `LockScreen` ("HouseLedger is locked" with an Unlock button), and any `ExternalAction` waits until it is unlocked. With the lock on, `MainActivity` hides the app's preview in recents (`setRecentsScreenshotEnabled(false)` on API 33+, `FLAG_SECURE` below).
  - Settings: "App lock" switch, offered only when `canAuthenticate()`; turning it on asks the user to authenticate first. Plus the timeout choice.
- [ ] **Step 1: Write the failing tests:**
  - `lockPolicyTimings` (Review Focus 5): 1-minute timeout → 59 s gives false, 60 s and 61 s give true; immediately → 0 s gives true; disabled → false; cold start → true.
  - `rotationDoesNotLock`: an Activity recreation with the process still in the foreground keeps `locked == false`.
  - `externalAddEntryWaitsForUnlock` (Review Focus 5): locked, then an `AddEntry` action → the sheet isn't shown and no amount node exists; after `onUnlocked()` the sheet opens.
  - `lockedShowsNoData`: while locked, no node contains `₹`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*Lock*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `./gradlew :shared:desktopTest :androidApp:assembleDebug`.** Expected: PASS. Check by hand on the emulator with a PIN set.
- [ ] **Step 5: Commit.** `git commit -m "feat: optional fingerprint or device-credential app lock"`

---

### Task 7: Household cloud operations

**Files:**
- Create: `household/InviteCodes.kt`
- Modify: `sync/CloudStore.kt`, `sync/SyncEngine.kt`, `session/AccountSession.kt`, `commonTest/.../sync/FakeCloudStore.kt`, `androidApp/.../cloud/FirestoreCloudStore.kt`
- Test: `commonTest/.../household/InviteCodesTest.kt`, `desktopTest/.../sync/MembershipLostTest.kt`, `androidApp/src/androidTest/.../cloud/FirestoreHouseholdTest.kt`

**Interfaces:**
- Produces:
  - `object InviteCodes { const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; fun generate(random: (Int) -> Int): String; fun normalise(input: String): String? }`. `normalise` uppercases, drops spaces and dashes, and returns null unless the result is 6 characters from the alphabet.
  - `data class Invite(code: String, hid: String, createdBy: String, expiresAt: Long)`.
  - `CloudStore` additions:
    - `suspend fun createInvite(invite: Invite): Boolean` (false when the code already exists, so the caller retries with a new code)
    - `suspend fun readInvite(code: String): Invite?`
    - `suspend fun deleteInvite(code: String)`
    - `suspend fun joinHousehold(hid: String, code: String, me: RemoteMember)` (the single update Plan 2's rules allow: add only `me` with role MEMBER, with `joinCode` written INSIDE the joiner's own member entry `members.<uid>.joinCode`, never as a top-level household field, which the rules forbid; ruling R10)
    - `suspend fun removeMember(hid: String, uid: String)` (owner only)
    - `suspend fun renameHousehold(hid: String, name: String)`
  - `sealed class CloudError : Exception() { object NotAMember; object InviteExpired; object InviteNotFound; data class Other(cause) }`. `FirestoreCloudStore` maps `PERMISSION_DENIED` on household paths to `NotAMember`. `SyncEngine` catches `NotAMember` from any call and sets `AccountSession.membershipLost: StateFlow<Boolean>` to true instead of recording row failures; dirty rows stay dirty. Test `notAMemberSetsFlagWithoutFailures`: the fake throws `NotAMember` on push → `membershipLost == true`, `sync_failures` empty, rows still dirty.
- [ ] **Step 1: Write the failing tests:**
  - `InviteCodesTest`: generate 10,000 codes with a seeded random → every code is 6 characters from the alphabet; `normalise("ab3-x9k")` → `"AB3X9K"`; `normalise("AB0X9K")` → null.
  - Instrumented, against the emulator with Plan 2's rules: `ownerCreatesInviteAndOtherUserJoins`, `expiredInviteJoinDenied`, `ownerRemovesMemberAndRemovedMemberGetsNotAMember`, `memberCannotRemoveOthers`, `codeCollisionReturnsFalse`.
- [ ] **Step 2: Run** `./gradlew :shared:desktopTest --tests "*InviteCodes*"`. Then start the emulator (`cd firebase && npx firebase emulators:start --only firestore,auth`) and run `./gradlew :androidApp:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.aditya.houseledger.android.cloud.FirestoreHouseholdTest`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run both.** Expected: PASS. Run `cd firebase && npm test` too. If a rule needed changing, it gets a new emulator test.
- [ ] **Step 5: Commit.** `git commit -m "feat: invite, join, remove-member and rename operations on CloudStore"`

---

### Task 8: Household screens: invite, join, merge and removal

**Files:**
- Create: `household/HouseholdService.kt`, `household/HouseholdMerge.kt`, `ui/household/HouseholdScreen.kt`, `ui/household/InviteSheet.kt`, `ui/household/JoinScreen.kt`, `ui/household/RemovedFromHouseholdScreen.kt`
- Modify: `ui/nav/*`, `ui/settings/MoreScreen.kt`, `ui/signin/OnboardingScreen.kt` (a "Join a household instead" link)
- Test: `desktopTest/.../household/HouseholdServiceTest.kt`, `desktopTest/.../household/HouseholdMergeTest.kt`, `desktopTest/.../ui/household/HouseholdScreensTest.kt`

**Interfaces:**
- Produces:
  - `class HouseholdService(session, cloud, points: RestorePoints, clock, random)`:
    - `suspend fun invite(): Invite`: owner only; retries on collision up to 5 times; `expiresAt = now + 48 h`.
    - `suspend fun previewJoin(code: String): JoinPreview(householdName, ownerName, myLiveEntries: Int)`: throws `CloudError.InviteNotFound`/`InviteExpired`.
    - `suspend fun join(code: String, mode: JoinMode)` with `enum class JoinMode { MOVE_EMPTY, MERGE }`. `MOVE_EMPTY` is allowed only when `myLiveEntries == 0`. Order:
      1. Take restore point `BEFORE_ACTION` "before joining <name>".
      2. `cloud.joinHousehold`.
      3. Read the joined household with `readHousehold(hid)`, plus its wallets, categories and tags with `pullSince(hid, c, 0)`.
      4. One `writeTx` that removes the old household's local rows (the Global Constraints exception), then `bootstrap.adopt(remoteHousehold)`, inserts their wallets, categories and tags (clean), and for `MERGE` inserts the `HouseholdMerge` plan's new wallets, categories, tags and entries (dirty). Finally it sets every `sync.cursor.*` to 0, so the next sync pulls the rest.
      5. `writeUserProfile(householdId = new)`.
      6. `syncOnce()`.

      If step 2 fails, nothing local has changed. If a later step fails, the restore point lets the user go back, and the error says so.
    - `suspend fun removeMember(uid)`, `suspend fun rename(name)`: owner only.
  - `object HouseholdMerge { fun plan(myEntries, myWallets, myCategories, myTags, theirWallets, theirCategories, theirTags, ids): MergePlan }`. It matches wallets by name (case-insensitive) and kind, and categories by name and kind. Anything unmatched is created new in the joined household. Entries keep their ids and get the new `householdId`, the mapped wallet, category and tag ids, `dirty = true`, `editedBy = me`, and a fresh `editedAt`.
  - Screens:
    - Household (from More): name (rename for the owner), members with coloured initials and roles, "Invite" for the owner (sheet with the code in large type, the expiry time, and a Share button sending "Join my HouseLedger household with code ABC123 (valid for 48 hours)"), and "Remove" per member for the owner, with a confirm dialog.
    - Join: a code field using `normalise` with an inline "That code isn't valid" message, the preview, then:
      - no entries: "Join <name>";
      - entries: "You have N entries" with "Export a backup first" (Plan 3 export), "Merge them into <name>" and Cancel.
    - Removed: shown when `membershipLost`. It says "You're no longer a member of <name>. Your entries are still on this phone." and offers "Export a backup" and "Start my own household" (restore point, then a new household through Plan 2 onboarding's create path, with the entries merged in using `HouseholdMerge`).
- [ ] **Step 1: Write the failing tests** (two sessions on one `FakeCloudStore`):
  - `inviteJoinSyncsBothWays`: A invites, B (empty) joins → B sees A's entries; B adds one → A sees it after sync, with B's initial.
  - `joinWithEntriesMergesAll` (Review Focus 4): B has 12 entries across "Cash" and a custom "HDFC" wallet, and categories "Groceries" and "Pets" → after `MERGE` the joined household has all 12. "Cash" maps to A's Cash. "HDFC" and "Pets" are created. B's sums by category equal the before-join sums.
  - `moveEmptyRefusedWithEntries`.
  - `failedJoinChangesNothing` (Review Focus 4): the fake fails `joinHousehold` → B's local household, entries and profile are unchanged.
  - `removedMemberSeesRemovedScreenAndKeepsData`: A removes B → B's next sync sets `membershipLost`. B's entries are still readable. "Start my own household" creates one with B's entries.
  - `expiredCodeMessage`, `onlyOwnerSeesInviteAndRemove`.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*Household*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `./gradlew :shared:desktopTest`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat: household invite and join with merge, member removal and rename"`

---

### Task 9: Update check and About

**Files:**
- Create: `update/Versions.kt`, `update/UpdateCheck.kt`, `platform/HttpGetter.kt`, `ui/settings/AboutScreen.kt`, `androidApp/.../platform/UrlConnectionHttpGetter.kt`, `androidApp/.../work/UpdateCheckWorker.kt`
- Modify: `ui/home/HomeScreen.kt` (update banner), `ui/settings/MoreScreen.kt`
- Test: `commonTest/.../update/VersionsTest.kt`, `commonTest/.../update/UpdateCheckTest.kt`

**Interfaces:**
- Produces:
  - `object Versions { fun compare(a: String, b: String): Int }`. Strips a leading `v`, compares `major.minor.patch` numerically, and treats a pre-release (`-beta1`, `-dev`) as lower than the same version without one. Pre-releases compare by their suffix's trailing number.
  - `interface HttpGetter { suspend fun get(url: String, headers: Map<String, String>): HttpResult(code: Int, body: String) }`. Android: `HttpURLConnection` with a 10 s timeout and a `User-Agent: HouseLedger-Android` header, with no personal data.
  - `class UpdateCheck(http, currentVersion: String, clock, store: suspend (String, String?) -> Unit, load: suspend (String) -> String?)` with `suspend fun check(force: Boolean): UpdateInfo?`. It skips the call when the last check (`update.lastCheckAt`) was under 24 h ago, unless `force`. It parses `tag_name`, `html_url`, and the first asset whose name ends in `.apk` (`browser_download_url`). It returns `UpdateInfo(version, apkUrl, pageUrl)` only when `compare(tag, current) > 0`. A network error, a non-200 code or bad JSON returns null and keeps the previous result.
  - Home banner "Version X is available" with Download (opens `apkUrl` in the browser) and Dismiss (hidden for that version). About: version, "Check for updates", licences (Inter OFL), and a link to the GitHub releases page.
  - `UpdateCheckWorker`: unique periodic `"update-check"` (24 h, network required).
- [ ] **Step 1: Write the failing tests:**
  - `VersionsTest`: `2.0.1 > 2.0.0`; `v2.1.0 > 2.0.9`; `2.0.0 > 2.0.0-beta1`; `2.0.0-beta2 > 2.0.0-beta1`; `2.0.0 == v2.0.0`; `2.10.0 > 2.9.0`.
  - `UpdateCheckTest` with a fake `HttpGetter`: newer release → info with the `.apk` asset URL; same version → null; a release with no `.apk` asset → info with `apkUrl == pageUrl`; HTTP 403 (rate limit) → null; called twice within 24 h → one request; `force` → a request.
- [ ] **Step 2: Run `./gradlew :shared:desktopTest --tests "*Versions*" --tests "*UpdateCheck*"`.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `./gradlew :shared:desktopTest :androidApp:assembleDebug`.** Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat: update check against GitHub releases, about screen"`

---

### Task 10: Release 2.0.0

**Files:**
- Modify: `androidApp/build.gradle.kts` (`versionCode = 3`, `versionName = "2.0.0"`)
- Create: `docs/release-notes/2.0.0.md`

**Interfaces:**
- Produces: a signed `HouseLedger-2.0.0.apk` and its release notes. The GitHub release is created by the owner, or by the executor after the owner says yes.

- [ ] **Step 1: Run the full checks.** `./gradlew :shared:desktopTest :androidApp:assembleRelease :androidApp:connectedDebugAndroidTest`, `cd firebase && npm test`, `git grep -n fallbackToDestructive -- shared androidApp` (empty), `git status --short app/` (only the owner's `app/release` changes). Plan 3's `AccessibilityTest` must also cover the screens this plan added: Wallets, Categories, Tags, Recurring, Budgets, Household, Join, Lock and About. Extend its screen list.
- [ ] **Step 2: Write `docs/release-notes/2.0.0.md`.** Cover what's new for the household, and how to switch from the old app (point to the in-app "Switching from the old app" checklist, and stress "do not sign out of the old app"). Keep it plain and specific; no marketing words.
- [ ] **Step 3: Owner acceptance on the phone:** install the release APK over the 2.0.0-beta1 build (same key, so it updates in place with data kept). Then run through the add-ons: a recurring rule, a budget notification, quick-add, the widget, the tile, the lock, inviting the second account on the emulator, and the update banner (shown against a temporary `2.0.1-test` pre-release, which is deleted afterwards).
- [ ] **Step 4: Commit.** `git commit -m "chore(release): 2.0.0"`
- [ ] **Step 5: Stop and ask the owner** before any push, tag or GitHub release. With their yes: push the branch, open the PR into `main`, and after merge create the release with `gh release create v2.0.0 androidApp/build/outputs/apk/release/HouseLedger-2.0.0.apk --notes-file docs/release-notes/2.0.0.md`.
