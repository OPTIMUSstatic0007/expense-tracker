// Pure formatting for the legacy dump. Timestamps become epoch ms, everything else is copied as is.

function convert(value) {
  if (value !== null && typeof value === "object") {
    if (typeof value.toMillis === "function") return value.toMillis();
    if (Array.isArray(value)) return value.map(convert);
    const out = {};
    for (const [k, v] of Object.entries(value)) out[k] = convert(v);
    return out;
  }
  return value;
}

export function toDumpJson(uid, exportedAtMs, docs) {
  const transactions = docs
    .map(({ id, data }) => {
      const fields = convert(data);
      // The Firestore doc id always wins; a differing id field inside the data is kept as dataId.
      const out = { ...fields, id };
      if ("id" in fields && fields.id !== id) out.dataId = fields.id;
      return out;
    })
    .sort((x, y) => (x.id < y.id ? -1 : x.id > y.id ? 1 : 0));
  return { uid, exportedAt: exportedAtMs, count: transactions.length, transactions };
}
