'use strict';
// The member ID is supplied only by the local members service. No public HTTP
// device route accepts member IDs, object keys or DynamoDB continuation keys.
const uuid = /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/;
const member = /^[1-9][0-9]{0,15}$/;
const deviceKey = id => ({ pk: 'DEVICE#' + id, sk: 'META' });
const linkKey = (owner, id) => ({ pk: 'MEMBER#' + owner, sk: 'DEVICE#' + id });
const videoKey = c => ({ pk: 'DEVICE#' + c.device, sk: 'VIDEO#' + String(c.startedAt).padStart(13, '0') + '#' + c.id });
function requireFound(ok) {
  if (!ok) throw Object.assign(new Error('Not found'), { status: 404, exitCode: 44 });
}
function matches(c, device, id) {
  return c && c.device === device && c.id === id && uuid.test(device) && uuid.test(id) &&
    ['routine', 'saved'].some(prefix => c.objectKey === prefix + '/' + device + '/' + id + '.mp4');
}
function expiry(c) {
  // S3 routine retention is 30 days. The extra day on CLIP is for TTL cleanup only.
  if (c.objectKey.startsWith('routine/')) return Math.min(c.expiresAt ?? Infinity, c.uploadedAt + 30 * 86400);
  return c.expiresAt;
}
function downloadable(c, device, id, now) {
  return matches(c, device, id) && c.verified === true && (expiry(c) === undefined || expiry(c) > now);
}
function videoRow(c, preview) {
  return { id: c.id, startedAt: c.startedAt, preview, verified: c.verified,
    expiresAt: c.verified ? expiry(c) : c.expiresAt };
}
function decodePreview(value) {
  // A failed or unsupported preview must never block verification of the video.
  if (typeof value !== 'string' || value.length > 10924 || !/^[A-Za-z0-9+/]+={0,2}$/.test(value)) return;
  const data = Buffer.from(value, 'base64');
  if (data.length <= 8192 && data[0] === 255 && data[1] === 216 && data.at(-2) === 255 && data.at(-1) === 217) return data;
}
async function memberLibrary(db, storage, owner, args, now = Math.floor(Date.now() / 1000)) {
  requireFound(member.test(owner));
  const [device, action, value] = args;
  async function owns(id) {
    if (!uuid.test(id)) return false;
    const d = await db.get(deviceKey(id));
    return d?.memberId === owner && d.id === id && d.revoked === false;
  }
  if (!args.length) {
    const cameras = [];
    let cursor;
    do {
      const page = await db.page('MEMBER#' + owner, 'DEVICE#', cursor, true, 25);
      for (const row of page.items) {
        const id = row.sk.slice(7);
        if (await owns(id)) cameras.push({ id, pairedAt: row.pairedAt });
      }
      cursor = page.cursor;
    } while (cursor);
    return { cameras: cameras.sort((a, b) => (b.pairedAt || 0) - (a.pairedAt || 0)) };
  }
  requireFound(await owns(device));
  if (action === 'play') {
    requireFound(args.length === 3 && uuid.test(value));
    const c = await db.get({ pk: 'DEVICE#' + device, sk: 'CLIP#' + value });
    requireFound(downloadable(c, device, value, now));
    return { url: await storage.download(c.objectKey) };
  }
  const newer = action === 'newer';
  requireFound(args.length === 1 || (args.length === 3 && (newer || action === 'older') &&
    /^[0-9]{13}#/.test(value) && uuid.test(value.slice(14))));
  const pk = 'DEVICE#' + device;
  let cursor = value ? 'VIDEO#' + value : undefined;
  const rows = [];
  do {
    const page = await db.page(pk, 'VIDEO#', cursor, newer, 11 - rows.length);
    for (const row of page.items) {
      if (row.verified === true && (row.expiresAt === undefined || row.expiresAt > now) &&
          uuid.test(row.id) && row.pk === pk && row.sk === videoKey({ ...row, device }).sk) rows.push(row);
    }
    cursor = page.cursor;
  } while (cursor && rows.length < 11);
  const selected = rows.slice(0, 10);
  if (newer) selected.reverse();
  return {
    videos: selected.map(row => ({ id: row.id, startedAt: row.startedAt,
      preview: row.preview && Buffer.from(row.preview).toString('base64') })),
    newer: selected.length && (newer ? rows.length > 10 : value) ? selected[0].sk.slice(6) : null,
    older: selected.length && (newer || rows.length > 10) ? selected.at(-1).sk.slice(6) : null
  };
}
module.exports = { uuid, member, matches, downloadable, decodePreview, memberLibrary, videoKey, videoRow, linkKey };
