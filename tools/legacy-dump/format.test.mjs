import { test } from "node:test";
import assert from "node:assert/strict";
import { toDumpJson } from "./format.mjs";

test("keepsDeletedDocsAndEveryField", () => {
  const out = toDumpJson("u1", 5, [
    { id: "a", data: { amount: 10, deleted: true, mystery: { x: 1 } } },
    { id: "b", data: { amount: 20, deleted: false } },
  ]);
  assert.equal(out.uid, "u1");
  assert.equal(out.exportedAt, 5);
  assert.equal(out.count, 2);
  assert.equal(out.transactions.length, 2);
  const a = out.transactions.find((t) => t.id === "a");
  assert.equal(a.deleted, true);
  assert.deepEqual(a.mystery, { x: 1 });
});

test("timestampsBecomeMillis", () => {
  const out = toDumpJson("u1", 0, [
    { id: "a", data: { date: { toMillis: () => 1700000000000 }, nested: { at: { toMillis: () => 42 } } } },
  ]);
  assert.equal(out.transactions[0].date, 1700000000000);
  assert.equal(out.transactions[0].nested.at, 42);
});

test("sortedById", () => {
  const out = toDumpJson("u1", 0, [
    { id: "c", data: {} },
    { id: "a", data: {} },
    { id: "b", data: {} },
  ]);
  assert.deepEqual(out.transactions.map((t) => t.id), ["a", "b", "c"]);
});

test("docIdWinsOverConflictingDataId", () => {
  const out = toDumpJson("u1", 0, [
    { id: "b", data: { id: "a-local", amount: 1 } },
    { id: "a", data: { id: "z-local", amount: 2 } },
    { id: "c", data: { id: "c", amount: 3 } },
  ]);
  assert.deepEqual(out.transactions.map((t) => t.id), ["a", "b", "c"]);
  assert.equal(out.transactions[0].dataId, "z-local");
  assert.equal(out.transactions[1].dataId, "a-local");
  assert.equal("dataId" in out.transactions[2], false);
  assert.equal(out.transactions[1].amount, 1);
});
