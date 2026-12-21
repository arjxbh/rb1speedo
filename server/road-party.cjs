'use strict';
const crypto = require('node:crypto');

const ROOT = '/v1/road-party/';
const GROUP_SECONDS = 8 * 3600, INVITE_SECONDS = 15 * 60, MAX_MEMBERS = 32;
const FIX_MS = 90000;
const groupKey = id => ({ pk: 'ROAD#' + id, sk: 'META' });
const id = () => crypto.randomBytes(16).toString('hex');
const refuse = (status, message) => { throw Object.assign(new Error(message), { status }); };
function callsign(value) {
  if (typeof value !== 'string' || /[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]/u.test(value))
    refuse(400, 'Enter a callsign');
  const name = value.normalize('NFC').trim().replace(/\s+/g, ' ');
  if (!name || name.length > 20) refuse(400, 'Use 1–20 characters for your callsign');
  return name;
}

function position(data, member, now) {
  const fix = { id: member.id, callsign: member.callsign, receivedAt: now };
  for (const [field, min, max, optional] of [
    ['capturedAt', now - 60000, now + 15000], ['latitude', -90, 90], ['longitude', -180, 180],
    ['speedMps', 0, 150, true], ['heading', 0, 360, true], ['accuracyM', 0, 100000, true]
  ]) {
    const value = data[field];
    if (value === undefined && optional) continue;
    if (!Number.isFinite(value) || value < min || value > max) refuse(400, 'Invalid or stale position');
    fix[field] = value;
  }
  if (!Number.isSafeInteger(fix.capturedAt)) refuse(400, 'Invalid time');
  return fix;
}

// Loopback only, never a client-selected endpoint. The browser stays signed in
// with MCC. Neither the club session cookie nor the member's email reaches RB1.
async function activeLogin(digest) {
  const response = await fetch('http://127.0.0.1:3186/internal/road-party/active', {
    headers: { authorization: 'Bearer ' + digest }, signal: AbortSignal.timeout(2000), redirect: 'error'
  });
  if (!response.ok) throw new Error('Member service unavailable');
  return response.json();
}

// Membership survives an API restart. Only the single RB1 process holds live fixes.
// An invite and a member token are distinct credentials, neither accepted by the clip API.
function createRoadParty({ db, now, random, hash, memberApproval = activeLogin }) {
  const live = new Map(), work = new Map();
  let timer;
  function clean() {
    const time = now() * 1000;
    for (const [gid, group] of live) {
      for (const [uid, fix] of group) if (fix.until <= time) group.delete(uid);
      if (!group.size) live.delete(gid);
    }
    if (!live.size) { clearInterval(timer); timer = null; }
  }

  async function login(digest) {
    if (!digest) return null;
    let status;
    try {
      status = await memberApproval(digest);
    } catch {
      refuse(503, 'Club sign-in check unavailable. Try again shortly.');
    }
    if (status?.active === false) return null;
    if (status?.active !== true || !Number.isSafeInteger(status.expiresAt) ||
        !Number.isSafeInteger(status.issuedAt) || !/^[a-f0-9]{64}$/.test(status.challenge))
      refuse(503, 'Club sign-in check unavailable. Try again shortly.');
    return status.expiresAt > now() ? status : null;
  }

  // The 5-minute approval can only be redeemed by the phone that requested it.
  // Commit the claim and the membership together, even on concurrent retries.
  async function authorize(body, group, member, before) {
    const valid = v => typeof v === 'string' && /^[a-zA-Z0-9_-]{43}$/.test(v);
    if (!valid(body.code) || !valid(body.verifier)) refuse(403, 'Club sign-in required');
    const digest = hash(body.code);
    const status = await login(digest);
    if (!status || status.issuedAt > now() || status.issuedAt + 300 <= now() ||
        status.challenge !== hash(body.verifier)) refuse(403, 'Sign in again on this phone');
    const claim = { pk: 'ROAD-CLAIM#' + digest, sk: 'META' };
    if (await db.get(claim)) refuse(403, 'Sign in again on this phone');
    member.leadRef = digest;
    member.leadUntil = status.expiresAt;
    if (!before) group.expiresAt = Math.min(group.expiresAt, status.expiresAt);
    return { key: claim, before: null, after: { expiresAt: status.issuedAt + 300 } };
  }

  function issue(group) {
    const invite = 'i_' + group.id + '_' + random();
    group.inviteHash = hash(invite);
    group.inviteExpiresAt = Math.min(now() + INVITE_SECONDS, group.expiresAt);
    group.uses = 0;
    return invite;
  }
  function close(group) {
    delete group.inviteHash;
    group.inviteExpiresAt = 0;
  }
  function add(group, name) {
    const token = 'rp_' + group.id + '_' + random();
    const member = { id: id(), callsign: callsign(name), proof: hash(token) };
    if (group.members.some(m => m.callsign.toLowerCase() === member.callsign.toLowerCase()))
      refuse(409, 'That callsign is taken');
    group.members.push(member);
    return { member, token };
  }
  function view(group, me) {
    return {
      id: me.id, leaderId: group.leaderId, expiresAt: group.expiresAt, serverTime: now() * 1000,
      members: group.members.map(m => ({
        id: m.id, callsign: m.callsign,
        ...(me.id === group.leaderId || m.id === me.id ? { canLead: m.leadUntil > now() } : {})
      })),
      ...(group.leaderId === me.id ? { inviteExpiresAt: group.inviteExpiresAt } : {})
    };
  }
  async function create(body) {
    const group = { id: id(), members: [], expiresAt: now() + GROUP_SECONDS };
    const { member, token } = add(group, body.callsign);
    group.leaderId = member.id;
    const claim = await authorize(body, group, member, null);
    const invite = issue(group);
    await db.transaction([claim, { key: groupKey(group.id), before: null, after: group }]);
    return { ...view(group, member), token, invite };
  }

  function snapshot(method, group, member, body) {
    const time = now() * 1000;
    const data = live.get(group.id) || new Map();
    if (method === 'PUT') {
      const fix = position(body, member, time);
      if (!data.has(member.id) || fix.capturedAt > data.get(member.id).fix.capturedAt) {
        data.set(member.id, { fix, until: Math.min(time + FIX_MS, fix.capturedAt + FIX_MS, group.expiresAt * 1000) });
        live.set(group.id, data);
        if (!timer) timer = setInterval(clean, 5000).unref();
      }
    } else if (method === 'DELETE') {
      data.delete(member.id);
      return { ok: true };
    } else if (method !== 'GET') refuse(405, 'Method not allowed');
    const positions = [];
    for (const m of group.members) {
      const item = data.get(m.id);
      if (item && item.until > time && m.id !== member.id) positions.push(item.fix);
    }
    return { positions, serverTime: time, leaderId: group.leaderId, count: group.members.length };
  }

  async function access(gid, action, method, body, bearer, joining) {
    const key = groupKey(gid);
    const before = await db.get(key);
    if (!before || before.ended || before.expiresAt <= now() || before.id !== gid)
      refuse(410, 'Group ended or expired');
    const group = { ...before, members: before.members.map(m => ({ ...m })) };
    const save = () => db.cas(key, before, group);
    if (joining) {
      if (group.inviteExpiresAt <= now() || group.inviteHash !== hash(body.invite))
        refuse(410, 'Invite closed or expired');
    }
    const proof = joining ? null : hash(bearer);
    const me = group.members.find(m => m.proof === proof);
    if (!joining && !me) refuse(401, 'Membership is no longer active');
    const leader = group.members.find(m => m.id === group.leaderId);
    if (!await login(leader?.leadRef) || group.expiresAt <= now()) {
      live.delete(gid);
      refuse(410, 'The leader signed out or the group expired');
    }
    if (joining) {
      if (group.inviteExpiresAt <= now()) refuse(410, 'Invite expired');
      if (group.members.length >= MAX_MEMBERS || group.uses >= MAX_MEMBERS) refuse(409, 'Group full');
      if (action === 'preview') return {
        leader: leader.callsign,
        count: group.members.length, expiresAt: group.expiresAt, inviteExpiresAt: group.inviteExpiresAt
      };
      const { member, token } = add(group, body.callsign);
      if (++group.uses >= MAX_MEMBERS) close(group);
      await save();
      return { ...view(group, member), token };
    }
    if (action === 'positions') return snapshot(method, group, me, body);
    if (method === 'GET' && action === 'group') return view(group, me);
    if (method === 'DELETE' && action === 'membership') {
      if (me.id === group.leaderId) refuse(409, 'Choose a new leader or end the group');
      group.members = group.members.filter(m => m.id !== me.id);
      await save();
      live.get(gid)?.delete(me.id);
      return { ok: true };
    }
    if (action === 'verify' && method === 'POST') {
      if (me.id === group.leaderId) refuse(409, 'You already lead this group');
      const claim = await authorize(body, group, me, before);
      await db.transaction([claim, { key, before, after: group }]);
      return view(group, me);
    }
    if (me.id !== group.leaderId) refuse(403, 'Only the group leader can do that');
    if (action === 'invite' && (method === 'POST' || method === 'DELETE')) {
      close(group);
      const invite = method === 'POST' ? issue(group) : undefined;
      await save();
      return { ...view(group, me), ...(invite ? { invite } : {}) };
    }
    if (method === 'POST' && (action === 'transfer' || action === 'remove')) {
      const target = group.members.find(m => m.id === body.id && m.id !== me.id);
      if (!target) refuse(404, 'Driver not found');
      if (action === 'transfer') {
        const current = await login(target.leadRef);
        if (!current) refuse(403, 'Ask this driver to verify their club sign-in first');
        group.leaderId = target.id;
        group.expiresAt = Math.min(group.expiresAt, current.expiresAt);
      } else {
        group.members = group.members.filter(m => m.id !== target.id);
      }
      close(group);
      await save();
      if (action === 'remove') live.get(gid)?.delete(target.id);
      return view(group, me);
    }
    if (method === 'DELETE' && action === 'group') {
      await db.cas(key, before, { ended: true, expiresAt: group.expiresAt });
      live.delete(gid);
      return { ok: true };
    }
    refuse(404, 'Not found');
  }

  async function api(method, path, body, bearer) {
    const action = path.slice(ROOT.length);
    if (action === 'create' && method === 'POST') return create(body);
    const joining = method === 'POST' && ['preview', 'join'].includes(action);
    const credential = joining ? body.invite : bearer;
    const pattern = joining ? /^i_([a-f0-9]{32})_[a-zA-Z0-9_-]{43}$/ : /^rp_([a-f0-9]{32})_[a-zA-Z0-9_-]{43}$/;
    const match = typeof credential === 'string' && pattern.exec(credential);
    if (!match) refuse(joining ? 400 : 401, joining ? 'Invalid invite' : 'Membership required');
    const gid = match[1];
    // Serialize concurrent scans, removal and live updates for this group. Conditional writes
    // on the shared table also protect against conflicts during a rolling update.
    const task = (work.get(gid) || Promise.resolve()).catch(() => {}).then(() =>
      access(gid, action, method, body, bearer, joining));
    work.set(gid, task);
    try { return await task; } finally { if (work.get(gid) === task) work.delete(gid); }
  }
  return api;
}
module.exports = { createRoadParty, ROOT, MAX_MEMBERS, GROUP_SECONDS, INVITE_SECONDS };
