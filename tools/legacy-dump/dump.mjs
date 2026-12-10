// Read-only dump of users/<uid>/transactions. Only .get() is used; nothing is ever written to Firestore.
import { existsSync, readFileSync, mkdirSync, writeFileSync, renameSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { initializeApp, cert, applicationDefault } from "firebase-admin/app";
import { getFirestore } from "firebase-admin/firestore";
import { toDumpJson } from "./format.mjs";

const here = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(here, "..", "..");

const uid = process.argv[2];
if (!uid) {
  console.error("Usage: node dump.mjs <uid>");
  console.error("Credentials: GOOGLE_APPLICATION_CREDENTIALS, or ./service-account.json in this folder.");
  process.exit(1);
}

const localKey = join(here, "service-account.json");
let credential;
if (process.env.GOOGLE_APPLICATION_CREDENTIALS) {
  credential = applicationDefault();
} else if (existsSync(localKey)) {
  credential = cert(JSON.parse(readFileSync(localKey, "utf8")));
} else {
  console.error("No credentials: set GOOGLE_APPLICATION_CREDENTIALS or place service-account.json next to dump.mjs.");
  process.exit(1);
}

initializeApp({ credential });
const snap = await getFirestore().collection("users").doc(uid).collection("transactions").get();
const docs = snap.docs.map((d) => ({ id: d.id, data: d.data() }));
const json = toDumpJson(uid, Date.now(), docs);

const ymd = new Date().toISOString().slice(0, 10).replaceAll("-", "");
const outDir = join(repoRoot, "exports");
mkdirSync(outDir, { recursive: true });
const outFile = join(outDir, `legacy-firestore-${uid}-${ymd}.json`);
const tmpFile = `${outFile}.tmp`;
writeFileSync(tmpFile, JSON.stringify(json, null, 2));
renameSync(tmpFile, outFile);
console.log(`Wrote ${json.count} transactions to ${outFile}`);
