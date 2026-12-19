#!/usr/bin/env node
/**
 * Real TCP/HTTP acceptance against a running ImageBack backend. It uses the
 * admin session to rotate a fresh client token, then talks only through the
 * same /api/v1 endpoints as the Android App (chunked raw upload, polling,
 * status, verify, logs, overview). It expects at least one enabled target.
 *
 * Env: IMAGEBACK_LIVE_URL (default http://127.0.0.1:8799)
 *      IMAGEBACK_LIVE_ADMIN_PASSWORD
 * Prints one JSON line including the fresh ACCESS_TOKEN for the next stage.
 * No secrets are written to disk; all target files are real server-side files.
 */
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { readFile, stat } from 'node:fs/promises';
import { join } from 'node:path';

const base = (process.env.IMAGEBACK_LIVE_URL || 'http://127.0.0.1:8799').replace(/\/$/, '');
const adminPassword = process.env.IMAGEBACK_LIVE_ADMIN_PASSWORD;
if (!adminPassword) throw new Error('Missing IMAGEBACK_LIVE_ADMIN_PASSWORD');
const sha256 = (data) => createHash('sha256').update(data).digest('hex');
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const assert = (condition, message) => {
  if (!condition) throw new Error(`LIVE SMOKE ASSERTION FAILED: ${message}`);
};
async function request(method, path, { token, cookie, csrf, body, raw, headers = {} } = {}) {
  const h = { accept: 'application/json', ...headers };
  if (token) h.authorization = `Bearer ${token}`;
  if (cookie) h.cookie = cookie;
  if (csrf && method !== 'GET') h['x-csrf-token'] = csrf;
  let payload;
  if (body !== undefined) {
    if (raw) {
      h['content-type'] = 'application/octet-stream';
      payload = body;
    } else {
      h['content-type'] = 'application/json';
      payload = JSON.stringify(body);
    }
  }
  const response = await fetch(`${base}${path}`, { method, headers: h, body: payload });
  const text = await response.text();
  let data = null;
  if (text) { try { data = JSON.parse(text); } catch { data = text; } }
  if (!response.ok) {
    throw new Error(`${method} ${path} -> HTTP ${response.status}: ${typeof data === 'object' ? JSON.stringify(data) : String(data).slice(0, 500)}`);
  }
  return { status: response.status, data, headers: response.headers };
}
async function waitFor(label, fn, timeoutMs = 25_000) {
  const deadline = Date.now() + timeoutMs;
  let last;
  while (Date.now() < deadline) {
    last = await fn();
    if (last) return last;
    await sleep(200);
  }
  throw new Error(`Timed out waiting for ${label}`);
}

const health = (await request('GET', '/health')).data;
assert(health.version === '1.0.0' && health.apiVersion === 1 && health.ready === true, 'health shape');

// Independent admin session cookie. Session token stays only in process memory.
const login = await request('POST', '/api/v1/admin/session', { body: { password: adminPassword } });
const setCookies = typeof login.headers.getSetCookie === 'function' ? login.headers.getSetCookie() : [login.headers.get('set-cookie')];
const cookie = String(setCookies.find((c) => c?.startsWith('ib_admin=')) || '').split(';')[0];
const csrf = login.data.csrfToken;
assert(cookie.length > 20 && csrf?.length > 10, 'admin session cookie/csrf');
const before = (await request('GET', '/api/v1/admin/overview', { cookie })).data;
const targets = before.targets.filter((t) => t.enabled);
assert(targets.length >= 1, 'at least one enabled target');
assert(before.adminConfigured === true, 'admin already configured (run admin-ui-smoke on a fresh DB first)');

// Rotate the single client token through the admin API; plaintext returned once.
const rotated = (await request('POST', '/api/v1/admin/client-token/rotate', { cookie, csrf })).data;
const token = rotated.token;
assert(typeof token === 'string' && token.length >= 32, 'rotated token');
// Old client token from before this rotation is expected to be invalid; that is
// exercised by integration tests and by the stored-hash assertions there.

const liveId = `${Date.now()}-${randomBytes(3).toString('hex')}`;
const image = Buffer.from(`ImageBack LIVE E2E image ${liveId}\n` + '0123456789abcdef'.repeat(512));
const video = Buffer.alloc(9 * 1024 * 1024 + 8192);
for (let i = 0; i < video.length; i += 4096) {
  video.writeUInt32LE((i / 4096 + 17) >>> 0, i);
  for (let j = 4; j < 4096 && i + j < video.length; j += 4) video.writeUInt32LE(((i + j) * 2654435761 + 7) >>> 0, i + j);
}
const items = [
  { originalName: `LIVE_${liveId}_photo.jpg`, mediaKind: 'image', mimeType: 'image/jpeg', sizeBytes: image.length, sha256: sha256(image), dateAdded: 1797682000000, dateModified: 1797682000000 },
  { originalName: `LIVE_${liveId}_video.mp4`, mediaKind: 'video', mimeType: 'video/mp4', sizeBytes: video.length, sha256: sha256(video), dateAdded: 1797682001000, dateModified: 1797682001000 },
];
const idempotencyKey = randomUUID();
const createBody = { albumName: 'Camera', mode: 'manual', requestedCount: null, items: items.map((item, ordinal) => ({ ordinal, albumName: 'Camera', ...item })) };
const created = await request('POST', '/api/v1/operations', { token, body: createBody, headers: { 'idempotency-key': idempotencyKey } });
assert(created.status === 201, 'new operation is 201');
let operation = created.data;
assert(operation.state === 'OPEN' && operation.items.length === 2, 'operation OPEN with 2 items');
assert(operation.items.every((i) => i.action === 'upload' && i.uploadSessionId), 'both items require upload');
const replay = await request('POST', '/api/v1/operations', { token, body: createBody, headers: { 'idempotency-key': idempotencyKey } });
assert(replay.data.id === operation.id, 'idempotent create returns same operation');

const chunkReports = [];
for (let index = 0; index < items.length; index++) {
  const data = index === 0 ? image : video;
  const uploadId = operation.items[index].uploadSessionId;
  let session = (await request('GET', `/api/v1/uploads/${uploadId}`, { token })).data;
  assert(session.chunkSize === 4 * 1024 * 1024, 'default chunk size is 4 MiB');
  const lengths = [];
  while (session.receivedBytes < data.length) {
    assert(session.state !== 'FAILED' && session.state !== 'COMPLETED', 'session still uploadable');
    const offset = session.receivedBytes;
    const chunk = data.subarray(offset, Math.min(data.length, offset + session.chunkSize));
    const digest = sha256(chunk);
    const put = (await request('PUT', `/api/v1/uploads/${uploadId}/chunks/${session.nextChunk}`, {
      token, raw: true, body: chunk, headers: { 'x-chunk-sha256': digest },
    })).data;
    assert(put.receivedBytes === offset + chunk.length && put.nextChunk === session.nextChunk + 1, 'server-confirmed upload progress');
    lengths.push(chunk.length);
    // The duplicate replay after the first chunk must be idempotent.
    if (index === 1 && lengths.length === 1) {
      const replayChunk = (await request('PUT', `/api/v1/uploads/${uploadId}/chunks/0`, {
        token, raw: true, body: chunk, headers: { 'x-chunk-sha256': digest },
      })).data;
      assert(replayChunk.receivedBytes === put.receivedBytes && replayChunk.nextChunk === put.nextChunk, 'chunk replay idempotent');
    }
    session = put;
    if (session.receivedBytes === data.length) {
      assert(session.state === 'UPLOADING', 'complete is required after the last chunk');
    }
  }
  const completed = (await request('POST', `/api/v1/uploads/${uploadId}/complete`, { token, body: {} })).data;
  assert(completed.state === 'COMPLETED' && completed.receivedBytes === data.length, 'whole-file hash accepted and session COMPLETED');
  chunkReports.push({ name: items[index].originalName, bytes: data.length, chunkLengths: lengths });
}

operation = await waitFor('live operation terminal', async () => {
  const op = (await request('GET', `/api/v1/operations/${operation.id}`, { token })).data;
  return ['COMPLETED', 'PARTIAL', 'FAILED', 'CANCELLED'].includes(op.state) ? op : null;
});
assert(operation.state === 'COMPLETED', 'operation COMPLETED');
assert(operation.items.every((i) => i.state === 'DONE' && i.verifiedCount === targets.length && i.enabledCount === targets.length), 'all items DONE on every enabled target');
assert(operation.logId, 'terminal logId present');

const statusRequest = items.map((i) => ({ albumName: 'Camera', originalName: i.originalName, mediaKind: i.mediaKind, mimeType: i.mimeType, sizeBytes: i.sizeBytes, sha256: i.sha256 }));
const status = (await request('POST', '/api/v1/media/status', { token, body: { items: statusRequest } })).data;
assert(status.items.length === 2 && status.items.every((s) => s.state === 'green' && s.verifiedCount === targets.length && s.enabledCount === targets.length && s.mediaId), 'both media green after verified copies');
const mediaId = status.items[0].mediaId;

const verifyStart = (await request('POST', `/api/v1/media/${mediaId}/verify`, { token, body: {} })).data;
const verification = await waitFor('live verification', async () => {
  const v = (await request('GET', `/api/v1/verifications/${verifyStart.verificationId}`, { token })).data;
  return v.state === 'COMPLETED' ? v : null;
});
assert(Array.isArray(verification.findings) && verification.findings.length === 0, 'untampered media verify findings empty');

// Compare every real formal file with what was uploaded; also assert the
// user-visible log has only the three allowed groups and no digest/path.
for (let i = 0; i < items.length; i++) {
  const item = items[i];
  const expected = i === 0 ? image : video;
  for (const target of targets) {
    const path = join(target.path, 'Camera', item.originalName);
    const actual = await readFile(path);
    assert(actual.equals(expected), `lossless bytes at ${target.displayName}`);
    assert((await stat(path)).size === item.sizeBytes, 'formal size');
  }
}
const logs = (await request('GET', '/api/v1/logs?limit=30', { token })).data;
const log = logs.logs.find((l) => l.id === operation.logId);
assert(log && log.successCount === 2 && log.doubtful.length === 0 && log.finalizedAt, 'log successCount=2 doubtful empty');
assert(Object.keys(log).sort().join(',') === 'createdAt,doubtful,finalizedAt,id,kind,notes,successCount', 'log field whitelist');
const logText = JSON.stringify(log);
assert(!logText.includes(items[0].sha256) && !logText.includes(items[1].sha256) && !logText.includes(targets[0].path), 'log has no digest or host path');
const after = (await request('GET', '/api/v1/admin/overview', { cookie })).data;
assert(after.counts.logs >= 1 && after.counts.replicas.VERIFIED >= items.length * targets.length, 'overview reflects verified facts');
assert(!JSON.stringify(after).includes(token), 'overview never contains plaintext client token');

console.log(JSON.stringify({
  ok: true,
  base,
  accessToken: token,
  operationId: operation.id,
  logId: operation.logId,
  mediaId,
  targetCount: targets.length,
  chunkReports,
  logSuccessCount: log.successCount,
  verifiedReplicas: after.counts.replicas.VERIFIED,
  logsTotal: after.counts.logs,
  verificationFindings: verification.findings.length,
}));
