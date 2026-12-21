'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { createApi, hash, random, key } = require('../core.cjs');
const { ROOT, MAX_MEMBERS, GROUP_SECONDS, INVITE_SECONDS } = require('../road-party.cjs');
const { MemoryDb } = require('./memory.cjs');

function fixture() {
  let t = 1800000000;
  const db = new MemoryDb(), logins = new Map();
  const memberApproval = async digest => logins.get(digest) || { active: false };
  function approve(life = 28800) {
    const code = random(), verifier = random();
    logins.set(hash(code), { active: true, challenge: hash(verifier), issuedAt: t, expiresAt: t + life });
    return { code, verifier };
  }
  const api = createApi({ db, now: () => t, memberApproval });
  const call = (action, body = {}, member, method = 'POST') => api(method, ROOT + action, body, member?.token);
  const start = (callsign = 'Falcon', grant = approve()) => call('create', { callsign, ...grant });
  const join = (group, callsign = 'Guest') => call('join', { invite: group.invite, callsign });
  const fix = () => ({ capturedAt: t * 1000, latitude: 32.121, longitude: -76.121, speedMps: 12, heading: 7 });
  return { api, db, call, start, join, fix, approve, advance: n => { t += n; },
    now: () => t, revoke: grant => logins.delete(hash(grant.code)), logins };
}
const denied = (p, status) => assert.rejects(p, { status });

test('only fresh, one-time, phone-bound club approval creates a group', async () => {
  const f = fixture(), grant = f.approve();
  await denied(f.start('No login', {}), 403);
  await denied(f.start('Other phone', { ...grant, verifier: random() }), 403);
  await denied(f.start('Fake', { ...grant, code: random() }), 403);
  const [a, b] = await Promise.allSettled([f.start('One', grant), f.start('Two', grant)]);
  assert.equal([a, b].filter(r => r.status === 'fulfilled').length, 1);
  assert.equal(f.db.data.size, 2);
  await denied(f.start('Replay', grant), 403);
  const fresh = f.approve(), stale = f.approve();
  f.revoke(fresh);
  await denied(f.start('Signed out', fresh), 403);
  f.advance(300);
  await denied(f.start('Expired', stale), 403);
  const broken = createApi({ db: f.db, memberApproval: async () => { throw new Error('offline'); } });
  await denied(broken('POST', ROOT + 'create', { ...grant, callsign: 'A' }), 503);
});

test('private invitation, unique callsigns and separate per-driver credentials', async () => {
  const f = fixture(), grant = f.approve(), group = await f.start('  Sky   Blue ', grant);
  assert.equal(group.id, group.leaderId);
  assert.equal(group.expiresAt, f.now() + GROUP_SECONDS);
  assert.equal(group.inviteExpiresAt, f.now() + INVITE_SECONDS);
  assert.deepEqual(await f.call('preview', { invite: group.invite }), { leader: 'Sky Blue', count: 1,
    expiresAt: group.expiresAt, inviteExpiresAt: group.inviteExpiresAt });
  const guest = await f.join(group);
  assert.notEqual(group.token, guest.token);
  assert.equal(guest.invite, undefined);
  assert.equal(guest.members[0].canLead, undefined);
  assert.equal(guest.members[1].canLead, false);
  const atRest = JSON.stringify([...f.db.data.values()]);
  for (const secret of [grant.code, grant.verifier, group.token, group.invite, guest.token])
    assert.equal(atRest.includes(secret), false);
  assert.doesNotMatch(JSON.stringify(guest), /proof|leadRef|inviteHash|leadUntil/);
  for (const name of ['', '  ', '🚗'.repeat(11), 'a\nb', 'a\u202eb', ['ok']]) await denied(f.join(group, name), 400);
  await denied(f.join(group, 'sky blue'), 409);
  const code = random();
  await f.db.create(key('PAIR#' + hash(code)), { expiresAt: f.now() + 600 });
  const device = await f.api('POST', '/v1/enroll', { code });
  await denied(f.api('GET', '/v1/clips', {}, guest.token), 401);
  await denied(f.call('positions', {}, { token: device.accessToken }, 'GET'), 401);
  await denied(f.call('positions', {}, { token: group.invite }, 'GET'), 401);
  await denied(f.join({ invite: group.token }), 400);
  await denied(f.api('POST', '/v1/enroll', { code: grant.code }), 401);
  await denied(f.call('group', {}, { token: group.token.slice(0, 36) + random() }, 'GET'), 401);
});

test('only the leader controls invitations, removals and end. A signed-in guest can take over', async () => {
  const f = fixture(), grant = f.approve(), leader = await f.start('A', grant);
  const guest = await f.join(leader), other = await f.join(leader, 'B');
  for (const [a, m] of [['invite', 'POST'], ['invite', 'DELETE'], ['transfer', 'POST'], ['remove', 'POST'], ['group', 'DELETE']])
    await denied(f.call(a, { id: guest.id }, other, m), 403);
  await denied(f.call('membership', {}, leader, 'DELETE'), 409);
  await denied(f.call('transfer', { id: guest.id }, leader), 403);
  await denied(f.call('verify', grant, guest), 403);
  const g = f.approve();
  await f.call('verify', g, guest);
  f.revoke(g);
  await denied(f.call('transfer', { id: guest.id }, leader), 403);
  const newGrant = f.approve(1100);
  await f.call('verify', newGrant, guest);
  const roster = await f.call('group', {}, leader, 'GET');
  assert.ok(roster.members.find(m => m.id === guest.id).canLead);
  const result = await f.call('transfer', { id: guest.id }, leader);
  assert.equal(result.leaderId, guest.id);
  assert.equal(result.expiresAt, f.now() + 1100);
  f.revoke(grant);
  await denied(f.join(leader, 'Z'), 410);
  await denied(f.call('invite', {}, leader), 403);
  const next = await f.call('invite', {}, guest);
  await f.call('remove', { id: other.id }, guest);
  await denied(f.call('group', {}, other, 'GET'), 401);
  await denied(f.join(next, 'Z'), 410);
  await f.call('membership', {}, leader, 'DELETE');
  await denied(f.call('positions', {}, leader, 'GET'), 401);
  await f.call('group', {}, guest, 'DELETE');
  await denied(f.call('group', {}, guest, 'GET'), 410);
  assert.doesNotMatch(JSON.stringify([...f.db.data.values()]), /callsign|inviteHash/);
});

test('QR rotation, closure, expiry, bounded capacity and concurrent scans', async () => {
  const f = fixture(), leader = await f.start();
  let next = await f.call('invite', {}, leader);
  await denied(f.join(leader), 410);
  await f.call('invite', {}, leader, 'DELETE');
  await denied(f.join(next), 410);
  next = await f.call('invite', {}, leader);
  f.advance(INVITE_SECONDS);
  await denied(f.join(next), 410);
  next = await f.call('invite', {}, leader);
  const scans = await Promise.allSettled(Array.from({ length: MAX_MEMBERS + 2 }, (_, i) => f.join(next, 'Car ' + i)));
  assert.equal(scans.filter(s => s.status === 'fulfilled').length, MAX_MEMBERS - 1);
  await denied(f.join(next, 'Overflow'), 409);
  f.advance(GROUP_SECONDS);
  await denied(f.call('group', {}, leader, 'GET'), 410);
});

test('only fresh, in-group positions. Stop, leave, removal and member sign-out invalidate access', async () => {
  const f = fixture(), grant = f.approve(), group = await f.start('A', grant);
  const guest = await f.join(group), other = await f.start('B');
  const read = async m => (await f.call('positions', {}, m, 'GET')).positions;
  const put = (m, overrides) => f.call('positions', { ...f.fix(), ...overrides }, m, 'PUT');
  assert.deepEqual(await read(group), []);
  for (const invalid of [{ latitude: 91 }, { longitude: '1' }, { speedMps: -1 }, { heading: NaN },
    { capturedAt: (f.now() - 61) * 1000 }, { capturedAt: (f.now() + 30) * 1000 }]) await denied(put(guest, invalid), 400);
  const first = f.fix();
  await put(guest, { id: group.id, callsign: 'Fake', deviceId: group.id, private: 'Other' });
  assert.deepEqual(await read(group), [{ ...first, id: guest.id, callsign: 'Guest', receivedAt: first.capturedAt }]);
  assert.deepEqual(await read(other), []);
  assert.deepEqual(await read(guest), []);
  assert.doesNotMatch(JSON.stringify([...f.db.data.values()]), /latitude|longitude|capturedAt/);
  await put(guest, { capturedAt: first.capturedAt - 1, latitude: 45 });
  assert.equal((await read(group))[0].latitude, first.latitude);
  await f.call('positions', {}, guest, 'DELETE');
  assert.deepEqual(await read(group), []);
  await put(guest);
  f.advance(90);
  assert.deepEqual(await read(group), []);
  await put(guest);
  await f.call('membership', {}, guest, 'DELETE');
  assert.deepEqual(await read(group), []);
  const newer = await f.join(group, 'C');
  await put(newer);
  await f.call('remove', { id: newer.id }, group);
  assert.deepEqual(await read(group), []);
  f.revoke(grant);
  await denied(read(group), 410);
  await denied(put(group), 410);
  await denied(f.call('invite', {}, group), 410);
  assert.deepEqual(await read(other), []);
});

test('map traffic and setup have bounded request rates and cannot exhaust the dashcam request budget', async () => {
  const { server } = require('../main.cjs'), { Readable } = require('node:stream');
  const s = server(async () => ({ ok: true }));
  function request(url, body = '{}') {
    return new Promise(resolve => {
      const req = Readable.from([Buffer.from(body)]);
      Object.assign(req, { method: 'POST', url, socket: { remoteAddress: '127.0.0.1' },
        headers: { 'x-forwarded-for': random() + ', 192.0.2.1', authorization: 'Bearer sample' } });
      const headers = {};
      const res = { statusCode: 200, setHeader(k, v) { headers[k] = v; }, end() { resolve({ status: this.statusCode, headers }); } };
      s.emit('request', req, res);
    });
  }
  assert.equal((await request(ROOT + 'preview', 'x'.repeat(2049))).status, 413);
  for (let i = 0; i < 6; i++) assert.equal((await request(ROOT + 'create')).status, 200);
  assert.equal((await request(ROOT + 'create')).status, 429);
  for (let i = 0; i < 45; i++) assert.equal((await request(ROOT + 'positions')).status, 200);
  const limited = await request(ROOT + 'positions');
  assert.equal(limited.status, 429);
  assert.equal(limited.headers['Cache-Control'], 'no-store');
  assert.equal((await request('/v1/enroll')).status, 200);
});
