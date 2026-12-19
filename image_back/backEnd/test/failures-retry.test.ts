import { access, readFile, readdir, rename, stat } from 'node:fs/promises';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  TestEnv,
  createOperation,
  errorOf,
  expectStatus,
  fileDigest,
  fileStats,
  getOperation,
  json,
  operationItem,
  sha256,
  statusFor,
  uploadWhole,
  waitOperation,
} from './helpers.js';

async function exists(path: string): Promise<boolean> {
  try {
    await access(path);
    return true;
  } catch {
    return false;
  }
}

describe('failure isolation, hash/name integrity, and manual retry', () => {
  it('rejects a whole-file hash mismatch without media/replica/files and allows a fresh retry operation', async () => {
    const env = await TestEnv.create();
    try {
      const a = await env.addTarget('归档盘 A');
      const data = Buffer.from('real image payload bytes that will be uploaded to prove whole-file verification');
      const wrongSha = sha256(Buffer.concat([data, Buffer.from('different')]));
      const op = await createOperation(env, [
        { originalName: 'hash-mismatch.jpg', data, sha256: wrongSha },
      ]);
      expect(op.items[0].action).toBe('upload');
      const uploadId = op.items[0].uploadSessionId;
      const complete = await uploadWhole(env, uploadId, data);
      expect(complete!.statusCode).toBe(422);
      expect(errorOf(complete!)).toMatchObject({ code: 'HASH_MISMATCH', retryable: false });
      expect(expectStatus(await env.client('GET', `/api/v1/uploads/${uploadId}`), 200)).toMatchObject({
        state: 'FAILED',
        receivedBytes: data.length,
      });
      const failed = expectStatus(await env.client('GET', `/api/v1/operations/${op.id}`), 200);
      expect(failed.state).toBe('FAILED');
      expect(failed.logId).toEqual(expect.any(String));
      expect(failed.items[0]).toMatchObject({
        action: 'upload',
        state: 'DOUBTFUL',
        errorCode: 'HASH_MISMATCH',
      });
      expect(failed.items[0].hint).toContain('不一致');
      expect(await exists(join(a.path, 'Camera', 'hash-mismatch.jpg'))).toBe(false);
      const tables = env.runtime.db.prepare(
        'SELECT (SELECT COUNT(*) FROM media) AS media, (SELECT COUNT(*) FROM replicas) AS replicas',
      ).get() as { media: number; replicas: number };
      expect(tables).toEqual({ media: 0, replicas: 0 });
      const log = expectStatus(await env.client('GET', `/api/v1/logs/${failed.logId}`), 200);
      expect(log).toMatchObject({ kind: 'manual', successCount: 0 });
      expect(log.doubtful).toHaveLength(1);
      expect(log.doubtful[0].name).toBe('hash-mismatch.jpg');
      expect(JSON.stringify(log)).not.toContain(wrongSha);
      // Retrying complete is a stable semantic error, not a success.
      const again = await env.client('POST', `/api/v1/uploads/${uploadId}/complete`, {});
      expect(again.statusCode).toBe(422);
      expect(errorOf(again).code).toBe('HASH_MISMATCH');
      expect((await statusFor(env, { originalName: 'hash-mismatch.jpg', data })).state).toBe('blue');

      await env.start();
      const retry = await createOperation(env, [{ originalName: 'hash-mismatch.jpg', data }]);
      expect(retry.items[0].action).toBe('upload');
      expect(retry.items[0].uploadSessionId).not.toBe(uploadId);
      expect(expectStatus(await uploadWhole(env, retry.items[0].uploadSessionId, data)!, 200).state).toBe('COMPLETED');
      const done = await waitOperation(env, retry.id);
      expect(done.state).toBe('COMPLETED');
      expect(expectStatus(await env.client('GET', `/api/v1/logs/${done.logId}`), 200)).toMatchObject({
        successCount: 1,
        doubtful: [],
      });
      expect(await fileDigest(join(a.path, 'Camera', 'hash-mismatch.jpg'))).toEqual({
        size: data.length,
        sha256: sha256(data),
      });
    } finally {
      await env.dispose();
    }
  });

  it('refuses same-album/same-name different-content at completion and never overwrites the winning original', async () => {
    const env = await TestEnv.create();
    try {
      const a = await env.addTarget('归档盘 A');
      const original = Buffer.from('original bytes for the winning concurrent upload');
      const conflicting = Buffer.from('different bytes that race for the same album and filename');
      // Two operations are accepted before either object exists.
      const first = await createOperation(env, [{ originalName: 'same-name.jpg', data: original }]);
      const second = await createOperation(env, [{ originalName: 'same-name.jpg', data: conflicting }]);
      expect(first.items[0].action).toBe('upload');
      expect(second.items[0].action).toBe('upload');
      expect(first.items[0].uploadSessionId).not.toBe(second.items[0].uploadSessionId);

      expect(expectStatus(await uploadWhole(env, first.items[0].uploadSessionId, original)!, 200).state).toBe('COMPLETED');
      const losing = await uploadWhole(env, second.items[0].uploadSessionId, conflicting);
      expect(losing!.statusCode).toBe(409);
      expect(errorOf(losing!)).toMatchObject({ code: 'NAME_CONTENT_CONFLICT', retryable: false });
      const losingSession = expectStatus(await env.client('GET', `/api/v1/uploads/${second.items[0].uploadSessionId}`), 200);
      expect(losingSession.state).toBe('FAILED');
      const losingOp = expectStatus(await env.client('GET', `/api/v1/operations/${second.id}`), 200);
      expect(losingOp).toMatchObject({ state: 'FAILED' });
      expect(losingOp.items[0]).toMatchObject({ action: 'conflict', state: 'DOUBTFUL', errorCode: 'NAME_CONTENT_CONFLICT' });
      const losingLog = expectStatus(await env.client('GET', `/api/v1/logs/${losingOp.logId}`), 200);
      expect(losingLog).toMatchObject({ successCount: 0 });
      expect(losingLog.doubtful[0].name).toBe('same-name.jpg');
      expect(losingLog.doubtful[0].reason).toContain('同名');

      await env.start();
      const done = await waitOperation(env, first.id);
      expect(done.state).toBe('COMPLETED');
      expect(await readFile(join(a.path, 'Camera', 'same-name.jpg'))).toEqual(original);
      expect((await readdir(join(a.path, 'Camera'))).filter((name) => name.startsWith('same-name'))).toEqual(['same-name.jpg']);

      const oldStatus = await statusFor(env, { originalName: 'same-name.jpg', data: original });
      expect(oldStatus).toMatchObject({ state: 'green', verifiedCount: 1, enabledCount: 1, conflict: false });
      const newStatus = await statusFor(env, { originalName: 'same-name.jpg', data: conflicting });
      expect(newStatus).toMatchObject({ state: 'blue', verifiedCount: 0, enabledCount: 1, conflict: true, mediaId: null });
      expect(newStatus.targets[0].state).toBe('FAILED');

      // Creating a new operation for the conflicting bytes is refused as a conflict item, not an overwrite.
      const after = await createOperation(env, [{ originalName: 'same-name.jpg', data: conflicting }]);
      expect(after.state).toBe('FAILED');
      expect(after.items[0]).toMatchObject({ action: 'conflict', state: 'DOUBTFUL', errorCode: 'NAME_CONTENT_CONFLICT' });
      expect(await readFile(join(a.path, 'Camera', 'same-name.jpg'))).toEqual(original);
      expect(JSON.stringify(expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200))).not.toContain(sha256(original));
    } finally {
      await env.dispose();
    }
  });

  it('keeps A/B verified when target C is offline, logs 0 successes and 2/3 doubt, then retries only C and goes green', async () => {
    const env = await TestEnv.create();
    try {
      const a = await env.addTarget('归档盘 A');
      const b = await env.addTarget('相册盘 B');
      const c = await env.addTarget('离线盘 C');
      const data = Buffer.from('partial failure fixture: 2 of 3 directories must verify independently');
      const item = { originalName: 'partial.jpg', data };
      const op = await createOperation(env, [item]);
      expect(expectStatus(await uploadWhole(env, op.items[0].uploadSessionId, data)!, 200).state).toBe('COMPLETED');
      const brokenRoot = `${c.path}.offline`;
      await rename(c.path, brokenRoot);
      await env.start();

      const terminal = await waitOperation(env, op.id);
      expect(terminal.state).toBe('PARTIAL');
      expect(terminal.items[0].state).toBe('DOUBTFUL');
      expect(terminal.items[0].verifiedCount).toBe(2);
      expect(terminal.items[0].enabledCount).toBe(3);
      expect(terminal.items[0].errorCode).toBe('TARGET_UNAVAILABLE');
      expect(terminal.items[0].hint).toContain('仅完成 2/3 个目录');
      const targets = Object.fromEntries(terminal.items[0].targets.map((t: any) => [t.displayName, t]));
      expect(targets['归档盘 A'].state).toBe('VERIFIED');
      expect(targets['相册盘 B'].state).toBe('VERIFIED');
      expect(targets['离线盘 C'].state).toBe('FAILED');
      expect(targets['离线盘 C'].reason).toContain('不可用');
      const log = expectStatus(await env.client('GET', `/api/v1/logs/${terminal.logId}`), 200);
      expect(log).toMatchObject({ kind: 'manual', successCount: 0 });
      expect(log.doubtful).toHaveLength(1);
      expect(log.doubtful[0].name).toBe('partial.jpg');
      expect(log.doubtful[0].reason).toContain('仅完成 2/3 个目录');
      expect(log.notes.join('\n')).toContain('有 1 项未全部校验');
      expect(JSON.stringify(log)).not.toContain(c.path);

      expect(await readFile(join(a.path, 'Camera', 'partial.jpg'))).toEqual(data);
      expect(await readFile(join(b.path, 'Camera', 'partial.jpg'))).toEqual(data);
      expect(await exists(join(brokenRoot, 'Camera', 'partial.jpg'))).toBe(false);
      const partialStatus = await statusFor(env, item);
      expect(partialStatus).toMatchObject({ state: 'blue', verifiedCount: 2, enabledCount: 3, conflict: false });
      expect(partialStatus.targets.map((t: any) => t.state)).toEqual(['VERIFIED', 'VERIFIED', 'FAILED']);
      const replicaC = env.runtime.db.prepare(
        'SELECT r.state, r.attempts, r.next_attempt_at FROM replicas r JOIN backup_targets t ON t.id = r.target_id WHERE t.display_name = ?',
      ).get('离线盘 C') as { state: string; attempts: number; next_attempt_at: number | null };
      expect(replicaC.state).toBe('FAILED');
      expect(replicaC.attempts).toBe(3);
      expect(replicaC.next_attempt_at).toBeNull();

      const statsA = await fileStats(join(a.path, 'Camera', 'partial.jpg'));
      const statsB = await fileStats(join(b.path, 'Camera', 'partial.jpg'));
      await rename(brokenRoot, c.path);
      const retry = await createOperation(env, [item], { mode: 'retry' });
      expect(retry).toMatchObject({ kind: 'retry', mode: 'retry', state: 'RUNNING' });
      expect(retry.items[0]).toMatchObject({
        action: 'reuse',
        state: 'REPLICATING',
        uploadSessionId: null,
        verifiedCount: 2,
        enabledCount: 3,
      });
      const done = await waitOperation(env, retry.id);
      expect(done.state).toBe('COMPLETED');
      expect(done.items[0]).toMatchObject({ action: 'reuse', state: 'DONE', verifiedCount: 3, enabledCount: 3 });
      const green = await statusFor(env, item);
      expect(green).toMatchObject({ state: 'green', verifiedCount: 3, enabledCount: 3 });
      expect(await fileDigest(join(c.path, 'Camera', 'partial.jpg'))).toEqual({
        size: data.length,
        sha256: sha256(data),
      });
      // Successful targets were never rewritten by the retry.
      expect((await fileStats(join(a.path, 'Camera', 'partial.jpg'))).ino).toBe(statsA.ino);
      expect((await fileStats(join(a.path, 'Camera', 'partial.jpg'))).mtimeMs).toBe(statsA.mtimeMs);
      expect((await fileStats(join(b.path, 'Camera', 'partial.jpg'))).ino).toBe(statsB.ino);
      expect((await fileStats(join(b.path, 'Camera', 'partial.jpg'))).mtimeMs).toBe(statsB.mtimeMs);
      const retryLog = expectStatus(await env.client('GET', `/api/v1/logs/${done.logId}`), 200);
      expect(retryLog).toMatchObject({ kind: 'retry', successCount: 1, doubtful: [] });
      expect(retryLog.notes.join('\n')).toContain('手动重试');
      expect(expectStatus(await env.client('GET', `/api/v1/logs/${terminal.logId}`), 200)).toMatchObject({ successCount: 0 });
    } finally {
      await env.dispose();
    }
  });

  it('rejects new operations when no target is enabled and reports unavailable without a denominator', async () => {
    const env = await TestEnv.create();
    try {
      const item = { originalName: 'nothing.jpg', data: Buffer.from('no targets configured') };
      const blocked = await env.client('POST', '/api/v1/operations', {
        albumName: 'Camera',
        mode: 'manual',
        requestedCount: null,
        items: [operationItem(item, 0)],
      }, { 'idempotency-key': crypto.randomUUID() });
      expect(blocked.statusCode).toBe(409);
      expect(errorOf(blocked)).toMatchObject({ code: 'NO_ENABLED_TARGETS', retryable: false });
      expect(expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200).logs).toHaveLength(0);
      const missing = await statusFor(env, item);
      expect(missing).toMatchObject({ state: 'unavailable', verifiedCount: 0, enabledCount: 0, targets: [] });
    } finally {
      await env.dispose();
    }
  });
});
