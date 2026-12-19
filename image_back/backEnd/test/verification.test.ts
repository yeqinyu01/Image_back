import { readFile, rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  TestEnv,
  createOperation,
  errorOf,
  expectStatus,
  fileStats,
  json,
  sha256,
  statusFor,
  uploadWhole,
  waitFor,
  waitOperation,
} from './helpers.js';

const DATA = Buffer.from('verification fixture: real bytes for two targets and external tamper checks');
const ITEM = { originalName: 'verify-me.jpg', data: DATA };

async function verifyUntilDone(env: TestEnv, mediaId: string): Promise<any> {
  const started = expectStatus(await env.client('POST', `/api/v1/media/${mediaId}/verify`, {}), 200);
  expect(typeof started.verificationId).toBe('string');
  const first = expectStatus(await env.client('GET', `/api/v1/verifications/${started.verificationId}`), 200);
  expect(['QUEUED', 'RUNNING', 'COMPLETED']).toContain(first.state);
  expect(first).toMatchObject({ id: started.verificationId, mediaId });
  return waitFor(async () => {
    const v = expectStatus(await env.client('GET', `/api/v1/verifications/${started.verificationId}`), 200);
    return v.state === 'COMPLETED' ? v : null;
  }, { label: `verification ${started.verificationId}` });
}

describe('asynchronous verify against real formal files, revocation, and repair retry', () => {
  it('passes with no findings/log when intact, revokes a deleted target into blue + verify log, and restores only the missing target on retry', async () => {
    const env = await TestEnv.create({ start: false });
    try {
      const a = await env.addTarget('归档盘 A');
      const b = await env.addTarget('相册盘 B');
      const op = await createOperation(env, [ITEM]);
      expect(expectStatus(await uploadWhole(env, op.items[0].uploadSessionId, DATA)!, 200).state).toBe('COMPLETED');
      await env.start();
      const done = await waitOperation(env, op.id);
      expect(done.state).toBe('COMPLETED');
      const green = await statusFor(env, ITEM);
      expect(green).toMatchObject({ state: 'green', verifiedCount: 2, enabledCount: 2 });
      const mediaId = green.mediaId as string;
      const pathA = join(a.path, 'Camera', ITEM.originalName);
      const pathB = join(b.path, 'Camera', ITEM.originalName);
      const statsA = await fileStats(pathA);
      const statsB = await fileStats(pathB);
      expect(expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200).logs).toHaveLength(1);

      const absent = await env.client('POST', '/api/v1/media/not-a-real-media/verify', {});
      expect(absent.statusCode).toBe(404);
      expect(errorOf(absent).code).toBe('NOT_FOUND');

      const healthy = await verifyUntilDone(env, mediaId);
      expect(healthy).toMatchObject({ state: 'COMPLETED', findings: [] });
      expect((await statusFor(env, ITEM)).state).toBe('green');
      expect(expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200).logs).toHaveLength(1);
      expect((await fileStats(pathA)).ino).toBe(statsA.ino);
      expect((await fileStats(pathA)).mtimeMs).toBe(statsA.mtimeMs);

      // External deletion of target B's formal file.
      await rm(pathB);
      const missing = await verifyUntilDone(env, mediaId);
      expect(missing.state).toBe('COMPLETED');
      expect(missing.findings.length).toBe(1);
      expect(missing.findings[0]).toContain('相册盘 B');
      expect(missing.findings[0]).toContain('不存在');
      expect(missing.findings[0]).toContain('撤销');
      const blue = await statusFor(env, ITEM);
      expect(blue).toMatchObject({ state: 'blue', verifiedCount: 1, enabledCount: 2, mediaId });
      const targetB = blue.targets.find((t: any) => t.displayName === '相册盘 B');
      expect(targetB.state).toBe('FAILED');
      expect(targetB.reason).toContain('缺失');
      expect(targetB.reason).toContain('撤销');
      expect(blue.targets.find((t: any) => t.displayName === '归档盘 A').state).toBe('VERIFIED');
      expect(await readFile(pathA)).toEqual(DATA);
      const revRow = env.runtime.db.prepare(
        'SELECT state, last_error_code, verified_at, verified_by_operation_id, verified_sha256 FROM replicas WHERE media_id = ? AND target_id = ?',
      ).get(mediaId, b.id) as any;
      expect(revRow.state).toBe('FAILED');
      expect(revRow.last_error_code).toBe('VERIFY_MISSING');
      expect(revRow.verified_at).toBeNull();
      expect(revRow.verified_sha256).toBeNull();
      expect(revRow.verified_by_operation_id).toBeNull();

      const logsAfterRevoke = expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200).logs;
      expect(logsAfterRevoke).toHaveLength(2);
      const verifyLog = logsAfterRevoke.find((l: any) => l.kind === 'verify');
      expect(verifyLog).toMatchObject({ successCount: 0 });
      expect(verifyLog.doubtful).toHaveLength(1);
      expect(verifyLog.doubtful[0].name).toBe(ITEM.originalName);
      expect(verifyLog.doubtful[0].reason).toContain('1 个目录');
      expect(verifyLog.doubtful[0].reason).toContain('撤销');
      expect(verifyLog.notes.join('\n')).toContain('撤销');
      expect(JSON.stringify(verifyLog)).not.toContain('VERIFY_MISSING');
      expect(JSON.stringify(verifyLog)).not.toContain('相册盘 B');
      expect(JSON.stringify(verifyLog)).not.toContain(sha256(DATA));
      // The prior normal operation/log/status fact was not rewritten by verify.
      const originalStill = expectStatus(await env.client('GET', `/api/v1/operations/${op.id}`), 200);
      expect(originalStill).toMatchObject({ state: 'COMPLETED', logId: done.logId });
      expect(expectStatus(await env.client('GET', `/api/v1/logs/${done.logId}`), 200)).toMatchObject({ successCount: 1 });

      // Retry only the revoked target B from the still-verified target A.
      const retry = await createOperation(env, [ITEM], { mode: 'retry' });
      expect(retry.items[0]).toMatchObject({
        action: 'reuse',
        state: 'REPLICATING',
        verifiedCount: 1,
        enabledCount: 2,
      });
      const repaired = await waitOperation(env, retry.id);
      expect(repaired.state).toBe('COMPLETED');
      expect(repaired.items[0]).toMatchObject({ state: 'DONE', verifiedCount: 2, enabledCount: 2 });
      expect(await readFile(pathB)).toEqual(DATA);
      expect(await readFile(pathA)).toEqual(DATA);
      const statsAAfter = await fileStats(pathA);
      expect(statsAAfter.ino).toBe(statsA.ino);
      expect(statsAAfter.mtimeMs).toBe(statsA.mtimeMs);
      expect((await statusFor(env, ITEM)).state).toBe('green');
      const retryLog = expectStatus(await env.client('GET', `/api/v1/logs/${repaired.logId}`), 200);
      expect(retryLog).toMatchObject({ kind: 'retry', successCount: 1, doubtful: [] });
      expect(typeof statsB.ino).toBe('number');
    } finally {
      await env.dispose();
    }
  });

  it('detects same-size content tampering, keeps the tampered file untouched, and a retry refuses to overwrite it', async () => {
    const env = await TestEnv.create();
    try {
      const a = await env.addTarget('归档盘 A');
      const b = await env.addTarget('相册盘 B');
      const op = await createOperation(env, [ITEM]);
      expect(expectStatus(await uploadWhole(env, op.items[0].uploadSessionId, DATA)!, 200).state).toBe('COMPLETED');
      await env.start();
      expect((await waitOperation(env, op.id)).state).toBe('COMPLETED');
      const mediaId = (await statusFor(env, ITEM)).mediaId as string;
      const pathB = join(b.path, 'Camera', ITEM.originalName);
      const tampered = Buffer.from(DATA);
      tampered[tampered.length - 1] = tampered[tampered.length - 1]! ^ 0x5a;
      expect(tampered.length).toBe(DATA.length);
      expect(tampered.equals(DATA)).toBe(false);
      await writeFile(pathB, tampered);

      const verified = await verifyUntilDone(env, mediaId);
      expect(verified.findings).toHaveLength(1);
      expect(verified.findings[0]).toContain('相册盘 B');
      expect(verified.findings[0]).toContain('内容');
      expect(verified.findings[0]).toContain('不一致');
      expect(await readFile(pathB)).toEqual(tampered);
      expect(await readFile(join(a.path, 'Camera', ITEM.originalName))).toEqual(DATA);
      expect(await statusFor(env, ITEM)).toMatchObject({ state: 'blue', verifiedCount: 1, enabledCount: 2 });
      const verifyLog = expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200).logs.find((l: any) => l.kind === 'verify');
      expect(verifyLog).toMatchObject({ successCount: 0 });
      expect(verifyLog.doubtful[0].name).toBe(ITEM.originalName);

      // No-clobber rule wins over repair retry: the differing formal file is not replaced or renamed.
      const retry = await createOperation(env, [ITEM], { mode: 'retry' });
      expect(retry.items[0].action).toBe('reuse');
      const terminal = await waitOperation(env, retry.id);
      expect(terminal.state).toBe('PARTIAL');
      expect(terminal.items[0]).toMatchObject({ action: 'reuse', state: 'DOUBTFUL', verifiedCount: 1, enabledCount: 2 });
      expect(terminal.items[0].errorCode).toBe('NAME_CONTENT_CONFLICT');
      expect(terminal.items[0].hint).toContain('仅完成 1/2 个目录');
      expect(await readFile(pathB)).toEqual(tampered);
      expect(await readFile(join(a.path, 'Camera', ITEM.originalName))).toEqual(DATA);
      const retryLog = expectStatus(await env.client('GET', `/api/v1/logs/${terminal.logId}`), 200);
      expect(retryLog).toMatchObject({ kind: 'retry', successCount: 0 });
      expect(retryLog.doubtful[0].name).toBe(ITEM.originalName);
      expect(retryLog.doubtful[0].reason).toContain('未覆盖');
      expect((await statusFor(env, ITEM)).state).toBe('blue');
    } finally {
      await env.dispose();
    }
  });
});
