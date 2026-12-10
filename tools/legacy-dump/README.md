# Legacy Firestore dump

Makes a JSON safety copy of the old app's transactions (`users/<uid>/transactions`) before the new app imports them.

## This tool is read-only

It only calls `.get()`. It never writes to or deletes from Firestore, and it must stay that way: the legacy
collection is the user's only original copy, and the new app treats it as read-only.

## Get a service-account key

1. Firebase console, Project settings, Service accounts.
2. Generate new private key and save it as `tools/legacy-dump/service-account.json` (gitignored),
   or point `GOOGLE_APPLICATION_CREDENTIALS` at the file.
3. Delete the key as soon as the dump is done.

## Run

```
cd tools/legacy-dump
npm install
node dump.mjs <uid>
```

Output: `exports/legacy-firestore-<uid>-<yyyymmdd>.json` at the repo root (gitignored), written atomically.
Shape: `{ uid, exportedAt, count, transactions: [...] }`; every field of every doc is kept, deleted ones included,
Firestore timestamps become epoch milliseconds.
The Firestore doc id is always `id`; if a doc's own data has a different `id` field, it is kept as `dataId`.

## Test

```
npm test
```
