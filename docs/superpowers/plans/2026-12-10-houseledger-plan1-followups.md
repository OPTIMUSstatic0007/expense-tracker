# HouseLedger Plan 1 (data core): follow-ups

Plan 1 finished on 10 Dec 2026 (branch `feature/native-rewrite`, head after the final fix wave `08e22bc`).
Every task passed a spec + quality review, and the final whole-branch review passed after one fix wave.
This file keeps what the reviews deferred, so the next plans can pick it up. Triage is the final reviewer's,
adjusted where the fix wave already closed an item.

## Decisions the owner should know about

- **Restore modes (owner decision, 10 Dec).** MERGE treats a locally deleted row as present: it comes back only if the
  backup copy was edited after the delete. REPLACE is a full rollback: every row alive in the backup comes back, and
  rows the backup lacks are soft-deleted. `RestoreResult.revived` and `RestorePreview.entriesToRevive` (per mode) let
  Plan 3 show "N deleted entries will come back" before confirming.
- **Old-app CSV amounts with float noise are rejected, not rounded.** The old `ExportHelper` writes
  `BigDecimal.valueOf(amount).toPlainString()` (`845.0`, `19.99`), so real exports parse. A rejected row is listed in
  `rowsRejected`.
- **Old-app CSV does not escape quotes inside Paid To.** Such a row imports with the right amount, but the payee keeps
  stray quote characters.
- **PBKDF2 iterations stay at 310k** as the spec fixes it (OWASP now suggests 600k). Owner's call.

## Before the first release

- Plan 3 must offer "restore from backup" **before** `HouseholdBootstrap.ensure()` runs, or add an escape hatch:
  adopt the backup's household when the local one is still empty apart from the defaults. Otherwise restoring your own
  backup onto a fresh install fails with "different household".
- Decide the rounding of exact .5 ties in `legacyRupeesToPaise` (`kotlin.math.round` rounds half to even; `roundToLong`
  rounds half up) and document it. Only amounts with 3+ decimals are affected.
- Enforce a production floor on KDF iterations when **reading** a backup (today any value in `1..MAX` is accepted).
- Codec: when the password slot's key derivation throws, it reports `WrongSecret` without trying the recovery slot.
  Low risk (recovery keys are ASCII).
- `RestoreResult` should carry the health of the "before restore" point so the UI can warn if the safety copy failed
  its integrity check.
- Fix the plan's check `grep -rn fallbackToDestructive shared androidApp`: it matches binary build outputs. Use
  `git grep -n fallbackToDestructive -- shared androidApp`.

## Plan 2 (sign-in and sync)

- Make the restore-point vacuum lambda `suspend` (today it uses `runBlocking`), or make `RestorePoints.create` refuse
  to run inside `writeTx`. Do this early, before more callers appear: a call inside a Room transaction can deadlock.
- `EntryRepository` is a Koin factory that resolves the household id with `runBlocking` at resolve time ("" before a
  household exists). Make the household id lazy, and never resolve it on the main thread or before `ensure()`/restore.
- `LegacyImporter` sets `createdBy = ownerUid`; spec §9.2 says "the importing user". Pass the signed-in uid.
- `HouseholdBootstrap.ensure()` returns the first household regardless of membership.
- `EntryRepository.add()` with an existing id overwrites a live entry and resets `serverUpdatedAt` to null. Fix when the
  sync engine defines what `serverUpdatedAt == null` means.
- `softDelete` of an already-deleted entry and `undoDelete` of a live one still write (restart the 30-day window, add
  history, mark dirty).
- Revived restore rows push to the household after sync exists; the per-mode revive counts above are the guard.

## Plan 3 (screens)

- Before the search screen: add a test that runs the `tagIds` search filter (raw-query subquery, errors only show at
  runtime).
- Before the restore UI: recovery key not validated on encode; decoded secret copied into a String; normalization
  strips only spaces and dashes.
- `observeRecentlyDeleted` fixes its cutoff when the Flow is created, so a long-lived collector never ages items out.
- Import summary: `clashes` is a plain id list with no reason (field clash vs delete clash).
- Pre-migration snapshots (`restore_points/<uid>/pre-migration/`) have no retention yet.
- `LIKE` search is ASCII-only case-insensitive (Devanagari payees).

## Plan 4 (wallets, tags)

- Tags are exported as `#a #b` and split on spaces, so a tag name with a space is lossy. Forbid or normalise spaces in
  tag names, or change the format.
- Soft-deleted wallets' opening balances still count in the total.

## Import edge cases (later)

- Legacy import: a blank legacy `category` creates a category with an empty name (the CSV importer rejects blank
  categories); a deleted legacy row inserted as a tombstone still creates a live category.
- Legacy re-import: a deleted legacy row with a bad amount or type is rejected instead of tombstoning the local row.
- `remapPaymentText` filters `getAll()` in memory and also touches tombstoned entries.
- A clash snapshot for a row whose legacy category is new carries `categoryId = null`.
- CSV import: a rejected row can leave a created category, tag or Other wallet behind (create after the amount check).
- CSV codec: an unterminated quote swallows the rest of the file; a lone `\r` inside quotes does not advance the line
  counter.
- CSV `Time` column is minute precision; `CsvImporter.zone` and `EntryRepository.zone` are separate sources.
- REPLACE keeps the MERGE rule for live rows: a live local row edited after the backup is kept. Decide whether
  "full rollback" should also overwrite those.

## Restore points and backup files (later)

- `integrityOk`/`userVersion` open the file read-write with create, so a missing file reports as a healthy empty DB.
- Orphan `.tmp`/`.db` files from a crash are never swept; `snapshotOf`'s temp copy is not swept, not under the lock,
  and its cleanup is untested.
- Index rebuild: `integrityOk` throwing aborts the rebuild.
- `snapshotOf` picks the household id with a different tie-break than `HouseholdDao.firstId`.

## Test hygiene (later)

- Task 3: in-memory test DB duplicates `configured()`; no upsert-in-place or JSON round-trip test of `EntryEntity`;
  `schemaJsonExported` can't detect a stale `1.json`.
- Task 4: untested paths (keepEditedAt keeps editedBy, update/undo on a missing id, mid-method rollback); a wrong
  timestamp comment.
- Task 6: retention tests don't pin rules 1 and 2; `assert()` instead of `assertTrue`; WAL premise not asserted; no
  tests for integrity-failed or index-write-failed paths or a near-midnight daily point.
- Task 7: `headerIsCoveredByAad` relies on key order in the slot JSON.
- Task 8: entry_tags replace/clear on a replaced entry only tested indirectly; `failedPointLeavesDatabaseUntouched`
  compares only entries and history; the mid-apply test depends on the clock-call count; `serverUpdatedAt` assertion
  can't tell local from backup.
- Task 9: no tests for a tombstoned Id revived by new-format re-import, a duplicate Id in one file, or a blank Id.
- Task 10: reject path untested for `Infinity` and `0.0`.
- Task 11: the real `HouseLedgerApp.onCreate` runs in the instrumented test process (opens the real DB, makes a real
  daily point, enqueues real work). Consider a test Application or runner.

## Code tidy (whenever)

- `RestoreEngine`: duplicated insert/overwrite predicate, `mine!!`, the `beforeRestorePointId = ""` placeholder.
- `CsvImporter`: `catch (e: Exception)` + rethrow could be `catch (e: IllegalArgumentException)`.
- Unused imports and wildcards in entity files and tests; unused `kotlinx-coroutines-test` androidTest dependency;
  inline app-start `CoroutineScope` is not injectable; duplicate build-catalog entry.
- `DatabaseFactory` (Android) should keep `context.applicationContext` (no effect today, Koin passes the Application).

## Noted, no action

- KSP 2.3.4 now also processes the old `:app` module's Room 2.6.1. It builds.
- `google-services.json` and `local.properties` remain in git history (spec §9.1: not secret).

## Closed by the final fix wave

Auto Backup excludes `restore_points/`; newer backup formats report `NewerFormat`; key slots capped at 4; empty or
invalid secrets report `WrongSecret`; fixed cross-platform backup test vector decoded on desktop and Android (UTF-8
password bytes confirmed); CSV formula-injection guard; new-format CSV header tolerates trailing blank cells; TRANSFER
with a blank destination is rejected; `jvmSharedMain` compiled into Android through the source-set hierarchy; a test
fixture in the real old-app CSV format.
