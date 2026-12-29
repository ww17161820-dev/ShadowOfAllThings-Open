'use strict';

// 《万物之影》临时调试公网中继（纯 Node.js 内置模块，无外部依赖）。
// 中继只转发端到端 AES-256-GCM 密文帧：看不到一次性调试钥匙，也看不到体检室明文。
const http = require('http');
const crypto = require('crypto');

const PORT = Number(process.env.PORT || 8000);
const MAX_BODY = 1024 * 1024;
const RPC_TIMEOUT_MS = 12000;
const SESSION_IDLE_MS = 2 * 60 * 1000;

/** @type {Map<string, any>} */
const sessions = new Map();

function sendJson(res, status, obj) {
  if (res.writableEnded) return;
  const text = JSON.stringify(obj);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Headers': 'Content-Type'
  });
  res.end(text);
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > MAX_BODY) {
        reject(Object.assign(new Error('body_too_large'), { status: 413 }));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8');
      if (!raw.trim()) return resolve({});
      try {
        resolve(JSON.parse(raw));
      } catch (_) {
        reject(Object.assign(new Error('invalid_json'), { status: 400 }));
      }
    });
    req.on('error', reject);
  });
}

function validPart(v) {
  return typeof v === 'string' && /^[A-Za-z0-9._-]{4,160}$/.test(v);
}

function tokenEquals(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false;
  const ab = Buffer.from(a, 'utf8');
  const bb = Buffer.from(b, 'utf8');
  return ab.length === bb.length && crypto.timingSafeEqual(ab, bb);
}

function cleanupExpired() {
  const now = Date.now();
  for (const [sid, s] of sessions) {
    if (s.closed || now - s.lastSeen > SESSION_IDLE_MS) {
      for (const p of s.pending.values()) {
        clearTimeout(p.timer);
        sendJson(p.res, 410, { ok: false, error: 'session_closed' });
      }
      s.pending.clear();
      sessions.delete(sid);
    }
  }
}

function getSession(body, res) {
  const sid = body && body.sid;
  const token = body && body.token;
  if (!validPart(sid) || !validPart(token)) {
    sendJson(res, 400, { ok: false, error: 'bad_session_request' });
    return null;
  }
  cleanupExpired();
  const s = sessions.get(sid);
  if (!s || s.closed) {
    sendJson(res, 404, { ok: false, error: 'session_not_found' });
    return null;
  }
  if (!tokenEquals(s.token, token)) {
    sendJson(res, 403, { ok: false, error: 'bad_link_token' });
    return null;
  }
  s.lastSeen = Date.now();
  return s;
}

async function handle(req, res) {
  const url = new URL(req.url || '/', 'http://relay.local');
  const path = url.pathname;

  if (req.method === 'GET' && path === '/health') {
    cleanupExpired();
    return sendJson(res, 200, { ok: true, service: 'shadow-debug-relay', version: 2, sessions: sessions.size });
  }

  const debugMatch = path.match(/^\/debug\/([A-Za-z0-9._-]{4,160})$/);
  if (req.method === 'GET' && debugMatch) {
    cleanupExpired();
    const sid = debugMatch[1];
    const lt = url.searchParams.get('lt') || '';
    const s = sessions.get(sid);
    if (!s || s.closed) return sendJson(res, 404, { ok: false, error: 'session_not_found' });
    if (!tokenEquals(s.token, lt)) return sendJson(res, 403, { ok: false, error: 'bad_link_token' });
    s.lastSeen = Date.now();
    return sendJson(res, 200, {
      ok: true,
      service: '万物之影加密调试中继',
      message: '请使用一次性钥匙通过 POST /relay/v2/rpc?sid=...&lt=... 发送端到端加密请求',
      rpc: `/relay/v2/rpc?sid=${sid}&lt=${s.token}`
    });
  }

  if (req.method === 'OPTIONS') {
    res.writeHead(204, {
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Allow-Methods': 'GET,POST,OPTIONS',
      'Access-Control-Allow-Headers': 'Content-Type'
    });
    return res.end();
  }

  if (req.method !== 'POST') {
    return sendJson(res, 405, { ok: false, error: 'method_not_allowed' });
  }

  let body;
  try {
    body = await readBody(req);
  } catch (e) {
    return sendJson(res, e.status || 400, { ok: false, error: e.message || 'bad_request' });
  }

  if (path === '/relay/v2/register') {
    const sid = body && body.sid;
    const token = body && body.token;
    if (!validPart(sid) || !validPart(token)) {
      return sendJson(res, 400, { ok: false, error: 'bad_session_request' });
    }
    cleanupExpired();
    const existing = sessions.get(sid);
    if (existing && !existing.closed) {
      if (!tokenEquals(existing.token, token)) {
        return sendJson(res, 403, { ok: false, error: 'session_exists' });
      }
      existing.lastSeen = Date.now();
      return sendJson(res, 200, { ok: true, resumed: true });
    }
    sessions.set(sid, {
      token,
      queue: [],
      pending: new Map(),
      lastSeen: Date.now(),
      closed: false
    });
    return sendJson(res, 200, { ok: true, resumed: false });
  }

  if (path === '/relay/v2/poll') {
    const s = getSession(body, res);
    if (!s) return;
    if (s.queue.length > 0) {
      const item = s.queue.shift();
      return sendJson(res, 200, { ok: true, req: item });
    }
    return sendJson(res, 200, { ok: true, req: null });
  }

  if (path === '/relay/v2/respond') {
    const s = getSession(body, res);
    if (!s) return;
    const id = body && body.id;
    const blob = body && body.blob;
    if (typeof id !== 'string' || typeof blob !== 'string' || blob.length > MAX_BODY) {
      return sendJson(res, 400, { ok: false, error: 'bad_response' });
    }
    const pending = s.pending.get(id);
    if (!pending) return sendJson(res, 404, { ok: false, error: 'unknown_request' });
    s.pending.delete(id);
    clearTimeout(pending.timer);
    sendJson(pending.res, 200, { ok: true, blob });
    return sendJson(res, 200, { ok: true });
  }

  if (path === '/relay/v2/rpc') {
    cleanupExpired();
    const sid = url.searchParams.get('sid') || '';
    const lt = url.searchParams.get('lt') || '';
    if (!validPart(sid) || !validPart(lt)) {
      return sendJson(res, 400, { ok: false, error: 'bad_rpc_request' });
    }
    const s = sessions.get(sid);
    if (!s || s.closed) return sendJson(res, 404, { ok: false, error: 'session_not_found' });
    if (!tokenEquals(s.token, lt)) return sendJson(res, 403, { ok: false, error: 'bad_link_token' });
    s.lastSeen = Date.now();
    const blob = body && body.blob;
    if (typeof blob !== 'string' || blob.length === 0 || blob.length > MAX_BODY) {
      return sendJson(res, 400, { ok: false, error: 'bad_rpc_blob' });
    }
    const id = crypto.randomBytes(12).toString('hex');
    s.queue.push({ id, blob });
    const timer = setTimeout(() => {
      if (!s.pending.has(id)) return;
      s.pending.delete(id);
      sendJson(res, 504, { ok: false, error: 'phone_timeout' });
    }, RPC_TIMEOUT_MS);
    s.pending.set(id, { res, timer });
    return;
  }

  if (path === '/relay/v2/close') {
    const s = getSession(body, res);
    if (!s) return;
    s.closed = true;
    for (const p of s.pending.values()) {
      clearTimeout(p.timer);
      sendJson(p.res, 410, { ok: false, error: 'session_closed' });
    }
    s.pending.clear();
    sessions.delete(body.sid);
    return sendJson(res, 200, { ok: true });
  }

  return sendJson(res, 404, { ok: false, error: 'not_found' });
}

const server = http.createServer((req, res) => {
  handle(req, res).catch((err) => {
    sendJson(res, 500, { ok: false, error: 'relay_internal_error', detail: String(err && err.message || err) });
  });
});

server.keepAliveTimeout = 65000;
server.headersTimeout = 66000;
server.requestTimeout = 30000;
server.listen(PORT, '0.0.0.0', () => {
  console.log(`shadow-debug-relay listening on 0.0.0.0:${PORT}`);
});

function shutdown() {
  for (const s of sessions.values()) {
    for (const p of s.pending.values()) {
      clearTimeout(p.timer);
      try { sendJson(p.res, 410, { ok: false, error: 'relay_shutdown' }); } catch (_) {}
    }
  }
  sessions.clear();
  server.close(() => process.exit(0));
}
process.on('SIGTERM', shutdown);
process.on('SIGINT', shutdown);

setInterval(cleanupExpired, 30000).unref();
