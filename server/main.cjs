'use strict';
const http = require('node:http');
const { createApi, hash } = require('./core.cjs');
const { ROOT: ROAD } = require('./road-party.cjs');
const { database, objectStorage } = require('./aws.cjs');
function server(api) {
  // Keep five-second map polling out of the dashcam budget. The server listens on
  // loopback behind Caddy. Only use the final address added by that proxy.
  const requests = new Map();
  let window = Date.now();
  function limit(key, max) {
    const count = (requests.get(key) || 0) + 1;
    if (count > max) throw Object.assign(new Error('Rate limit exceeded'), { status: 429 });
    requests.set(key, count);
  }
  return http.createServer(async (req, res) => {
    res.setHeader('Content-Type', 'application/json');
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('X-Content-Type-Options', 'nosniff');
    try {
      const path = req.url.split('?')[0], road = path.startsWith(ROAD);
      if (Date.now() - window >= 60000) { requests.clear(); window = Date.now(); }
      const bearer = req.headers.authorization?.match(/^Bearer ([A-Za-z0-9_-]+)$/)?.[1];
      if (!road) limit('dashcam', 300);
      else {
        limit('road', 2400);
        const peer = req.socket.remoteAddress;
        const source = peer === '127.0.0.1' ? req.headers['x-forwarded-for']?.split(',').at(-1).trim() || peer : peer;
        if (path === ROAD + 'create') {
          limit('create:' + source, 6);
          limit('create', 60);
        } else if (path === ROAD + 'preview' || path === ROAD + 'join') {
          limit('join:' + source, 120);
        } else {
          limit('map:' + source, 900);
          if (bearer) limit('member:' + hash(bearer), 45);
        }
      }
      let bytes = 0, chunks = [];
      for await (const chunk of req) {
        bytes += chunk.length;
        if (bytes > (road ? 2048 : 32768)) throw Object.assign(new Error('Request too large'), { status: 413 });
        chunks.push(chunk);
      }
      let body = {};
      try { if (bytes) body = JSON.parse(Buffer.concat(chunks).toString('utf8')); }
      catch { throw Object.assign(new Error('Invalid JSON'), { status: 400 }); }
      if (!body || Array.isArray(body) || typeof body !== 'object') throw Object.assign(new Error('Invalid body'), { status: 400 });
      const result = await api(req.method, path, body, bearer);
      res.end(JSON.stringify(result));
    } catch (e) {
      const conflict = ['ConditionalCheckFailedException', 'TransactionCanceledException'].includes(e.name);
      res.statusCode = e.status || (conflict ? 409 : 503);
      res.end(JSON.stringify({ error: e.status ? e.message : conflict ? 'Concurrent update; retry' : 'Service unavailable; retry' }));
      // No request bodies, tokens, URL query strings, or AWS error objects in logs.
      if (res.statusCode >= 500) console.error(JSON.stringify({ event: 'request_failed', errorType: e.name }));
    }
  });
}
if (require.main === module) {
  const { RB1_TABLE, RB1_BUCKET, AWS_REGION = 'us-east-1' } = process.env;
  if (!RB1_TABLE || !RB1_BUCKET) throw new Error('RB1_TABLE and RB1_BUCKET are required');
  const instance = server(createApi({ db: database(RB1_TABLE, AWS_REGION), storage: objectStorage(RB1_BUCKET, AWS_REGION) }));
  instance.requestTimeout = 15000; instance.headersTimeout = 10000;
  instance.listen(3081, '127.0.0.1', () => console.log('RB1 API listening on loopback:3081'));
}
module.exports = { server };
