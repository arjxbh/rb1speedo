'use strict';
class MemoryDb {
  data = new Map();
  k(k) { return k.pk + '|' + k.sk; }
  async get(k) { return structuredClone(this.data.get(this.k(k)) || null); }
  async create(k, item) { return this.transaction([{ key: k, before: null, after: item }]); }
  async cas(k, before, after) { await this.transaction([{ key: k, before, after }]); return this.get(k); }
  async transaction(changes) {
    for (const c of changes) {
      const current = this.data.get(this.k(c.key));
      if ((current?.version || null) !== (c.before?.version || null)) throw Object.assign(new Error('Conflict'), { status: 409 });
    }
    for (const c of changes) this.data.set(this.k(c.key), structuredClone({ ...c.after, ...c.key, version: (c.before?.version || 0) + 1 }));
  }
  async page(pk, prefix, cursor, ascending, limit) {
    const rows = [...this.data.values()].filter(row => row.pk === pk && row.sk.startsWith(prefix) &&
      (!cursor || (ascending ? row.sk > cursor : row.sk < cursor)))
      .sort((a, b) => a.sk < b.sk ? -1 : 1);
    if (!ascending) rows.reverse();
    const items = rows.slice(0, Math.min(5, limit));
    return { items, cursor: rows.length > items.length ? items.at(-1).sk : undefined };
  }
  async clips(device) { return [...this.data.values()].filter(c => c.pk === 'DEVICE#' + device && c.sk.startsWith('CLIP#')); }
}
module.exports = { MemoryDb };
