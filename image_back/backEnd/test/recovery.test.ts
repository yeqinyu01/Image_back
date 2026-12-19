import {
  access,
  appendFile,
  copyFile,
  mkdir,
  readFile,
  readdir,
  rm,
  stat,
  writeFile,
} from 'node:fs/promises';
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
  putChunk,
  sha256,
  statusFor,
  uploadWhole,
  waitFor,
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

describe('crash/restart recovery with real staging, target temp files and SQLite', () => {
  it('truncates an uncommitted staging tail, keeps the ledger at seq 0, cleans leftover target temp files, then resumes to a verified original', async () => {
    const env = await TestEnv.create({ start: false });
    try {
      const a = await env.addTarget('归档盘 A');
      const data = Buffer.alloc(4 * 1024 * 1024 + 1234);
      for (let i = 0; i < data.length; i += 4096) data[i] = (i / 4096) & 0xff;
      const item = { originalName: 'crash-tail.jpg', data };
      const op = await createOperation(env, [item]);
      const uploadId = op.items[0].uploadSessionId as string;
      const upload = env.runtime.db.prepare('SELECT staging_name, chunk_size FROM upload_sessions WHERE id = ?').get(uploadId) as {
        staging_name: string;
        chunk_size: number;
      };
      const staging = join(env.runtime.service.stagingDir, upload.staging_name);
      expect(upload.chunk_size).toBe(4 * 1024 * 1024);
      expect(expectStatus(await putChunk(env, uploadId, 0, data.subarray(0, upload.chunk_size)), 200)).toMatchObject({
        state: 'UPLOADING',
        receivedBytes: upload.chunk_size,
        nextChunk: 1,
      });
      // Crash after appending bytes but before the ledger/progress commit:
      // the durable ledger still says only bytes [0, chunkSize) are confirmed.
      const uncommittedTail = Buffer.from('UNCOMMITTED TAIL THAT MUST NOT BE COUNTED OR REUSED');
      await appendFile(staging, uncommittedTail);
      expect((await stat(staging)).size).toBe(upload.chunk_size + uncommittedTail.length);
      const tmpDir = join(a.path, '.imageback', 'tmp');
      await mkdir(tmpDir, { recursive: true });
      const staleTemp = join(tmpDir, 'leftover-interrupted.part');
      await writeFile(staleTemp, Buffer.from('partial untrusted target bytes'));

      // Real close + reopen and startup reconciliation.
      await env.restart({ start: true });
      expect(await exists(staleTemp)).toBe(false);
      const afterCrash = expectStatus(await env.client('GET', `/api/v1/uploads/${uploadId}`), 200);
      expect(afterCrash).toMatchObject({
        id: uploadId,
        state: 'UPLOADING',
        chunkSize: 4 * 1024 * 1024,
        receivedBytes: 4 * 1024 * 1024,
        nextChunk: 1,
      });
      expect((await stat(staging)).size).toBe(4 * 1024 * 1024);
      const stillOpen = await getOperation(env, op.id);
      expect(stillOpen.state).toBe('OPEN');
      expect(stillOpen.items[0]).toMatchObject({ state: 'WAITING_UPLOAD', errorCode: null });

      // App reconnects, asks for the committed checkpoint, sends only the rest and completes.
      const complete = await uploadWhole(env, uploadId, data);
      expect(expectStatus(complete, 200).state).toBe('COMPLETED');
      const done = await waitOperation(env, op.id);
      expect(done.state).toBe('COMPLETED');
      expect(await fileDigest(join(a.path, 'Camera', item.originalName))).toEqual({ size: data.length, sha256: sha256(data) });
      expect(await exists(staleTemp)).toBe(false);
    } finally {
      await env.dispose();
    }
  });

  it('fails an upload cleanly when committed staging bytes disappear, then allows a new upload for the same media object when no verified source exists', async () => {
    const env = await TestEnv.create({ start: false });
    try {
      const a = await env.addTarget('归档盘 A');
      const data = Buffer.from('staging loss recovery: this upload should fail then the App can upload the same bytes again');
      const item = { originalName: 'lost-staging.jpg', data };
      const op = await createOperation(env, [item]);
      const uploadId = op.items[0].uploadSessionId as string;
      const staging = join(env.runtime.service.stagingDir, `${uploadId}.part`);
      expect(expectStatus(await uploadWhole(env, uploadId, data), 200).state).toBe('COMPLETED');
      await rm(staging);
      await env.start();
      const terminal = await waitOperation(env, op.id);
      expect(terminal.state).toBe('FAILED');
      expect(terminal.items[0]).toMatchObject({
        action: 'upload',
        state: 'DOUBTFUL',
        errorCode: 'NO_SOURCE',
        verifiedCount: 0,
        enabledCount: 1,
      });
      expect(terminal.items[0].hint).toContain('仅完成 0/1 个目录');
      expect(await exists(join(a.path, 'Camera', item.originalName))).toBe(false);
      expect(expectStatus(await env.client('GET', `/api/v1/uploads/${uploadId}`), 200).state).toBe('COMPLETED');
      const log = expectStatus(await env.client('GET', `/api/v1/logs/${terminal.logId}`), 200);
      expect(log).toMatchObject({ successCount: 0 });
      expect(log.doubtful[0].name).toBe(item.originalName);
      expect(log.doubtful[0].reason).toContain('源副本');
      expect((await statusFor(env, item)).state).toBe('blue');

      // Existing media with zero verified sources and no usable staging is re-uploadable.
      const recovery = await createOperation(env, [item]);
      expect(recovery.items[0].action).toBe('upload');
      expect(recovery.items[0].uploadSessionId).not.toBe(uploadId);
      expect(expectStatus(await uploadWhole(env, recovery.items[0].uploadSessionId, data), 200).state).toBe('COMPLETED');
      const done = await waitOperation(env, recovery.id);
      expect(done.state).toBe('COMPLETED');
      expect(done.items[0]).toMatchObject({ action: 'upload', state: 'DONE', verifiedCount: 1, enabledCount: 1 });
      expect(await fileDigest(join(a.path, 'Camera', item.originalName))).toEqual({ size: data.length, sha256: sha256(data) });
      const rows = env.runtime.db.prepare('SELECT COUNT(*) AS media, (SELECT COUNT(*) FROM replicas) AS replicas FROM media').get();
      expect(rows).toEqual({ media: 1, replicas: 1 });
    } finally {
      await env.dispose();
    }
  });

  it('recovers a replica linked to its final name before the crash without rewriting it, and repairs only a genuinely missing terminal log', async () => {
    const env = await TestEnv.create({ start: false });
    try {
      const a = await env.addTarget('归档盘 A');
      const data = Buffer.from('crash after hard-link, before VERIFIED: file preflight must adopt it unchanged');
      const item = { originalName: 'linked-before-crash.jpg', data };
      const op = await createOperation(env, [item]);
      const uploadId = op.items[0].uploadSessionId as string;
      const staging = join(env.runtime.service.stagingDir, `${uploadId}.part`);
      expect(expectStatus(await uploadWhole(env, uploadId, data), 200).state).toBe('COMPLETED');
      const albumDir = join(a.path, 'Camera');
      await mkdir(albumDir, { recursive: true });
      const formal = join(albumDir, item.originalName);
      await copyFile(staging, formal);
      // Simulate the exact crash window: final name exists and matches, but DB
      // still has the old COPYING lease and no VERIFIED fields.
      env.runtime.db.prepare(
        `UPDATE replicas SET state = 'COPYING', attempts = 1, lease_owner = 'crashed-worker',
           lease_until = 1, last_error_code = NULL, last_error_message = NULL,
           verified_at = NULL, verified_size = NULL, verified_sha256 = NULL, verified_by_operation_id = NULL
         WHERE media_id = (SELECT id FROM media WHERE original_name = ?)`,
      ).run(item.originalName);
      const tmpDir = join(a.path, '.imageback', 'tmp');
      await mkdir(tmpDir, { recursive: true });
      const stale = join(tmpDir, 'crashed-replica.part');
      await writeFile(stale, data);
      // On Windows copyFile creates a new file; use its actual stat before restart.
      const formalBefore = await fileStats(formal);
      await env.start();
      const done = await waitOperation(env, op.id);
      expect(done.state).toBe('COMPLETED');
      expect(done.items[0]).toMatchObject({ state: 'DONE', verifiedCount: 1, enabledCount: 1 });
      const formalAfter = await fileStats(formal);
      expect(formalAfter.ino).toBe(formalBefore.ino);
      expect(formalAfter.mtimeMs).toBe(formalBefore.mtimeMs);
      expect(await readFile(formal)).toEqual(data);
      expect(await exists(stale)).toBe(false);
      const log = expectStatus(await env.client('GET', `/api/v1/logs/${done.logId}`), 200);
      expect(log).toMatchObject({ kind: 'manual', successCount: 1, doubtful: [] });
      const r = env.runtime.db.prepare(
        'SELECT state, attempts, verified_by_operation_id, verified_at FROM replicas WHERE target_id = ?',
      ).get(a.id) as any;
      expect(r.state).toBe('VERIFIED');
      expect(r.verified_at).toEqual(expect.any(Number));
      expect(r.verified_by_operation_id).toBe(op.id);

      // Simulate an operation finalized without a log (log_generated_at NULL);
      // startup reconciliation generates the missing log exactly once.
      const oldLogId = done.logId;
      env.runtime.db.prepare('DELETE FROM backup_logs WHERE id = ?').run(oldLogId);
      env.runtime.db.prepare('UPDATE operations SET log_generated_at = NULL WHERE id = ?').run(op.id);
      const finalizedBefore = (env.runtime.db.prepare('SELECT finalized_at, updated_at FROM operations WHERE id = ?').get(op.id)) as any;
      await env.restart({ start: true });
      const repairedOp = expectStatus(await env.client('GET', `/api/v1/operations/${op.id}`), 200);
      expect(repairedOp.logId).toEqual(expect.any(String));
      expect(repairedOp.logId).not.toBe(oldLogId);
      expect(repairedOp.state).toBe('COMPLETED');
      expect(repairedOp.finalizedAt).toBe(finalizedBefore.finalized_at);
      expect(repairedOp.updatedAt).toBe(finalizedBefore.updated_at);
      const repairedLog = expectStatus(await env.client('GET', `/api/v1/logs/${repairedOp.logId}`), 200);
      expect(repairedLog).toMatchObject({ kind: 'manual', successCount: 1, doubtful: [] });
      expect(env.runtime.db.prepare('SELECT COUNT(*) AS n FROM backup_logs WHERE operation_id = ?').get(op.id)).toEqual({ n: 1 });

      // Once generated (then deleted), log_generated_at remains non-null and
      // restart must not regenerate it again.
      expect((await env.client('DELETE', `/api/v1/logs/${repairedOp.logId}`)).statusCode).toBe(200);
      await env.restart({ start: true });
      expect(expectStatus(await env.client('GET', `/api/v1/operations/${op.id}`), 200).logId).toBeNull();
      expect(env.runtime.db.prepare('SELECT COUNT(*) AS n FROM backup_logs WHERE operation_id = ?').get(op.id)).toEqual({ n: 0 });
      expect(env.runtime.db.prepare('SELECT COUNT(*) AS n FROM operations WHERE id = ? AND log_generated_at IS NOT NULL').get(op.id)).toEqual({ n: 1 });
    } finally {
      await env.dispose();
    }
  });
});
