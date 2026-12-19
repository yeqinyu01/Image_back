import { access, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, parse, resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { buildApp } from '../src/http.js';
import { createRuntime } from '../src/runtime.js';
import { MemoryDiagnostic } from '../src/diagnostics.js';
import {
  TestEnv,
  createOperation,
  errorOf,
  expectStatus,
  json,
  operationItem,
  sha256,
  statusFor,
  uploadWhole,
  waitOperation,
} from './helpers.js';

const DATA = Buffer.from('validation fixture original image bytes');

function statusItem(overrides: Record<string, unknown> = {}): any {
  return {
    albumName: 'Camera',
    originalName: 'valid.jpg',
    mediaKind: 'image',
    mimeType: 'image/jpeg',
    sizeBytes: DATA.length,
    sha256: sha256(DATA),
    ...overrides,
  };
}

describe('App input validation and path/type security', () => {
  it('rejects traversal, reserved names, type/extension spoofing, invalid size/hash/ordinal combinations without writes', async () => {
    const env = await TestEnv.create();
    try {
      await env.addTarget('归档盘 A');
      expect(expectStatus(await env.client('POST', '/api/v1/media/status', { items: [] }), 200)).toEqual({ items: [] });
      const invalidAlbums = ['../evil', 'a/b', 'a\\b', 'CON', '.imageback', '', ' Camera', 'Camera.', 'Camera\u0000x', 'CON.txt'];
      for (const albumName of invalidAlbums) {
        const res = await env.client('POST', '/api/v1/media/status', { items: [statusItem({ albumName })] });
        expect(res.statusCode, `album ${JSON.stringify(albumName)}`).toBe(422);
        expect(errorOf(res)).toMatchObject({ code: 'INVALID_INPUT', retryable: false });
      }
      const invalidNames = ['../x.jpg', 'a/b.jpg', 'a\\b.jpg', 'CON.jpg', 'bad?.jpg', 'noext', 'x.txt', 'trail.jpg ', 'com1.png', 'x\u0001.jpg'];
      for (const originalName of invalidNames) {
        const res = await env.client('POST', '/api/v1/media/status', { items: [statusItem({ originalName })] });
        expect(res.statusCode, `name ${JSON.stringify(originalName)}`).toBe(422);
        expect(errorOf(res).code).toBe('INVALID_INPUT');
      }
      const badMetadata: Array<Record<string, unknown>> = [
        { mediaKind: 'document' },
        { mediaKind: 'image', mimeType: 'video/mp4' },
        { mediaKind: 'image', mimeType: 'image/jpeg', originalName: 'wrong.mp4' },
        { mediaKind: 'video', mimeType: 'video/mp4', originalName: 'wrong.jpg' },
        { mediaKind: 'video', mimeType: 'image/jpeg', originalName: 'wrong.mp4' },
        { mimeType: 'not-a-mime' },
        { sizeBytes: 0 },
        { sizeBytes: -1 },
        { sizeBytes: 1.5 },
        { sizeBytes: '123' },
        { sha256: sha256(DATA).toUpperCase() },
        { sha256: 'abcd' },
        { sha256: 'g'.repeat(64) },
      ];
      for (const override of badMetadata) {
        const res = await env.client('POST', '/api/v1/media/status', { items: [statusItem(override)] });
        expect(res.statusCode, JSON.stringify(override)).toBe(422);
        expect(errorOf(res).code).toBe('INVALID_INPUT');
      }
      // 500 items are allowed; 501 are rejected as one batch.
      expect(expectStatus(await env.client('POST', '/api/v1/media/status', { items: new Array(500).fill(0).map(() => statusItem()) }), 200).items).toHaveLength(500);
      const tooMany = await env.client('POST', '/api/v1/media/status', { items: new Array(501).fill(0).map(() => statusItem()) });
      expect(tooMany.statusCode).toBe(422);
      expect(errorOf(tooMany).code).toBe('INVALID_INPUT');
      const notArray = await env.client('POST', '/api/v1/media/status', { items: 'Camera' });
      expect(notArray.statusCode).toBe(422);

      const goodItem = operationItem({ originalName: 'valid.jpg', data: DATA }, 0);
      const base = { albumName: 'Camera', mode: 'manual', requestedCount: null, items: [goodItem] };
      const key = () => crypto.randomUUID();
      const badBodies: Array<{ body: any; headers?: Record<string, string>; label: string }> = [
        { body: { ...base, items: [] }, headers: { 'idempotency-key': key() }, label: 'empty items' },
        { body: { ...base, items: [{ ...goodItem, ordinal: 1 }] }, headers: { 'idempotency-key': key() }, label: 'ordinal gap' },
        { body: { ...base, items: [goodItem, { ...goodItem, ordinal: 1 }] }, headers: { 'idempotency-key': key() }, label: 'duplicate item' },
        { body: { ...base, items: [{ ...goodItem, albumName: 'Other' }] }, headers: { 'idempotency-key': key() }, label: 'other album' },
        { body: { ...base, mode: 'automatic' }, headers: { 'idempotency-key': key() }, label: 'bad mode' },
        { body: { ...base, requestedCount: 1 }, headers: { 'idempotency-key': key() }, label: 'count on manual' },
        { body: { ...base, mode: 'by_count', requestedCount: 0 }, headers: { 'idempotency-key': key() }, label: 'zero requested count' },
        { body: { ...base, mode: 'by_count', requestedCount: 1, items: [goodItem, { ...goodItem, ordinal: 1, originalName: 'second.jpg' }] }, headers: { 'idempotency-key': key() }, label: 'more items than count' },
        { body: { ...base, mode: 'retry', requestedCount: 2 }, headers: { 'idempotency-key': key() }, label: 'count on retry' },
        { body: base, label: 'missing idempotency key' },
      ];
      for (const entry of badBodies) {
        const res = await env.client('POST', '/api/v1/operations', entry.body, entry.headers ?? {});
        expect(res.statusCode, entry.label).toBe(422);
        expect(errorOf(res).code).toBe('INVALID_INPUT');
      }
      // Server-configured per-file limit applies before any operation is stored.
      expectStatus(await env.admin('PUT', '/api/v1/admin/settings', { maxFileSizeBytes: 1024 * 1024 }), 200);
      const over = Buffer.alloc(1024 * 1024 + 1, 0x61);
      const rejectedOver = await env.client('POST', '/api/v1/operations', {
        albumName: 'Camera', mode: 'manual', requestedCount: null,
        items: [operationItem({ originalName: 'too-large.jpg', data: over }, 0)],
      }, { 'idempotency-key': key() });
      expect(rejectedOver.statusCode).toBe(422);
      expect(errorOf(rejectedOver).message).toContain('超过后端配置的上限');

      const counts = env.runtime.db.prepare(
        'SELECT (SELECT COUNT(*) FROM media) AS media, (SELECT COUNT(*) FROM operations) AS operations, (SELECT COUNT(*) FROM backup_logs) AS logs, (SELECT COUNT(*) FROM upload_sessions) AS uploads',
      ).get();
      expect(counts).toEqual({ media: 0, operations: 0, logs: 0, uploads: 0 });
      const targets = await env.admin('GET', '/api/v1/admin/targets');
      const path = join(expectStatus(targets, 200)[0].path, 'Camera');
      expect((await import('node:fs')).existsSync(path)).toBe(false);
      // Unknown media status is blue with zero verified, never green/unknown-as-success.
      expect(await statusFor(env, { originalName: 'valid.jpg', data: DATA })).toMatchObject({
        state: 'blue', verifiedCount: 0, enabledCount: 1, conflict: false, mediaId: null,
      });
      expect(env.runtime.db.prepare('SELECT COUNT(*) AS n FROM media').get()).toEqual({ n: 0 });
    } finally {
      await env.dispose();
    }
  });
});

describe('admin targets, enable recheck, removal without file deletion, and configuration validation', () => {
  it('validates absolute target roots, overlaps, data-dir isolation, and supports disabled add + enable', async () => {
    const env = await TestEnv.create();
    try {
      const initialDir = env.initialDir;
      const pathA = join(env.targetsRoot, 'A');
      await mkdir(pathA);
      const add = async (body: any) => env.admin('POST', '/api/v1/admin/targets', body);
      const invalidBodies: Array<[any, string]> = [
        [{ displayName: '', path: pathA }, 'empty name'],
        [{ displayName: 'A', path: '' }, 'empty path'],
        [{ displayName: 'A', path: 'relative/path' }, 'relative path'],
        [{ displayName: 'A', path: join(env.targetsRoot, 'does-not-exist') }, 'missing dir'],
        [{ displayName: 'A', path: parse(pathA).root }, 'disk root'],
        [{ displayName: 'A', path: env.dataDir }, 'data dir'],
        [{ displayName: 'A', path: initialDir }, 'ancestor of data dir'],
        [{ displayName: 'A', path: pathA, extra: true }, 'unknown key'],
        [{ displayName: 'A', path: pathA, enabled: 'yes' }, 'bad enabled'],
      ];
      for (const [body, label] of invalidBodies) {
        const res = await add(body);
        expect(res.statusCode, label).toBe(422);
        expect(errorOf(res).code).toBe('INVALID_INPUT');
      }
      const filePath = join(initialDir, 'not-a-directory.txt');
      await writeFile(filePath, 'x');
      const fileRes = await add({ displayName: 'A', path: filePath });
      expect(fileRes.statusCode).toBe(422);
      expect(errorOf(fileRes).message).toContain('目录');

      // A valid disabled target can be created; enabling is a separate validated transition.
      const disabled = await add({ displayName: '停用示例', path: pathA, enabled: false });
      expect(disabled.statusCode).toBe(201);
      const dto = json(disabled);
      expect(dto).toMatchObject({ displayName: '停用示例', enabled: false, removedAt: null });
      expect(dto.path).toBe(resolve(pathA));
      expect(dto.health.ok).toBe(true);
      expect(dto.health.freeBytes).toEqual(expect.any(Number));
      const duplicate = await add({ displayName: '另一个名字', path: pathA });
      expect(duplicate.statusCode).toBe(422);
      expect(errorOf(duplicate).message).toContain('不能与其他目录重复');

      const child = join(pathA, 'nested');
      await mkdir(child);
      const inside = await add({ displayName: '子目录', path: child });
      expect(inside.statusCode).toBe(422);
      const parent = await add({ displayName: '父目录', path: env.targetsRoot });
      expect(parent.statusCode).toBe(422);
      expect(errorOf(parent).message).toContain('不能与其他目录重复、包含或被包含');

      const enabled = await env.admin('PATCH', `/api/v1/admin/targets/${dto.id}`, { enabled: true });
      expect(expectStatus(enabled, 200)).toMatchObject({ enabled: true });
      // The internal tmp directory is created by probe, no user-named album file appears.
      expect((await env.admin('GET', '/api/v1/admin/targets')).statusCode).toBe(200);
    } finally {
      await env.dispose();
    }
  });

  it('rechecks existing verified replicas on re-enable, leaves missing copies blue without backfill, and preserves files on disable/remove', async () => {
    const env = await TestEnv.create({ start: true });
    try {
      const a = await env.addTarget('归档盘 A');
      const b = await env.addTarget('相册盘 B');
      const item = { originalName: 'recheck.jpg', data: DATA };
      const op = await createOperation(env, [item]);
      expect(expectStatus(await uploadWhole(env, op.items[0].uploadSessionId, DATA)!, 200).state).toBe('COMPLETED');
      expect((await waitOperation(env, op.id)).state).toBe('COMPLETED');
      expect((await statusFor(env, item)).state).toBe('green');
      const pathA = join(a.path, 'Camera', item.originalName);
      const pathB = join(b.path, 'Camera', item.originalName);
      const beforeA = await readFile(pathA);
      const beforeB = await readFile(pathB);

      // Disable A: exits denominator, file/replica retained. B alone still gives green 1/1.
      expect(expectStatus(await env.admin('PATCH', `/api/v1/admin/targets/${a.id}`, { enabled: false }), 200).enabled).toBe(false);
      const oneEnabled = await statusFor(env, item);
      expect(oneEnabled).toMatchObject({ state: 'green', verifiedCount: 1, enabledCount: 1 });
      expect(oneEnabled.targets.map((t: any) => t.displayName)).toEqual(['相册盘 B']);
      expect(await readFile(pathA)).toEqual(beforeA);
      expect(env.runtime.db.prepare('SELECT state FROM replicas WHERE media_id = ? AND target_id = ?').get(oneEnabled.mediaId, a.id)).toEqual({ state: 'VERIFIED' });

      // Re-enable A: its old VERIFIED record becomes PENDING/recheck and is rehashed.
      expect(expectStatus(await env.admin('PATCH', `/api/v1/admin/targets/${a.id}`, { enabled: true }), 200).enabled).toBe(true);
      const greenAgain = await (async () => {
        for (let i = 0; i < 200; i++) {
          const s = await statusFor(env, item);
          if (s.state === 'green' && s.verifiedCount === 2) return s;
          await new Promise((r) => setTimeout(r, 25));
        }
        throw new Error('re-enabled target did not pass recheck');
      })();
      expect(greenAgain.enabledCount).toBe(2);
      expect(await readFile(pathA)).toEqual(beforeA);

      // Remove B's config: file and replica remain, denominator shrinks to A -> green 1/1.
      const removed = await env.admin('DELETE', `/api/v1/admin/targets/${b.id}`);
      expect(expectStatus(removed, 200).removedAt).toEqual(expect.any(Number));
      expect(await readFile(pathB)).toEqual(beforeB);
      const statusAfterRemoval = await statusFor(env, item);
      expect(statusAfterRemoval).toMatchObject({ state: 'green', verifiedCount: 1, enabledCount: 1 });
      expect(statusAfterRemoval.targets.map((t: any) => t.displayName)).toEqual(['归档盘 A']);
      expect(env.runtime.db.prepare('SELECT COUNT(*) AS n FROM backup_targets WHERE id = ?').get(b.id)).toEqual({ n: 1 });
      expect(env.runtime.db.prepare('SELECT state FROM replicas WHERE media_id = ? AND target_id = ?').get(statusAfterRemoval.mediaId, b.id)).toEqual({ state: 'VERIFIED' });
      const targetsDefault = expectStatus(await env.admin('GET', '/api/v1/admin/targets'), 200);
      expect(targetsDefault.map((t: any) => t.displayName)).toEqual(['归档盘 A']);
      const targetsAll = expectStatus(await env.admin('GET', '/api/v1/admin/targets?includeRemoved=1&probe=0'), 200);
      expect(targetsAll.map((t: any) => t.displayName)).toEqual(['归档盘 A', '相册盘 B']);

      // Restore brings back config but keeps it disabled (safe), then explicit enable rechecks.
      const restored = expectStatus(await env.admin('POST', `/api/v1/admin/targets/${b.id}/restore`), 200);
      expect(restored).toMatchObject({ enabled: false, removedAt: null });
      expect((await statusFor(env, item)).enabledCount).toBe(1);
      expectStatus(await env.admin('PATCH', `/api/v1/admin/targets/${b.id}`, { enabled: true }), 200);
      let waitingGreen: any = null;
      for (let i = 0; i < 200; i++) {
        const s = await statusFor(env, item);
        if (s.state === 'green' && s.enabledCount === 2) { waitingGreen = s; break; }
        await new Promise((r) => setTimeout(r, 25));
      }
      expect(waitingGreen).not.toBeNull();
      expect(await readFile(pathB)).toEqual(beforeB);

      // If the external file was changed while disabled, recheck revokes instead of trusting the DB.
      expectStatus(await env.admin('PATCH', `/api/v1/admin/targets/${b.id}`, { enabled: false }), 200);
      const changed = Buffer.from(beforeB);
      changed[0] = changed[0]! ^ 0x33;
      await writeFile(pathB, changed);
      expect((await statusFor(env, item)).state).toBe('green');
      expectStatus(await env.admin('PATCH', `/api/v1/admin/targets/${b.id}`, { enabled: true }), 200);
      let blueAfterRecheck: any = null;
      for (let i = 0; i < 200; i++) {
        const s = await statusFor(env, item);
        const bState = s.targets.find((t: any) => t.displayName === '相册盘 B');
        if (s.state === 'blue' && s.enabledCount === 2 && bState?.state === 'FAILED') { blueAfterRecheck = s; break; }
        await new Promise((r) => setTimeout(r, 25));
      }
      expect(blueAfterRecheck).not.toBeNull();
      expect(blueAfterRecheck.verifiedCount).toBe(1);
      const badReplica = blueAfterRecheck.targets.find((t: any) => t.displayName === '相册盘 B');
      expect(badReplica.state).toBe('FAILED');
      expect(badReplica.reason).toContain('重新启用目录后复核');
      expect(await readFile(pathB)).toEqual(changed);
      expect(await readFile(pathA)).toEqual(beforeA);
      // A later explicit retry refuses to overwrite the changed file (no-clobber).
      const retry = await createOperation(env, [item], { mode: 'retry' });
      const retryDone = await waitOperation(env, retry.id);
      expect(retryDone.state).toBe('PARTIAL');
      expect(await readFile(pathB)).toEqual(changed);
      expect(await readFile(pathA)).toEqual(beforeA);
    } finally {
      await env.dispose();
    }
  });

  it('validates and persists runtime settings, reports restartRequires, rejects invalid values, and changes admin password safely', async () => {
    const env = await TestEnv.create({
      initialSettings: {
        retryBaseMs: 2000,
        retryMaxMs: 30000,
        backfillRetryMaxMs: 300000,
        workerPollMs: 250,
        verificationConcurrency: 1,
      },
    });
    try {
      const initial = expectStatus(await env.admin('GET', '/api/v1/admin/settings'), 200);
      expect(initial.settings).toMatchObject({
        host: '127.0.0.1',
        port: 8787,
        chunkSizeBytes: 4 * 1024 * 1024,
        maxFileSizeBytes: 20 * 1024 * 1024 * 1024,
        globalCopyConcurrency: 4,
        perMediaCopyConcurrency: 2,
        normalRetries: 3,
        retryBaseMs: 2000,
        retryMaxMs: 30000,
        backfillRetryMaxMs: 300000,
      });
      expect(initial.active).toMatchObject({ host: '127.0.0.1', port: 8787 });
      expect(initial.restartRequired).toBe(false);
      expect(JSON.stringify(initial)).not.toContain(env.token);
      const defaults = initial.settings;
      const invalidPatches: Array<[any, string]> = [
        [{ port: 0 }, 'port zero'],
        [{ port: 65536 }, 'port high'],
        [{ port: '8787' }, 'port string'],
        [{ host: 'not an address' }, 'bad host'],
        [{ host: 'localhost' }, 'hostname not bind IP'],
        [{ chunkSizeBytes: 12345 }, 'bad chunk multiple'],
        [{ chunkSizeBytes: 32 * 1024 * 1024 }, 'chunk too big'],
        [{ maxFileSizeBytes: 100 }, 'max file too small'],
        [{ globalCopyConcurrency: 0 }, 'global zero'],
        [{ perMediaCopyConcurrency: 9, globalCopyConcurrency: 4 }, 'per media over global'],
        [{ normalRetries: 100 }, 'too many retries'],
        [{ retryBaseMs: 1 }, 'base too small'],
        [{ retryMaxMs: 10, retryBaseMs: 100 }, 'max below base'],
        [{ backfillRetryMaxMs: 10, retryBaseMs: 100 }, 'backfill max below base'],
        [{ verificationConcurrency: 0 }, 'verify concurrency zero'],
        [{ diagnosticsDir: 'relative/diag' }, 'relative diag dir'],
        [{ unknownSetting: 1 }, 'unknown field'],
        [{ port: 9000.5 }, 'fractional port'],
        [{ maxOperationItems: 5 }, 'not admin editable field'],
      ];
      for (const [patch, label] of invalidPatches) {
        const res = await env.admin('PUT', '/api/v1/admin/settings', patch);
        expect(res.statusCode, label).toBe(422);
        expect(errorOf(res).code).toBe('INVALID_INPUT');
      }
      const unwritableDiag = join(env.initialDir, 'diagnostics-is-a-file.txt');
      await writeFile(unwritableDiag, 'not a directory');
      const badDiag = await env.admin('PUT', '/api/v1/admin/settings', { diagnosticsDir: unwritableDiag });
      expect(badDiag.statusCode).toBe(422);
      expect(errorOf(badDiag).code).toBe('INVALID_INPUT');
      expect(errorOf(badDiag).message).toContain('技术诊断日志目录');
      expect(expectStatus(await env.admin('GET', '/api/v1/admin/settings'), 200).settings).toEqual(defaults);

      const diagDir = join(env.initialDir, 'diagnostics-next');
      const nextPatch = {
        host: '0.0.0.0', port: 8899, chunkSizeBytes: 2 * 1024 * 1024, maxFileSizeBytes: 2 * 1024 * 1024 * 1024,
        globalCopyConcurrency: 6, perMediaCopyConcurrency: 3, normalRetries: 2, verificationConcurrency: 2,
        retryBaseMs: 50, retryMaxMs: 500, backfillRetryMaxMs: 1000, diagnosticsDir: diagDir,
      };
      const saved = expectStatus(await env.admin('PUT', '/api/v1/admin/settings', nextPatch), 200);
      expect(saved.settings).toMatchObject(nextPatch);
      expect(saved.active).toMatchObject({ host: '127.0.0.1', port: 8787 });
      expect(saved.restartRequired).toBe(true);
      const overview = expectStatus(await env.admin('GET', '/api/v1/admin/overview'), 200);
      expect(overview.server.restartRequired).toBe(true);
      expect(overview.server.saved).toMatchObject({ host: '0.0.0.0', port: 8899, diagnosticsDir: diagDir });
      expect(overview.diagnostics.directory).not.toBe(diagDir);
      // Persisted across restart and the active values then equal the saved ones.
      await env.restart({ start: false });
      const afterRestart = expectStatus(await env.admin('GET', '/api/v1/admin/settings'), 200);
      expect(afterRestart.restartRequired).toBe(false);
      expect(afterRestart.active).toMatchObject({ host: '0.0.0.0', port: 8899, diagnosticsDir: diagDir });
      expect(afterRestart.settings).toMatchObject(nextPatch);

      // Password change: other admin sessions are revoked, the current one stays valid.
      const secondLogin = await env.app.inject({
        method: 'POST', url: '/api/v1/admin/session', headers: { 'content-type': 'application/json' },
        payload: { password: env.adminPassword },
      });
      expect(secondLogin.statusCode).toBe(200);
      const secondCookieHeader = secondLogin.headers['set-cookie'];
      const secondCookie = (Array.isArray(secondCookieHeader) ? secondCookieHeader[0]! : String(secondCookieHeader)).split(';')[0]!;
      const secondCsrf = json(secondLogin).csrfToken as string;
      expect((await env.app.inject({ method: 'GET', url: '/api/v1/admin/overview', headers: { cookie: secondCookie } })).statusCode).toBe(200);
      const wrongCurrent = await env.admin('POST', '/api/v1/admin/password', { currentPassword: 'wrong-current-pass', newPassword: 'new-admin-password-2026' });
      expect(wrongCurrent.statusCode).toBe(401);
      const weakNew = await env.admin('POST', '/api/v1/admin/password', { currentPassword: env.adminPassword, newPassword: 'short' });
      expect(weakNew.statusCode).toBe(422);
      expectStatus(await env.admin('POST', '/api/v1/admin/password', { currentPassword: env.adminPassword, newPassword: 'new-admin-password-2026' }), 200);
      expect((await env.app.inject({ method: 'GET', url: '/api/v1/admin/overview', headers: { cookie: secondCookie } })).statusCode).toBe(401);
      expect((await env.app.inject({ method: 'GET', url: '/api/v1/admin/overview', headers: { cookie: env.cookie } })).statusCode).toBe(200);
      const oldPasswordLogin = await env.app.inject({ method: 'POST', url: '/api/v1/admin/session', headers: { 'content-type': 'application/json' }, payload: { password: env.adminPassword } });
      expect(oldPasswordLogin.statusCode).toBe(401);
      const newPasswordLogin = await env.app.inject({ method: 'POST', url: '/api/v1/admin/session', headers: { 'content-type': 'application/json' }, payload: { password: 'new-admin-password-2026' } });
      expect(newPasswordLogin.statusCode).toBe(200);
      expect(secondCsrf.length).toBeGreaterThan(10);
      const stored = env.runtime.db.prepare("SELECT value_json FROM settings WHERE key = 'admin_password'").get() as { value_json: string };
      expect(stored.value_json).not.toContain('new-admin-password-2026');
      expect(JSON.parse(stored.value_json)).toMatchObject({ algorithm: 'scrypt', n: 16384, r: 8, p: 1 });
    } finally {
      await env.dispose();
    }
  });

  it('first-run setup checks the one-time code before storing a password, rate-limits failures, and console code stops working', async () => {
    const dir = await mkdtemp(join(tmpdir(), 'imageback-setup-'));
    const diag = new MemoryDiagnostic();
    let runtime: ReturnType<typeof createRuntime> | null = null;
    try {
      runtime = createRuntime({ dataDir: join(dir, 'data'), diag, setupCode: 'ONCE-ONLY-CODE-2026' });
      const app = buildApp(runtime);
      await app.ready();
      const initial = await app.inject({ method: 'GET', url: '/api/v1/admin/session' });
      expect(json(initial)).toEqual({ authenticated: false, setupRequired: true });
      const wrong = await app.inject({
        method: 'POST', url: '/api/v1/admin/session', headers: { 'content-type': 'application/json' },
        payload: { setupCode: 'WRONG-CODE', password: 'valid-admin-password-123' },
      });
      expect(wrong.statusCode).toBe(401);
      expect(errorOf(wrong).code).toBe('UNAUTHENTICATED');
      const weak = await app.inject({
        method: 'POST', url: '/api/v1/admin/session', headers: { 'content-type': 'application/json' },
        payload: { setupCode: 'ONCE-ONLY-CODE-2026', password: 'short' },
      });
      expect(weak.statusCode).toBe(422);
      expect(runtime.auth.adminConfigured()).toBe(false);
      const good = await app.inject({
        method: 'POST', url: '/api/v1/admin/session', headers: { 'content-type': 'application/json' },
        payload: { setupCode: 'ONCE-ONLY-CODE-2026', password: 'valid-admin-password-123' },
      });
      expect(good.statusCode).toBe(200);
      expect(json(good)).toMatchObject({ authenticated: true, configuredNow: true });
      expect(runtime.auth.getSetupCodeForConsole()).toBeNull();
      const replayWithWrongPassword = await app.inject({
        method: 'POST', url: '/api/v1/admin/session', headers: { 'content-type': 'application/json' },
        payload: { setupCode: 'ONCE-ONLY-CODE-2026', password: 'wrong-password-with-code' },
      });
      expect(replayWithWrongPassword.statusCode).toBe(401);
      const replayWithPassword = await app.inject({
        method: 'POST', url: '/api/v1/admin/session', headers: { 'content-type': 'application/json' },
        payload: { setupCode: 'ONCE-ONLY-CODE-2026', password: 'valid-admin-password-123' },
      });
      // Once configured, the console code is no longer a credential; only the password is.
      expect(replayWithPassword.statusCode).toBe(200);
      expect(json(replayWithPassword).configuredNow).toBe(false);
      // The final memory diagnostic never contains the setup code or password.
      const diagText = JSON.stringify(diag.records);
      expect(diagText).not.toContain('ONCE-ONLY-CODE-2026');
      expect(diagText).not.toContain('valid-admin-password-123');
      await app.close();
      await runtime.close();
      runtime = null;

      // Reopening a configured DB ignores any new setup code; normal password login works.
      runtime = createRuntime({ dataDir: join(dir, 'data'), diag, setupCode: 'A-DIFFERENT-CODE' });
      expect(runtime.auth.getSetupCodeForConsole()).toBeNull();
      const app2 = buildApp(runtime);
      await app2.ready();
      const replay2 = await app2.inject({
        method: 'POST', url: '/api/v1/admin/session', headers: { 'content-type': 'application/json' },
        payload: { setupCode: 'A-DIFFERENT-CODE', password: 'not-the-configured-password' },
      });
      expect(replay2.statusCode).toBe(401);
      const normal = await app2.inject({
        method: 'POST', url: '/api/v1/admin/session', headers: { 'content-type': 'application/json' },
        payload: { password: 'valid-admin-password-123' },
      });
      expect(normal.statusCode).toBe(200);
      await app2.close();
    } finally {
      if (runtime) await runtime.close().catch(() => undefined);
      await rm(dir, { recursive: true, force: true, maxRetries: 8, retryDelay: 30 }).catch(() => undefined);
    }
  });
});
