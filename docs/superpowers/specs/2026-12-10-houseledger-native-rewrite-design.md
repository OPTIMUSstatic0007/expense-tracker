# HouseLedger native rewrite: design

**Date:** 10 Dec 2026
**Status:** draft, waiting for owner approval
**Repo:** `C:\AndroidStudioProjects\ExpenseTracker` (GitHub `OPTIMUSstatic0007/expense-tracker`, public)

Markers used below:
- **(owner)**: the owner decided this in the design conversation.
- **(call)**: a choice I made that the owner can overturn.

---

## 1. Intent

HouseLedger is the owner's household expense tracker. Today it is an Android app whose screens are an HTML/JS page inside a WebView. Room is the local database, and Firebase Auth plus Firestore handle sync.

The owner wants:
- **one Kotlin codebase** that produces a native Android app now and an installed Windows app later (owner);
- the same data on both, synced through Firebase, with an offline copy on each device (owner);
- no WebView, no domain, no paid hosting (owner).

**The data in the app is extremely important to the owner.** A full read of the current app found several ways it can lose or hide data, and the rewrite exists as much to fix those as to modernise the UI. The owner also wants the app to "feel alive".

**Android comes first (owner).** The Windows app is release 2.

### What success looks like
- The owner uses the new Android app every day and has uninstalled the old one, after seeing that both apps show the same entry count and totals.
- No entry is ever lost: not by signing out, a failed upload, a restore, an app update or losing the phone.
- The app shows at a glance that the data is safe (the Data health screen).
- Adding an entry takes a few seconds and feels good to do.

### Goals, non-goals, anti-goals

**Goals:** everything in §5 (release 1 scope).

**Non-goals:**
- Play Store publishing. APKs are installed by hand, from GitHub releases.
- iOS and a web version.
- Cloud storage for receipt photos (Firebase Storage costs money now).
- Reading SMS.
- IOUs and splitting expenses (owner declined).
- More than one household per account (call).
- Currencies other than INR (call).

**Anti-goals.** The project has failed, even if it technically works, if any of these happens:
- Any code path deletes local data that hasn't been confirmed both uploaded and backed up.
- A database migration can wipe data. `fallbackToDestructiveMigration` is banned.
- Anything other than syncing, sign-in and the update check needs the internet. Charts and fonts are bundled, never loaded from a CDN.
- It needs a paid service. It must fit the Firebase Spark (free) plan.
- It shows a running balance or total computed from only the loaded rows.

---

## 2. What exists today: problems this design must fix

Found by reading every file in `app/src/main` on 10 Dec 2026.

| # | Problem in the current app | Where |
|---|---|---|
| P1 | Sign-out, *and* any moment the app believes it is signed out, deletes every local transaction and the pending upload queue. The external-sign-out path skips the upload flush, so unsynced entries are lost. The owner's installed APK was built 2 minutes after this change was merged, so it is probably affected. | `SyncManager.performUserLogout`, `onUserSignedOut` |
| P2 | Uploads that fail 3 times become FAILED. They are never retried and never shown to the user. | `PendingSyncDao`, `PendingSyncRepository` |
| P3 | Background sync does nothing (`localRepository` is only attached by the WebView). `onDestroy` calls `shutdown()`, which kills the sync scope until the process restarts. | `SyncWorker`, `MainActivity` |
| P4 | Deletes don't reach a device that was offline: download skips `deleted=true` documents. | `SyncManager` download |
| P5 | `syncPending` is never cleared after a successful upload. | `LocalRepository` |
| P6 | `fallbackToDestructiveMigration()` and `exportSchema=false`. | `ExpenseDatabase` |
| P7 | Restore copies database files with no schema check and no rollback. Restored rows are then overwritten by the cloud or never uploaded. | `RestoreManager` |
| P8 | Every backup lives in app-private storage, so it is lost on uninstall or when the phone is lost. Auto-backup keeps only the last 10 copies, taken at most once a minute, so good states rotate out fast. Pruning ignores corruption. | `BackupManager`, `BackupLifecycleManager` |
| P9 | Filters, search and "Monthly Balance" work on the loaded 30 rows only. The year filter is hard-coded to 2023–2026. | `app.js` |
| P10 | Chart.js and the fonts come from a CDN, so they break offline. | `index.html` |
| P11 | The required "Expense Type" field is hidden in a collapsed section, so saves fail without telling the user. | `index.html`, `app.js` |
| P12 | Money is stored as `Double`. | `TransactionEntity` |

### Facts the new app relies on
- **Legacy cloud data:** `users/{uid}/transactions/{id}`, with fields `id, ownerUid, deviceId, createdAt, updatedAt, version, syncStatus, amount (Double), type ("Debit"|"Credit"), category, note, deleted`.
- **`note` is a JSON string:** `{"notes": "...", "expenseType": "...", "paidTo": "..."}`.
  - `expenseType` is **free text** (placeholder "e.g. Cash, UPI"), so values vary.
  - `paidTo` is free text.
- **`createdAt`** = the chosen date plus the time of day when the entry was saved.
- **Old categories:** Groceries, Electricity, Water, Gas, Maintenance, Salary, Deposit, Medical, Rent, Miscellaneous.
- **Old CSV export** (`ExportHelper`): a summary block (export date, period, totals) followed by a table that includes expense type and paid-to columns.
- **Old app identity:** applicationId `com.example.expensetracker`, signed with the owner's personal key (CN=Aditya Khandagale, SHA-256 `899e28b0…01cf`). **That keystore is not on the laptop** and may be lost.

---

## 3. Approaches

| | Approach | Trade-off |
|---|---|---|
| **A (picked, owner)** | **Shared Kotlin core, new app installed side by side.** New Gradle modules: shared Kotlin Multiplatform core with Compose Multiplatform UI, plus an Android shell (and a Windows shell in release 2). New applicationId, installs next to the old app, imports from Firestore. The old app is uninstalled only after the owner has checked that the totals match. | Needs one Firebase-console step (register the new app ID). Works whether or not the old key is found. Never leaves only one copy of the data. |
| B | Same core, keep the old app ID and upgrade in place. | Impossible without the old keystore. If the upgrade misbehaves on the phone, the old app is already gone. |
| C | Android-only rebuild now, convert to shared Kotlin later. | Slightly faster start, but release 2 becomes a refactor instead of just adding Windows screens. |

Rejected outright: using Firestore's offline cache as the phone's only database. It makes file backups, restore and laptop offline mode hard.

---

## 4. Architecture

### 4.1 Modules (same repo)
- **`:shared`**: Kotlin Multiplatform, targets `androidTarget()` now and `jvm("desktop")` in release 2.
  - `commonMain` holds domain models, Room database and DAOs, repositories, sync engine, backup format, quick-add parser, import mappers, and **all Compose Multiplatform screens**.
  - Platform code (Firebase, file pickers, biometrics, widgets, notifications) sits behind interfaces in `commonMain` with `expect`/`actual` or injected implementations.
- **`:androidApp`**: the Android application module.
  - `MainActivity`, Firebase Android SDK implementations, Glance widget, Quick Settings tile, WorkManager workers, BiometricPrompt.
- **`:app` (old) stays untouched and buildable** until cutover is complete, then is deleted in its own PR. `:backend` is removed from `settings.gradle.kts` in the first PR (call). Its code stays in git history.

### 4.2 Libraries (call)
- Kotlin 2.2.x, Compose Multiplatform (JetBrains), Material 3 with dynamic colour on Android 12+.
- **Room KMP** (2.7+) with the bundled SQLite driver, so the same database code runs on Windows.
- Koin for dependency injection.
- kotlinx-serialization, kotlinx-datetime, kotlinx-coroutines.
- Navigation Compose (multiplatform).
- **Android only:**
  - Firebase Android SDK (BoM): Auth, Firestore, Crashlytics.
  - Google sign-in through **Credential Manager**, replacing the deprecated `GoogleSignIn`.
  - WorkManager, `androidx.biometric`, Jetpack Glance.
- Versions are whatever is current and stable when the plan is written. The build stays on AGP 9.x / JDK 21.

### 4.3 Money and time
- **Money is `Long` paise** everywhere: database, cloud and export.
- Display uses `en-IN` grouping (₹1,23,456.50).
- Legacy import converts with `round(amount * 100)`.
- Each entry stores `occurredAt` (epoch ms) and `occurredDate` (local `YYYY-MM-DD`, indexed). The date is what month, year and day grouping use.
- Totals and running balances are **always computed in SQL over the full table**, never from loaded rows.

---

## 5. Release 1 scope (Android)

### 5.1 Core (parity plus fixes)
- Add, edit and delete entries of three kinds: Expense, Income and Transfer between wallets.
- The home list is grouped by day with sticky headers and paged.
- Search, and filters by month, any year, category, wallet, tag, kind and member, all over the full database.
- Summary on Home:
  - in-hand balance across all wallets;
  - spent and added this month;
  - per-wallet balances;
  - the top budget bar.
- Insights:
  - any month or year, swipe between months;
  - six-month bar chart and category donut;
  - plain-language changes vs last month ("Groceries up 18% vs November");
  - month-end forecast at the current pace.
  - **Charts are drawn in Compose (Canvas). No chart library from the web.**
- CSV export for Excel, with proper quoting of every field.

### 5.2 Data safety (§7 and §8 give detail)
- Sign-out never deletes data.
- Failed syncs retry and are visible.
- Deletes propagate.
- Restores stick.
- Backups go off the phone.
- Schema migrations are tested.

### 5.3 Add-ons (owner picked all of these)
1. **Off-phone backup export and import**, as a password-protected file (§8).
2. **Recurring entries:** monthly or weekly rules (rent, salary, bills).
   - Each rule has a mode: "add automatically" or "ask me".
   - Entries are created by a daily worker with idempotent IDs (`ruleId:period`), so the same period is never added twice.
3. **Monthly budgets per category**, with a progress bar and local notifications at 80% and 100%.
4. **Your own categories and payment methods.**
   - Categories have a name, an emoji and a kind (expense / income / both), and can be reordered and archived.
   - **Payment methods are wallets** (call): Cash, Bank, UPI, Card, plus any the user adds. Each has a balance and can take part in transfers.
5. **Undo delete:** a 5-second snackbar, plus a **Recently deleted** list kept for 30 days.
6. **Home-screen widget** (Glance) showing the balance and a + button; a **Quick Settings tile**; and an app shortcut. Each opens the add sheet.
7. **Fingerprint / device-credential app lock**, optional, locking after 1 minute in the background by default.
8. **Wallets and transfers** (as in 4).
9. **Tags:** free-form `#tags` on entries, filterable.
10. **Shared household:** see §6.
11. **Smart quick-add:** a "type it" line ("groceries 845 upi dmart") parsed on the device.
    - A number becomes the amount. Wallet names and aliases become the wallet (`upi, gpay, phonepe, paytm → UPI`). Category names and aliases become the category.
    - The rest becomes the payee. Words such as "salary", "received" or "got" switch the kind to income.
    - It learns payee → category from past entries.
    - Fully unit-tested, with no network or AI service.
12. **Password-protected backup** (part of 1).

### 5.4 Supporting features (call, agreed in conversation)
- **Data health screen** (replaces Database Center):
  - phone vs cloud entry counts, last sync time, last off-phone backup;
  - unsynced and failed entries, with the error and a **Retry** button;
  - export backup, restore from file, restore points on this phone, export CSV.
- **Crash reporting** with Firebase Crashlytics, which is free.
- **Update check** against the public GitHub repo's releases API. It shows "Version X is available" and opens the APK download. No auto-install.

### 5.5 Release 2 (not designed in detail here)
- The Windows app, which reuses `:shared`. How Windows reaches Firestore (REST plus a desktop OAuth loopback flow, or a multiplatform Firebase SDK) is decided in release 2. **Release 1 must keep cloud access behind the `CloudStore` interface (§7.1) so this choice stays open.**
- Household activity feed and per-person spending.
- On-device receipt scan (ML Kit text recognition), auto-categorise rules, and bank CSV import on the laptop.
- Year in review.

---

## 6. Shared household

- **One household per account (call).**
  - On first sign-in, the app creates the user's household ("Aditya's home", editable).
  - The legacy import goes into it.
- **Invite:** the owner taps "Invite". The app creates a 6-character code that is valid for 48 hours and shows it with a share button. The other person signs in with Google, enters the code and joins.
  - A user who already has their own (empty) household is moved into the new one.
  - If their household has entries, they are asked to export or merge first. Merge copies their entries into the joined household.
- **Roles:**
  - Owner: invite, remove members, rename. **There is no "delete household data" action in release 1 (call).** It would be the one path that removes data for everyone, which goes against the anti-goals.
  - Member: add, edit and delete entries; manage categories, wallets, budgets and recurring rules.
  - (call): members can edit and delete anyone's entries. Every entry records who created it and who last edited it.
- Every entry shows the creator's coloured initial (as in the mockups).
- **Leaving a household** keeps a local export file of its data for the person leaving. Nothing is removed from the cloud for the others.

### 6.1 Firestore layout (new)
```
users/{uid}                    { displayName, householdId, createdAt }
households/{hid}               { name, ownerUid, members: { uid: {name, colour, role, joinedAt} }, createdAt }
households/{hid}/entries/{id}
households/{hid}/wallets/{id}
households/{hid}/categories/{id}
households/{hid}/tags/{id}
households/{hid}/budgets/{id}
households/{hid}/recurring/{id}
invites/{code}                 { hid, createdBy, expiresAt }
```
- Every synced document carries `updatedAt` (server timestamp), `editedAt` (client time of the edit), `editedBy` (uid), `deletedAt` (null or a timestamp) and `schema` (int).
- **Security rules:**
  - Read and write under `households/{hid}` only if `request.auth.uid in get(households/{hid}).data.members`.
  - Joining is allowed only when the write adds exactly the caller's own uid and a matching unexpired `invites/{code}` exists.
  - The rules are tested with the Firebase emulator.
- **Legacy `users/{uid}/transactions` is never written or deleted by the new app.** It is read-only, for import.
- Free-tier check: the owner's household is a few thousand entries. Incremental sync (§7) keeps daily reads far below the Spark limit of 50k/day.

---

## 7. Local database and sync

### 7.1 Local database (Room, `exportSchema = true`)
- **Tables:** `entries`, `wallets`, `categories`, `tags`, `entry_tags`, `budgets`, `recurring_rules`, `members`, `household`, `sync_state` (cursors, last sync, last backup), `entry_history`, `sync_failures`.
- Every synced table has these sync columns:
  - `id` (UUID string)
  - `editedAt`
  - `editedBy`
  - `deletedAt`
  - `dirty` (Boolean: has local changes not yet confirmed by the cloud)
  - `serverUpdatedAt` (nullable)
- `entries` also has:
  - `kind`
  - `amountPaise`
  - `walletId`
  - `toWalletId` (transfers)
  - `categoryId`
  - `payee`
  - `note`
  - `occurredAt`
  - `occurredDate`
  - `createdBy`
  - `createdAt`
  - `recurringRuleId`
  - `legacyPaymentText` (the original free-text "Expense Type", kept so nothing from import is lost)
- **`entry_history`:** before any row is overwritten (local edit, remote change winning, restore) or deleted, its previous version is copied here. This is the safety net behind undo, conflict recovery and "what changed".
  - Kept for 90 days (call).
- **One database file per signed-in account** (`houseledger-{uid}.db`). Switching accounts switches files. **Signing out closes the database and deletes nothing.**
- **Migrations:**
  - Every schema change ships a `Migration` and an instrumented migration test against the exported schema JSON.
  - A snapshot (§8.1) is taken before any migration runs.
  - There is no destructive fallback. If a migration fails, the app opens a recovery screen offering restore-point and export options instead of starting empty.

### 7.2 Sync engine (in `:shared`, app-scoped singleton, no Activity coupling)
- **Push:** every row with `dirty = true` is sent.
  - Writes go through a Firestore transaction. It reads the remote document; if the remote `editedAt` is newer than the local `editedAt`, the remote wins (§7.3). Otherwise it writes the local version with `updatedAt = serverTimestamp()`.
  - On success, `dirty = false` and `serverUpdatedAt` is set.
- **Failures:** each failed push is recorded in `sync_failures` (row id, error, attempt count, last attempt) and retried with backoff (30 s, 2 m, 10 m, 1 h, then hourly).
  - **Nothing is ever given up on silently.** Failures show in Data health with Retry.
- **Pull:** a query on `updatedAt > cursor - 5 minutes` per collection.
  - The overlap covers server-timestamp lag. Upserts are idempotent.
  - **Pull includes tombstones** (`deletedAt != null`), so deletes reach every device.
- **When it runs:**
  - Snapshot listeners on the household's collections while the app is in the foreground.
  - An expedited one-time WorkManager job after each local change (network required).
  - A periodic job every 15 minutes, and on app start.
  - All three call the same engine.
- **Deletes are soft:** `deletedAt` is set and synced. Recently deleted shows 30 days of them, and "Restore" clears `deletedAt` (a normal edit). Tombstones are never hard-deleted from the cloud in release 1 (they are tiny).

### 7.3 Conflicts (call)
- Last writer wins per document, by `editedAt` (client clock of the edit), with `editedBy` uid as the tiebreak.
- The losing version is kept in `entry_history`, so a lost edit can always be recovered from Data health → History.
- The per-row `version` counter of the old app is dropped.

### 7.4 Sign-out and account removal
- **Sign-out:** closes the database, stops sync, keeps all data on the phone. Signing back in reopens it and pushes anything still dirty.
- **"Remove this account's data from this phone"** is a separate, explicit action in Settings. It is blocked while any row is dirty. It requires an off-phone backup made in the last 24 hours (or offers to make one), then asks for confirmation.

---

## 8. Backup and restore

### 8.1 Restore points (on the phone)
- Made with SQLite `VACUUM INTO`, which gives a consistent single file with no WAL juggling.
- **When:**
  - once a day (first app open, or the daily worker);
  - before every restore, import, migration and "remove data" action.
- **Retention (call):** 7 daily, 4 weekly, 12 monthly, plus up to 10 "before X" points kept 30 days.
  - Each point is integrity-checked after it is written.
  - The newest *healthy* point is never pruned.
  - A corrupt point is flagged and shown, never counted as a good one.

### 8.2 Off-phone backup file (`.hlbackup`)
- **Format:**
  - The content is a zip with `manifest.json` (format version, schema version, app version, household id, created at, per-table row counts, SHA-256 of each part) and one JSON file per table.
  - It is encrypted with **AES-256-GCM** using a random data key. The file header holds two wrapped copies of that key:
    - one derived from the user's **password** (PBKDF2-HMAC-SHA256, 310k iterations, random salt);
    - one derived from a **recovery key** (24 characters, generated once at the first export).
  - The app shows the recovery key once and asks the owner to store it with the signing keystore (§9.1). Either one opens any backup (call), so a forgotten password doesn't make every backup useless.
  - The format is platform-neutral, so the Windows app reads the same files.
- **Export:** through the Android file picker (Downloads, Google Drive or a pendrive).
- **Optional weekly automatic export** to a folder the user picks once (persisted file permission). It uses a password stored in Android Keystore-encrypted preferences, set up once.
- **Reminder:** if the last off-phone backup is more than 7 days old, Home shows a gentle banner.
- **Restore from a file or a restore point:**
  1. Take a "before restore" point.
  2. Decrypt and verify the checksums. Reject anything with a newer schema than the app understands.
  3. Load it into a temporary database and show a preview: counts, date range, totals.
  4. The user chooses:
     - **Merge** (default): add missing rows, and replace rows whose backup version is newer.
     - **Replace**: also soft-delete rows absent from the backup (they stay recoverable in Recently deleted).
  5. Write the chosen rows as **new local edits** (`editedAt = now`, `dirty = true`), so they win and upload. **This is what makes a restore stick in a synced world.**
- **Android Auto Backup** stays enabled for the database files, as an extra layer.

### 8.3 CSV
- **Export:** all fields quoted, with the date range chosen by the user.
- **Import:** reads the new format, and also the old app's CSV (skipping the summary block, then mapping the columns as in §9.2) for migration gaps.
  - Deduplicated by (date, amount, category, payee).

---

## 9. Migration from the old app

### 9.1 New identity (owner chose side-by-side; details are calls)
- applicationId **`com.aditya.houseledger`**. App label **HouseLedger**, ending the SpendBook / Household Ledger / ExpenseTracker mix.
- **New release keystore**, created at the start of the project.
  - The planner must include a step where the owner stores it, with its passwords, **in at least two places off the laptop** (Google Drive and a pendrive).
  - Losing it again would block updates.
- The new app is registered in the **same Firebase project**, with the new key's SHA-1 and SHA-256 (owner does this in the console, guided).
- `google-services.json` is gitignored from now on. The repo is public. The file isn't a secret in itself, but it doesn't belong in a public repo. The same goes for `local.properties`. The plan includes removing both from tracking.

### 9.2 Import from legacy Firestore (first sign-in, or "Re-import" in Data health)
- **Read source:** read all of `users/{uid}/transactions`, **including** `deleted == true`.
  - On the first import, deleted rows are skipped.
  - On a re-import, a deleted legacy row becomes a tombstone in the new app (subject to the rule below).
- **Entry ID:** the new entry keeps the legacy `id`, so re-running the import updates instead of duplicating.
  - The owner can keep using the old app during the side-by-side period and re-import.
- **Re-import clashes (call), same rule as §7.3:**
  - An imported row gets `editedAt` = the legacy `updatedAt`.
  - If the new app's copy has a newer `editedAt` (it was edited in the new app after the old one), the new app's copy is kept and the legacy version goes to `entry_history`.
  - The re-import summary lists every clash, so nothing changes silently.
- **Amount:** `amount` → `round(amount * 100)` paise.
- **Kind:** `type` Debit → Expense, Credit → Income.
- **Category:** the name is matched case-insensitively to a category, which is created with a default emoji if missing. The 10 old categories get preset emojis.
- **Note field:** `note` is parsed as JSON.
  - `notes` → `note`, and `paidTo` → `payee`.
  - If `note` isn't valid JSON, the whole string goes into `note`.
  - `expenseType` → wallet by alias: cash → Cash; upi / gpay / phonepe / paytm → UPI; card / debit / credit → Card; bank / neft / imps / transfer → Bank.
  - Unmatched values go to a wallet named **"Other"**, and the original text is always kept in `legacyPaymentText`.
  - The import summary lists unmatched values, so the user can map each one to a wallet in one tap.
- **Date:** `createdAt` → `occurredAt` and `occurredDate` (local time zone).
- **Income with no payment method:** imported Income whose `expenseType` is blank goes to **Bank**. Expenses with a blank method go to **Cash** (call). Both appear in the import summary and can be changed in bulk.
- **Opening balances and real wallet balances (call):**
  - Wallets have an `openingBalancePaise` column (default 0).
  - After the import, the Compare screen (§9.3) compares the **all-wallets** balance with the old app's balance. That match is the migration check.
  - Then an optional step, "Set what's actually in each wallet today", asks for today's real Cash, Bank and UPI amounts. For each wallet it creates a **Balance adjustment** entry (a fourth entry kind, excluded from spending and income totals and from Insights) for the difference.
  - Per-wallet balances are then real from that day on, and the adjustment entries are visible and editable.
- **Rows written:** imported rows are written `dirty = true`, so they upload to the household. `createdBy` = the importing user.

### 9.3 Cutover checklist (shown in the app as "Switching from the old app")
1. In the old app, open Database Center and tap Sync Now. Check that nothing is pending.
2. In the old app, export CSV and save it off the phone.
3. **Do not sign out of the old app.** It deletes local data on sign-out (P1).
4. Install the new app, sign in, let it import.
5. The "Compare" screen shows the new app's entry count, total added, total spent and balance, so the owner can compare them with the old app's numbers.
6. If anything is missing, import the old CSV (deduplicated).
7. After a period the owner chooses, uninstall the old app. The new app never removes legacy cloud data.

---

## 10. UI and UX (owner approved the mockups)

Mockups: `docs/superpowers/specs/mockups/` (`visual-style.html`, `add-entry.html`, `screens-overview.html`).

### Themes and layout
- **Themes (owner):**
  - **Light = style A** (calm, soft tinted cards, gradient balance card).
  - **Dark = style B** (pure black AMOLED, glowing green money, glowing budget bar).
  - Follows the system setting, with a manual switch. Dynamic colour (Android 12+) may tint the light theme's accent; the dark theme keeps its green identity (call).
- **Navigation (call):** bottom bar Home · Insights · **+** · Budgets · More.
  - More holds: wallets, categories, tags, recurring, household, Data health, backup, settings, app lock and about/update.

### Add entry (owner)
- A bottom sheet with a number pad first. From top to bottom:
  1. a "type it" line;
  2. Expense / Income / Transfer switch;
  3. big amount with its own number pad;
  4. category chips (most used first, "+ more");
  5. wallet chips;
  6. **an always-visible Note / description field**;
  7. date, payee and #tag chips;
  8. Save button showing the amount.
- Only the amount and a category are required (wallet defaults to the last used).
- Errors show inline, next to the field. Swipe down to cancel, with a confirm if anything was entered.

### Home
- Greeting and household avatars, with a live sync dot (green synced, amber pending, red failed, which opens Data health).
- Balance card, wallet chips and the top budget bar.
- Day-grouped list with day totals.
- Swipe left to delete (with undo), swipe right to edit, tap to view.

### Motion ("alive")
- The balance counts up and down when it changes.
- The sheet springs up. Chips pop on select.
- List items slide in on first load.
- Bars and the donut grow in. The budget bar fills.
- The Data health ring pulses when all is safe.
- Light haptics on number-pad keys, save and delete.
- Shared-element transitions from a list row to its detail.
- Everything respects the system "remove animations" setting.

### Accessibility and empty states
- TalkBack labels on all controls, 48 dp touch targets, contrast AA in both themes.
- Empty states for a new household, an empty month and no budgets.

---

## 11. Testing

- **Unit (commonMain):**
  - money formatting and parsing;
  - quick-add parser (table of real phrases);
  - legacy import mapper (including bad JSON and odd `expenseType` values);
  - conflict resolution;
  - retention pruning;
  - recurring materialisation (no duplicates across reruns or month ends);
  - budget thresholds;
  - backup encode, encrypt, decrypt and decode round trip, plus tamper detection.
- **Sync engine** against a fake `CloudStore`:
  - offline edits, then reconnect;
  - remote delete while offline;
  - push failure, retry and surfacing;
  - sign-out with dirty rows;
  - restore → upload.
- **Room migration tests** for every schema version (instrumented).
- **Firestore security rules** tested in the Firebase emulator, including the join-by-invite rule and non-member denial.
- **Manual pre-cutover run on the owner's phone:** import → compare screen → backup export → restore on a second install.

## 12. Delivery

- Work happens on a branch, one PR per meaningful step. Nothing is pushed or merged without the owner saying so.
- **Before any code touches data paths,** the owner exports a CSV from the old app, and a copy of the legacy Firestore data is exported to a file kept off the phone.
- Release 1 is versioned `2.0.0`, published as a GitHub release APK that the update check can see.
- **Current users (owner):** only the owner, on one phone. So:
  - the cutover covers one device;
  - every legacy entry is credited to the owner;
  - the household data model and security rules must exist from schema version 1, but the invite and join screens can come late in the build order.
- **Assume real data from the first install (call).** The first build the owner installs fixes Room schema version 1 and the Firestore document shape. From then on, every change needs a migration and a test.
- **Build order (call):** data-safety pieces before convenience features. That means data model, restore points, sign-out safety, sync with failure surfacing, legacy import, the Compare screen and the backup file come first; widgets, quick-add and polish come later.
- **Security rules (call):** the current rules exist only in the Firebase console. They are copied into the repo (`firestore.rules`) with the owner at the start. The new rules must keep the old app's `users/{uid}/transactions` access working during the side-by-side period.
- **Legacy data dump (call):** Firestore's managed export needs the paid plan, so the §12 pre-step uses a small read-only dump tool that writes the legacy collection to a JSON file.

## 13. Left to the builder

- Exact library versions; package layout inside `:shared`.
- Exact animation timings, colour values (taken from the mockups) and icon set.
- Paging approach for the list.
- Exact WorkManager constraints and backoff implementation.
- How screens are split into ViewModels/state holders.
- Emoji defaults for categories.
