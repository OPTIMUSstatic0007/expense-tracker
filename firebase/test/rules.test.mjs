import { test, before, after, beforeEach } from 'node:test';
import { readFileSync } from 'node:fs';
import { initializeTestEnvironment, assertFails, assertSucceeds } from '@firebase/rules-unit-testing';
import { doc, getDoc, setDoc, updateDoc, deleteDoc, getDocs, collection, serverTimestamp, Timestamp, deleteField, setLogLevel } from 'firebase/firestore';

setLogLevel('silent');

let env;
const HID = 'h1';
const OWNER = 'owner1', MEMBER = 'member1', OTHER = 'other1', NEWBIE = 'newbie1';

before(async () => {
  const [host, port] = (process.env.FIRESTORE_EMULATOR_HOST || '127.0.0.1:8885').split(':');
  env = await initializeTestEnvironment({
    projectId: 'expensetrackercloud-10376',
    firestore: { rules: readFileSync(new URL('../firestore.rules', import.meta.url), 'utf8'), host, port: Number(port) },
  });
});
after(async () => { await env.cleanup(); });

const member = (name, role) => ({ name, colour: 4278190080, role, joinedAt: 1700000000000 });
const household = (extra = {}) => ({
  name: 'Home', ownerUid: OWNER, createdAt: 1700000000000,
  members: { [OWNER]: member('Owner', 'OWNER'), [MEMBER]: member('Member', 'MEMBER') },
  ...extra,
});
const entryFields = (extra = {}) => ({
  kind: 'EXPENSE', amountPaise: 12000, walletId: 'w1', editedAt: 1700000000000, editedBy: OWNER,
  deletedAt: null, schema: 1, updatedAt: serverTimestamp(), ...extra,
});
const future = (ms) => Timestamp.fromMillis(Date.now() + ms);

beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await setDoc(doc(db, 'households', HID), household());
    await setDoc(doc(db, 'households', HID, 'entries', 'e1'), {
      kind: 'EXPENSE', amountPaise: 100, editedAt: 1, editedBy: OWNER, deletedAt: null, schema: 1, updatedAt: Timestamp.now(),
    });
  });
});

const dbOf = (uid) => env.authenticatedContext(uid).firestore();

// ---- legacy (old app) ----
test('legacyOwnerCanReadAndWriteOwnTransactions', async () => {
  const db = dbOf(OWNER);
  await assertSucceeds(setDoc(doc(db, 'users', OWNER, 'transactions', 't1'), { amount: 5 }));
  await assertSucceeds(getDoc(doc(db, 'users', OWNER, 'transactions', 't1')));
  await assertSucceeds(deleteDoc(doc(db, 'users', OWNER, 'transactions', 't1')));
  await assertSucceeds(setDoc(doc(db, 'users', OWNER), { displayName: 'A' }));
  await assertSucceeds(getDoc(doc(db, 'users', OWNER)));
});

test('legacyOtherUserDenied', async () => {
  await env.withSecurityRulesDisabled(async (ctx) => {
    await setDoc(doc(ctx.firestore(), 'users', OWNER, 'transactions', 't1'), { amount: 5 });
  });
  const db = dbOf(OTHER);
  await assertFails(getDoc(doc(db, 'users', OWNER, 'transactions', 't1')));
  await assertFails(setDoc(doc(db, 'users', OWNER, 'transactions', 't2'), { amount: 1 }));
  await assertFails(getDoc(doc(db, 'users', OWNER)));
  await assertFails(setDoc(doc(db, 'users', OWNER), { displayName: 'x' }));
  const anon = env.unauthenticatedContext().firestore();
  await assertFails(getDoc(doc(anon, 'users', OWNER, 'transactions', 't1')));
});

test('legacyMetadataOwnerOnly', async () => {
  const path = ['users', OWNER, 'metadata', 'sync'];
  await assertSucceeds(setDoc(doc(dbOf(OWNER), ...path), { lastSync: 1 }));
  await assertSucceeds(getDoc(doc(dbOf(OWNER), ...path)));
  await assertFails(getDoc(doc(dbOf(OTHER), ...path)));
  await assertFails(setDoc(doc(dbOf(OTHER), ...path), { lastSync: 2 }));
});

// ---- household create ----
test('ownerCreatesHousehold', async () => {
  const db = dbOf('creator1');
  await assertSucceeds(setDoc(doc(db, 'households', 'new1'), {
    name: 'Mine', ownerUid: 'creator1', createdAt: 1, members: { creator1: member('C', 'OWNER') },
  }));
});

test('createWithOtherOwnerDenied', async () => {
  const db = dbOf('creator1');
  await assertFails(setDoc(doc(db, 'households', 'new1'), {
    name: 'Mine', ownerUid: OTHER, createdAt: 1, members: { creator1: member('C', 'OWNER') },
  }));
});

test('createWithExtraMemberDenied', async () => {
  const db = dbOf('creator1');
  await assertFails(setDoc(doc(db, 'households', 'new1'), {
    name: 'Mine', ownerUid: 'creator1', createdAt: 1,
    members: { creator1: member('C', 'OWNER'), [OTHER]: member('O', 'MEMBER') },
  }));
});

// ---- household read/update ----
test('memberReadsHouseholdNonMemberDenied', async () => {
  await assertSucceeds(getDoc(doc(dbOf(MEMBER), 'households', HID)));
  await assertFails(getDoc(doc(dbOf(OTHER), 'households', HID)));
});

test('memberUpdatesNameButNotMembers', async () => {
  const ref = doc(dbOf(MEMBER), 'households', HID);
  await assertSucceeds(updateDoc(ref, { name: 'Renamed' }));
  await assertFails(updateDoc(ref, { [`members.${MEMBER}.role`]: 'OWNER' }));
  await assertFails(updateDoc(ref, { [`members.${OWNER}`]: deleteField() }));
});

test('ownerChangesMembers', async () => {
  const ref = doc(dbOf(OWNER), 'households', HID);
  await assertSucceeds(updateDoc(ref, { [`members.${MEMBER}`]: deleteField() }));
});

// ---- entries ----
test('memberReadsAndWritesEntries', async () => {
  const db = dbOf(MEMBER);
  await assertSucceeds(getDoc(doc(db, 'households', HID, 'entries', 'e1')));
  await assertSucceeds(getDocs(collection(db, 'households', HID, 'entries')));
  await assertSucceeds(setDoc(doc(db, 'households', HID, 'entries', 'e2'), entryFields({ editedBy: MEMBER })));
  await assertSucceeds(setDoc(doc(db, 'households', HID, 'wallets', 'w1'), entryFields({ editedBy: MEMBER })));
});

test('nonMemberDenied', async () => {
  const db = dbOf(OTHER);
  await assertFails(getDoc(doc(db, 'households', HID, 'entries', 'e1')));
  await assertFails(setDoc(doc(db, 'households', HID, 'entries', 'e2'), entryFields({ editedBy: OTHER })));
});

test('writeWithNonMemberEditedByDenied', async () => {
  const db = dbOf(MEMBER);
  await assertFails(setDoc(doc(db, 'households', HID, 'entries', 'e2'), entryFields({ editedBy: OTHER })));
});

test('writeWithOtherMemberEditedByAllowed', async () => {
  const db = dbOf(MEMBER);
  await assertSucceeds(setDoc(doc(db, 'households', HID, 'entries', 'e2'), entryFields({ editedBy: OWNER })));
});

test('writeWithClientUpdatedAtDenied', async () => {
  const db = dbOf(MEMBER);
  await assertFails(setDoc(doc(db, 'households', HID, 'entries', 'e2'),
    entryFields({ editedBy: MEMBER, updatedAt: Timestamp.fromMillis(Date.now() - 86400000) })));
});

test('writeWithNonIntSchemaDenied', async () => {
  const db = dbOf(MEMBER);
  await assertFails(setDoc(doc(db, 'households', HID, 'entries', 'e2'), entryFields({ editedBy: MEMBER, schema: 'one' })));
});

test('hardDeleteDenied', async () => {
  const db = dbOf(OWNER);
  await assertFails(deleteDoc(doc(db, 'households', HID, 'entries', 'e1')));
});

// ---- join ----
async function seedInvite(code, extra = {}) {
  await env.withSecurityRulesDisabled(async (ctx) => {
    await setDoc(doc(ctx.firestore(), 'invites', code), {
      hid: HID, createdBy: OWNER, expiresAt: future(3600_000), ...extra,
    });
  });
}
const joinUpdate = (uid, role, code, extraMembers = {}) => ({
  [`members.${uid}`]: { ...member('New', role), ...(code ? { joinCode: code } : {}) },
  ...Object.fromEntries(Object.entries(extraMembers).map(([k, v]) => [`members.${k}`, v])),
});

test('joinWithValidInviteAllowed', async () => {
  await seedInvite('code1');
  await assertSucceeds(updateDoc(doc(dbOf(NEWBIE), 'households', HID), joinUpdate(NEWBIE, 'MEMBER', 'code1')));
});

test('joinWithExpiredInviteDenied', async () => {
  await seedInvite('old1', { expiresAt: Timestamp.fromMillis(Date.now() - 1000) });
  await assertFails(updateDoc(doc(dbOf(NEWBIE), 'households', HID), joinUpdate(NEWBIE, 'MEMBER', 'old1')));
});

test('joinAddingSomeoneElseDenied', async () => {
  await seedInvite('code1');
  await assertFails(updateDoc(doc(dbOf(NEWBIE), 'households', HID), joinUpdate(OTHER, 'MEMBER', 'code1')));
  await assertFails(updateDoc(doc(dbOf(NEWBIE), 'households', HID),
    joinUpdate(NEWBIE, 'MEMBER', 'code1', { [OTHER]: member('O', 'MEMBER') })));
});

test('joinAsOwnerRoleDenied', async () => {
  await seedInvite('code1');
  await assertFails(updateDoc(doc(dbOf(NEWBIE), 'households', HID), joinUpdate(NEWBIE, 'OWNER', 'code1')));
});

test('joinWithInviteForOtherHouseholdDenied', async () => {
  await seedInvite('code2', { hid: 'someOtherHousehold' });
  await assertFails(updateDoc(doc(dbOf(NEWBIE), 'households', HID), joinUpdate(NEWBIE, 'MEMBER', 'code2')));
});

test('joinWithoutCodeDenied', async () => {
  await assertFails(updateDoc(doc(dbOf(NEWBIE), 'households', HID), { [`members.${NEWBIE}`]: member('N', 'MEMBER') }));
});

test('joinWithStaleHouseholdJoinCodeDenied', async () => {
  await seedInvite('code1');
  await env.withSecurityRulesDisabled(async (ctx) => {
    await setDoc(doc(ctx.firestore(), 'households', HID), household({ joinCode: 'code1' }));
  });
  await assertFails(updateDoc(doc(dbOf(NEWBIE), 'households', HID), joinUpdate(NEWBIE, 'MEMBER', null)));
});

test('topLevelJoinCodeWriteDenied', async () => {
  await seedInvite('code1');
  await assertFails(updateDoc(doc(dbOf(NEWBIE), 'households', HID), { ...joinUpdate(NEWBIE, 'MEMBER', 'code1'), joinCode: 'code1' }));
  await assertFails(updateDoc(doc(dbOf(OWNER), 'households', HID), { joinCode: 'code1' }));
  await assertFails(setDoc(doc(dbOf('creator1'), 'households', 'new1'), {
    name: 'Mine', ownerUid: 'creator1', createdAt: 1, joinCode: 'x', members: { creator1: member('C', 'OWNER') },
  }));
});

// ---- synced row shape ----
const rowDenied = async (fields) => assertFails(setDoc(doc(dbOf(MEMBER), 'households', HID, 'entries', 'r1'), fields));
const without = (k) => { const f = entryFields({ editedBy: MEMBER }); delete f[k]; return f; };

test('rowMissingEditedAtDenied', () => rowDenied(without('editedAt')));
test('rowMissingDeletedAtDenied', () => rowDenied(without('deletedAt')));
test('rowStringDeletedAtDenied', () => rowDenied(entryFields({ editedBy: MEMBER, deletedAt: 'x' })));
test('rowSchemaZeroDenied', () => rowDenied(entryFields({ editedBy: MEMBER, schema: 0 })));
test('rowDeletedAtNullAndIntAllowed', async () => {
  const db = dbOf(MEMBER);
  await assertSucceeds(setDoc(doc(db, 'households', HID, 'entries', 'r1'), entryFields({ editedBy: MEMBER, deletedAt: null })));
  await assertSucceeds(setDoc(doc(db, 'households', HID, 'entries', 'r2'), entryFields({ editedBy: MEMBER, deletedAt: 1700000000000 })));
  await assertSucceeds(setDoc(doc(db, 'households', HID, 'entries', 'r3'), entryFields({ editedBy: MEMBER, schema: 2 })));
});

// ---- invites ----
test('inviteListDenied', async () => {
  await seedInvite('code1');
  await assertFails(getDocs(collection(dbOf(MEMBER), 'invites')));
  await assertSucceeds(getDoc(doc(dbOf(NEWBIE), 'invites', 'code1')));
});

test('inviteCreateByNonMemberDenied', async () => {
  const data = { hid: HID, createdBy: OTHER, expiresAt: future(3600_000) };
  await assertFails(setDoc(doc(dbOf(OTHER), 'invites', 'x1'), data));
  await assertSucceeds(setDoc(doc(dbOf(MEMBER), 'invites', 'x2'), { ...data, createdBy: MEMBER }));
});

test('inviteCreateTooLongExpiryDenied', async () => {
  await assertFails(setDoc(doc(dbOf(MEMBER), 'invites', 'x3'),
    { hid: HID, createdBy: MEMBER, expiresAt: future(72 * 3600_000) }));
});

test('inviteDeleteByCreatorOnly', async () => {
  await seedInvite('code1');
  await assertFails(deleteDoc(doc(dbOf(MEMBER), 'invites', 'code1')));
  await assertSucceeds(deleteDoc(doc(dbOf(OWNER), 'invites', 'code1')));
});
