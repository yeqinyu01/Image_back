import { access, readFile, rename, rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { ManualClock } from '../src/clock.js';
import {
  TestEnv,
  createOperation,
  errorOf,
  expectStatus,
  fileDigest,
  fileStats,
  json,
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

const DATA = Buffer.from('old photo to be backfilled from an already verified source copy: 2026-12-19');
const ITEM = { originalName: 'backfill-old.jpg', data: DATA };

describe('old-file backfill: durable schedule, automatic expiry, retries, restart and cancellation', () => {
  it('only copies missing old replicas at the due time, expires on completion, rejects the invalidated time, and survives restart', async () => {
    const clock = new ManualClock(1_800_000_000_000);
    const env = await TestEnv.create({ clock, start: false });
    try {
      const a = await env.addTarget('归档盘 A');
      const b = await env.addTarget('相册盘 B');
      const initial = await createOperation(env, [ITEM]);
      expect(expectStatus(await uploadWhole(env, initial.items[0].uploadSessionId, DATA)!, 200).state).toBe('COMPLETED');
      await env.start();
      const normalDone = await waitOperation(env, initial.id);
      expect(normalDone.state).toBe('COMPLETED');
      expect((await statusFor(env, ITEM)).state).toBe('green');

      const c = await env.addTarget('新增盘 C');
      const statusAfterAdding = await statusFor(env, ITEM);
      expect(statusAfterAdding).toMatchObject({ state: 'blue', verifiedCount: 2, enabledCount: 3 });
      expect(statusAfterAdding.targets.map((t: any) => t.displayName)).toEqual(['归档盘 A', '相册盘 B', '新增盘 C']);
      // No automatic filling outside an explicit backfill plan, even with workers polling.
      await new Promise((resolve) => setTimeout(resolve, 180));
      expect(await exists(join(c.path, 'Camera', ITEM.originalName))).toBe(false);
      const statsA0 = await fileStats(join(a.path, 'Camera', ITEM.originalName));
      const statsB0 = await fileStats(join(b.path, 'Camera', ITEM.originalName));

      const startAt = clock.now() + 60_000;
      const scheduled = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt }),
        200,
      );
      expect(scheduled).toMatchObject({
        enabled: true,
        startAt,
        invalidatedStartAt: null,
        plan: { state: 'SCHEDULED', startAt, startedAt: null, finishedAt: null, attentionMessage: null },
        lastResult: null,
      });
      const planId = scheduled.plan.id;
      expect(typeof planId).toBe('string');
      await new Promise((resolve) => setTimeout(resolve, 100));
      expect(expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200).plan.state).toBe('SCHEDULED');
      expect(await exists(join(c.path, 'Camera', ITEM.originalName))).toBe(false);

      // Simulate downtime across the due instant: reopen without starting workers,
      // advance the injected clock, then start the real runtime.
      await env.restart({ start: false });
      clock.advance(60_000);
      await env.start();
      const done = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.state === 'COMPLETED' ? bf : null;
      }, { label: 'backfill completed after overdue restart' });
      expect(done).toMatchObject({
        enabled: false,
        startAt,
        invalidatedStartAt: startAt,
        plan: { id: planId, state: 'COMPLETED', startAt, attentionMessage: null },
      });
      expect(done.plan.startedAt).toBeGreaterThanOrEqual(startAt);
      expect(done.plan.finishedAt).toBeGreaterThanOrEqual(done.plan.startedAt);
      expect(done.lastResult).toMatchObject({ kind: 'backfill', successCount: 1, doubtful: [] });
      expect(done.lastResult.notes.join('\n')).toContain('旧文件补齐已完成');
      expect(done.lastResult.notes.join('\n')).toContain('开关和时间已失效');
      expect(done.updatedAt).toBeGreaterThanOrEqual(done.plan.finishedAt);
      expect(done.updatedAt).toBe(clock.now());

      expect(await fileDigest(join(c.path, 'Camera', ITEM.originalName))).toEqual({
        size: DATA.length,
        sha256: sha256(DATA),
      });
      const statsA1 = await fileStats(join(a.path, 'Camera', ITEM.originalName));
      const statsB1 = await fileStats(join(b.path, 'Camera', ITEM.originalName));
      expect(statsA1.ino).toBe(statsA0.ino);
      expect(statsA1.mtimeMs).toBe(statsA0.mtimeMs);
      expect(statsB1.ino).toBe(statsB0.ino);
      expect(statsB1.mtimeMs).toBe(statsB0.mtimeMs);
      expect((await statusFor(env, ITEM)).state).toBe('green');

      const logs = expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200).logs;
      expect(logs.filter((l: any) => l.kind === 'backfill')).toHaveLength(1);
      expect(logs.find((l: any) => l.id === done.lastResult.id)).toEqual(done.lastResult);
      expect(JSON.stringify(logs)).not.toContain(sha256(DATA));

      // The completed time is invalidated: it cannot be revived by reopening the switch alone.
      const oldTime = await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt });
      expect(oldTime.statusCode).toBe(409);
      expect(errorOf(oldTime)).toMatchObject({ code: 'BACKFILL_TIME_UNCHANGED', retryable: false });
      const stored = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
      expect(stored.enabled).toBe(false);
      expect(stored.invalidatedStartAt).toBe(startAt);
      expect(stored.plan.id).toBe(planId);
      expect((await statusFor(env, ITEM)).state).toBe('green');

      // A new time creates a new plan; a plan with no missing old replicas still
      // produces one clearly-worded backfill log and expires immediately when due.
      clock.advance(5000);
      const newStart = clock.now() + 1000;
      const secondPlan = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt: newStart }),
        200,
      );
      expect(secondPlan.plan.id).not.toBe(planId);
      expect(secondPlan.plan.state).toBe('SCHEDULED');
      expect(secondPlan.enabled).toBe(true);
      // Changing the time while enabled supersedes the scheduled plan.
      const thirdStart = newStart + 500;
      const replaced = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt: thirdStart }),
        200,
      );
      expect(replaced.plan.id).not.toBe(secondPlan.plan.id);
      const oldPlan = env.runtime.db.prepare('SELECT state, finished_at FROM backfill_plans WHERE id = ?').get(secondPlan.plan.id) as {
        state: string;
        finished_at: number | null;
      };
      expect(oldPlan.state).toBe('CANCELLED');
      expect(oldPlan.finished_at).toBe(clock.now());
      clock.advance(1500);
      const noopDone = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === replaced.plan.id && bf.plan.state === 'COMPLETED' ? bf : null;
      }, { label: 'noop backfill completion' });
      expect(noopDone.enabled).toBe(false);
      expect(noopDone.invalidatedStartAt).toBe(thirdStart);
      expect(noopDone.lastResult).toMatchObject({ kind: 'backfill', successCount: 0, doubtful: [] });
      expect(noopDone.lastResult.notes.join('\n')).toContain('没有需要补齐');
      expect(done.lastResult.id).not.toBe(noopDone.lastResult.id);
    } finally {
      await env.dispose();
    }
  });

  it('finishes and auto-invalidates with a detailed exception log when only failed replicas remain', async () => {
    const clock = new ManualClock(1_810_000_000_000);
    const env = await TestEnv.create({ clock, start: false });
    try {
      const a = await env.addTarget('归档盘 A');
      const b = await env.addTarget('相册盘 B');
      const first = await createOperation(env, [ITEM]);
      expect(expectStatus(await uploadWhole(env, first.items[0].uploadSessionId, DATA)!, 200).state).toBe('COMPLETED');
      await env.start();
      expect((await waitOperation(env, first.id)).state).toBe('COMPLETED');
      const statsA = await fileStats(join(a.path, 'Camera', ITEM.originalName));
      const statsB = await fileStats(join(b.path, 'Camera', ITEM.originalName));

      const c = await env.addTarget('新增盘 C');
      const brokenC = `${c.path}.offline`;
      await rename(c.path, brokenC);
      const startAt = clock.now() + 1000;
      const scheduled = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt }),
        200,
      );
      const planId = scheduled.plan.id;
      clock.advance(1000);

      // With no ordinary pending/copying work left, the failed C replica is an
      // exception: settle the plan rather than leaving it RUNNING forever.
      const completed = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === planId && bf.plan.state === 'COMPLETED' ? bf : null;
      }, { label: 'backfill settles after ordinary work finishes with exceptions' });
      expect(completed.enabled).toBe(false);
      expect(completed.invalidatedStartAt).toBe(startAt);
      expect(completed.plan).toMatchObject({
        id: planId,
        state: 'COMPLETED',
        attentionMessage: null,
        finishedAt: expect.any(Number),
      });
      expect(completed.lastResult).toMatchObject({ kind: 'backfill', successCount: 0 });
      expect(completed.lastResult.doubtful).toHaveLength(1);
      expect(completed.lastResult.doubtful[0].name).toBe(ITEM.originalName);
      for (const text of ['图集「Camera」', '已校验 2/3 个目录', '新增盘 C', '备份目录当前不可用']) {
        expect(completed.lastResult.doubtful[0].reason).toContain(text);
      }
      const notes = completed.lastResult.notes.join('\n');
      expect(notes).toContain('有 1 项补齐异常未完成');
      expect(notes).toContain('本轮已结束，不会继续自动重试');
      expect(notes).toContain('补齐开关和本轮时间已失效');
      expect(notes).not.toContain('旧文件补齐已完成');
      expect(env.runtime.db.prepare('SELECT state, attention_message FROM backfill_plans WHERE id = ?').get(planId))
        .toEqual({ state: 'COMPLETED', attention_message: null });
      expect(env.runtime.db.prepare('SELECT enabled, invalidated_start_at FROM backfill_controls WHERE id = 1').get())
        .toEqual({ enabled: 0, invalidated_start_at: startAt });
      const mediaId = (env.runtime.db.prepare('SELECT id FROM media WHERE original_name = ?').get(ITEM.originalName) as { id: string }).id;
      expect(env.runtime.db.prepare('SELECT state, attempts, next_attempt_at FROM replicas WHERE media_id = ? AND target_id = ?').get(mediaId, c.id))
        .toEqual({ state: 'FAILED', attempts: 1, next_attempt_at: null });
      const operationId = (env.runtime.db.prepare('SELECT operation_id FROM backfill_plans WHERE id = ?').get(planId) as { operation_id: string }).operation_id;
      expect(env.runtime.db.prepare("SELECT state FROM operations WHERE id = ?").get(operationId))
        .toEqual({ state: 'PARTIAL' });
      expect(env.runtime.db.prepare('SELECT state, error_code FROM operation_items WHERE operation_id = ?').get(operationId))
        .toEqual({ state: 'DOUBTFUL', error_code: 'TARGET_UNAVAILABLE' });

      // Verified copies are untouched, no later automatic attempt or second
      // log appears, and the old start time cannot be revived by the switch.
      expect(await statusFor(env, ITEM)).toMatchObject({ state: 'blue', verifiedCount: 2, enabledCount: 3 });
      expect(await exists(join(c.path, 'Camera', ITEM.originalName))).toBe(false);
      const logs = expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200).logs;
      expect(logs.filter((l: any) => l.kind === 'backfill')).toHaveLength(1);
      expect(logs.find((l: any) => l.id === completed.lastResult.id)).toEqual(completed.lastResult);
      clock.advance(10_000);
      await new Promise((resolve) => setTimeout(resolve, 150));
      const stillSettled = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
      expect(stillSettled.enabled).toBe(false);
      expect(stillSettled.plan.state).toBe('COMPLETED');
      expect(env.runtime.db.prepare('SELECT attempts FROM replicas WHERE media_id = ? AND target_id = ?').get(mediaId, c.id))
        .toEqual({ attempts: 1 });
      expect(env.runtime.db.prepare("SELECT COUNT(*) AS n FROM backup_logs WHERE kind = 'backfill'").get()).toEqual({ n: 1 });
      const oldTime = await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt });
      expect(oldTime.statusCode).toBe(409);
      expect(errorOf(oldTime).code).toBe('BACKFILL_TIME_UNCHANGED');
      expect((await fileStats(join(a.path, 'Camera', ITEM.originalName))).ino).toBe(statsA.ino);
      expect((await fileStats(join(a.path, 'Camera', ITEM.originalName))).mtimeMs).toBe(statsA.mtimeMs);
      expect((await fileStats(join(b.path, 'Camera', ITEM.originalName))).ino).toBe(statsB.ino);

      // Repairing the directory does not resurrect the finished plan. A new
      // explicit start time runs a fresh plan and completes the missing copy.
      await rename(brokenC, c.path);
      const retryStart = clock.now() + 1000;
      const second = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt: retryStart }),
        200,
      );
      expect(second.plan.id).not.toBe(planId);
      expect(second.plan.state).toBe('SCHEDULED');
      expect(second.enabled).toBe(true);
      clock.advance(1000);
      const retried = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === second.plan.id &&
          bf.plan.state === 'COMPLETED' &&
          bf.lastResult?.id !== completed.lastResult.id
          ? bf
          : null;
      }, { label: 'fresh backfill after repairing the directory' });
      expect(retried.enabled).toBe(false);
      expect(retried.invalidatedStartAt).toBe(retryStart);
      expect(retried.lastResult).toMatchObject({ kind: 'backfill', successCount: 1, doubtful: [] });
      expect(await fileDigest(join(c.path, 'Camera', ITEM.originalName))).toEqual({ size: DATA.length, sha256: sha256(DATA) });
      expect((await statusFor(env, ITEM)).state).toBe('green');
    } finally {
      await env.dispose();
    }
  });

  it('writes every blocked album/file, target and reason into one exception log', async () => {
    const clock = new ManualClock(1_820_000_000_000);
    const env = await TestEnv.create({ clock, start: false });
    try {
      await env.addTarget('归档盘 A');
      await env.addTarget('相册盘 B');
      const files = [
        { originalName: 'broken-alpha.jpg', data: Buffer.from('blocked old file alpha') },
        { originalName: 'broken-beta.jpg', data: Buffer.from('blocked old file beta') },
      ];
      const initial = await createOperation(env, files);
      for (const item of initial.items) {
        const input = files[item.ordinal as number]!;
        expect(expectStatus(await uploadWhole(env, item.uploadSessionId, input.data)!, 200).state).toBe('COMPLETED');
      }
      await env.start();
      expect((await waitOperation(env, initial.id)).state).toBe('COMPLETED');

      const unavailableTarget = await env.addTarget('新增盘 C');
      await rename(unavailableTarget.path, `${unavailableTarget.path}.offline`);
      const startAt = clock.now() + 1000;
      const scheduled = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt }),
        200,
      );
      clock.advance(1000);
      const completed = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === scheduled.plan.id &&
          bf.plan.state === 'COMPLETED' &&
          bf.lastResult?.doubtful?.length === 2
          ? bf
          : null;
      }, { label: 'two blocked files settle into an exception log' });
      expect(completed.enabled).toBe(false);
      expect(completed.invalidatedStartAt).toBe(startAt);
      expect(completed.lastResult).toMatchObject({ kind: 'backfill', successCount: 0 });
      expect(completed.lastResult.doubtful.map((d: any) => d.name).sort()).toEqual([
        'broken-alpha.jpg',
        'broken-beta.jpg',
      ]);
      for (const doubtful of completed.lastResult.doubtful) {
        for (const text of ['图集「Camera」', '已校验 2/3 个目录', '新增盘 C', '备份目录当前不可用，请管理员检查目录或挂载状态。']) {
          expect(doubtful.reason).toContain(text);
        }
      }
      const notes = completed.lastResult.notes.join('\n');
      expect(notes).toContain('有 2 项补齐异常未完成');
      expect(notes).toContain('已列入“有疑惑”');
      expect(notes).toContain('有 2 个异常目录副本未能补齐');
      expect(env.runtime.db.prepare('SELECT state, attention_message FROM backfill_plans WHERE id = ?').get(scheduled.plan.id))
        .toEqual({ state: 'COMPLETED', attention_message: null });
      const logRows = env.runtime.db.prepare("SELECT success_count, doubtful_json FROM backup_logs WHERE kind = 'backfill'").all() as Array<{ success_count: number; doubtful_json: string }>;
      expect(logRows).toHaveLength(1);
      expect(logRows[0]!.success_count).toBe(0);
      expect(JSON.parse(logRows[0]!.doubtful_json)).toHaveLength(2);
    } finally {
      await env.dispose();
    }
  });

  it('admin cancel still ends a running plan with pending ordinary work and preserves verified copies', async () => {
    const clock = new ManualClock(1_830_000_000_000);
    const env = await TestEnv.create({ clock, start: false });
    try {
      const a = await env.addTarget('归档盘 A');
      const b = await env.addTarget('相册盘 B');
      const first = await createOperation(env, [ITEM]);
      expect(expectStatus(await uploadWhole(env, first.items[0].uploadSessionId, DATA)!, 200).state).toBe('COMPLETED');
      await env.start();
      expect((await waitOperation(env, first.id)).state).toBe('COMPLETED');
      const statsA = await fileStats(join(a.path, 'Camera', ITEM.originalName));
      const statsB = await fileStats(join(b.path, 'Camera', ITEM.originalName));

      // Pause new claims so ordinary PENDING work keeps the plan RUNNING and
      // admin cancellation is deterministic.
      await env.runtime.replication.stop();
      const c = await env.addTarget('新增盘 C');
      const startAt = clock.now() - 1;
      const started = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt }),
        200,
      );
      expect(started.plan.state).toBe('RUNNING');
      expect(started.enabled).toBe(true);
      const adminCurrent = expectStatus(await env.admin('GET', '/api/v1/admin/backfill'), 200);
      expect(adminCurrent.plan.id).toBe(started.plan.id);
      expect(adminCurrent.enabled).toBe(true);
      const noCsrf = await env.app.inject({
        method: 'POST',
        url: '/api/v1/admin/backfill/cancel',
        headers: { cookie: env.cookie },
      });
      expect(noCsrf.statusCode).toBe(403);
      expect(errorOf(noCsrf).code).toBe('CSRF_FAILED');
      const canceled = expectStatus(await env.admin('POST', '/api/v1/admin/backfill/cancel'), 200);
      expect(canceled).toMatchObject({
        enabled: false,
        plan: { id: started.plan.id, state: 'CANCELLED', attentionMessage: null },
      });
      expect(canceled.plan.finishedAt).toEqual(expect.any(Number));
      expect(canceled.lastResult).toMatchObject({ kind: 'backfill', successCount: 0 });
      expect(canceled.lastResult.doubtful).toHaveLength(1);
      expect(canceled.lastResult.doubtful[0].name).toBe(ITEM.originalName);
      expect(canceled.lastResult.doubtful[0].reason).toContain('尚未补齐');
      expect(canceled.lastResult.notes.join('\n')).toContain('管理员取消');
      expect(canceled.lastResult.notes.join('\n')).toContain('已完成的校验副本保留');
      expect(await exists(join(c.path, 'Camera', ITEM.originalName))).toBe(false);
      expect(await statusFor(env, ITEM)).toMatchObject({ state: 'blue', verifiedCount: 2, enabledCount: 3 });
      expect((await fileStats(join(a.path, 'Camera', ITEM.originalName))).ino).toBe(statsA.ino);
      expect((await fileStats(join(b.path, 'Camera', ITEM.originalName))).ino).toBe(statsB.ino);
      clock.advance(10_000);
      await new Promise((resolve) => setTimeout(resolve, 150));
      const finalBf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
      expect(finalBf.enabled).toBe(false);
      expect(finalBf.plan.state).toBe('CANCELLED');
    } finally {
      await env.dispose();
    }
  });

  it('deletes a current doubt from every later backfill without touching history or retrying it again', async () => {
    const clock = new ManualClock(1_840_000_000_000);
    const env = await TestEnv.create({ clock, start: false });
    try {
      const a = await env.addTarget('归档盘 A');
      const b = await env.addTarget('相册盘 B');
      const first = await createOperation(env, [ITEM]);
      expect(expectStatus(await uploadWhole(env, first.items[0].uploadSessionId, DATA)!, 200).state).toBe('COMPLETED');
      await env.start();
      expect((await waitOperation(env, first.id)).state).toBe('COMPLETED');

      // The user deleted the only copies on the server. A newly enabled
      // target now has no source to copy and the round ends with a doubt.
      await rm(join(a.path, 'Camera', ITEM.originalName));
      await rm(join(b.path, 'Camera', ITEM.originalName));
      const c = await env.addTarget('新增盘 C');
      const firstStart = clock.now() + 1000;
      const firstPlan = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt: firstStart }),
        200,
      );
      clock.advance(1000);
      const completed = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === firstPlan.plan.id && bf.plan.state === 'COMPLETED' ? bf : null;
      }, { timeoutMs: 20_000, label: 'source-deleted backfill ends with one doubt' });

      expect(completed.lastResult.doubtful).toHaveLength(1);
      expect(completed.lastResult.doubtful[0].name).toBe(ITEM.originalName);
      expect(completed.doubtful).toHaveLength(1);
      const issue = completed.doubtful[0];
      expect(issue).toEqual({
        mediaId: expect.any(String),
        albumName: 'Camera',
        originalName: ITEM.originalName,
        reason: expect.stringContaining('未完成目录'),
      });
      const url = `/api/v1/settings/backfill/doubtful/${issue.mediaId}`;
      const historyBefore = JSON.stringify(completed.lastResult);

      // The new write route still requires the client token and admin CSRF.
      const noToken = await env.app.inject({ method: 'DELETE', url });
      expect(noToken.statusCode).toBe(401);
      const adminNoCsrf = await env.admin('DELETE', `/api/v1/admin/backfill/doubtful/${issue.mediaId}`, undefined, { csrf: false });
      expect(adminNoCsrf.statusCode).toBe(403);
      expect(errorOf(adminNoCsrf).code).toBe('CSRF_FAILED');
      const wrongId = await env.client('DELETE', `/api/v1/settings/backfill/doubtful/${crypto.randomUUID()}`);
      expect(wrongId.statusCode).toBe(404);
      expect(completed.doubtful).toHaveLength(1);

      const afterDelete = expectStatus(await env.client('DELETE', url), 200);
      expect(afterDelete.doubtful).toEqual([]);
      expect(afterDelete.lastResult).toEqual(JSON.parse(historyBefore));
      expect(afterDelete.plan.id).toBe(firstPlan.plan.id);
      expect(env.runtime.db.prepare('SELECT media_id, album_name, original_name, active FROM backfill_exclusions').all())
        .toEqual([{ media_id: issue.mediaId, album_name: 'Camera', original_name: ITEM.originalName, active: 1 }]);
      // Repeated DELETE is idempotent, so a lost response/double tap is safe.
      expect(expectStatus(await env.client('DELETE', url), 200).doubtful).toEqual([]);
      expect(expectStatus(
        await env.admin('DELETE', `/api/v1/admin/backfill/doubtful/${issue.mediaId}`),
        200,
      ).doubtful).toEqual([]);
      const failedAttempts = env.runtime.db.prepare(
        'SELECT target_id, state, attempts FROM replicas WHERE media_id = ? ORDER BY target_id',
      ).all(issue.mediaId) as Array<{ target_id: string; state: string; attempts: number }>;
      expect(failedAttempts).toHaveLength(3);
      expect(failedAttempts.filter((row) => row.state === 'VERIFIED')).toHaveLength(0);
      expect(failedAttempts.every((row) => row.state === 'FAILED' && row.attempts > 0)).toBe(true);
      const sentinel = join(a.path, 'Camera', 'keep-other-backup.jpg');
      await writeFile(sentinel, 'another backup file must survive deleting a doubt');

      // A fresh plan still needs a new start, but it must not create another
      // item, retry a replica, or write the same doubt into a new log.
      const secondStart = clock.now() + 1000;
      const secondPlan = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt: secondStart }),
        200,
      );
      expect(secondPlan.plan.id).not.toBe(firstPlan.plan.id);
      clock.advance(1000);
      const secondDone = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === secondPlan.plan.id && bf.plan.state === 'COMPLETED' ? bf : null;
      }, { label: 'next backfill completes without repeating the deleted doubt' });
      expect(secondDone).toMatchObject({ enabled: false, invalidatedStartAt: secondStart, doubtful: [] });
      expect(secondDone.lastResult).toMatchObject({ kind: 'backfill', successCount: 0, doubtful: [] });
      expect(secondDone.lastResult.notes.join('\n')).toContain('没有需要补齐');
      expect(await readFile(sentinel, 'utf8')).toBe('another backup file must survive deleting a doubt');
      expect(env.runtime.db.prepare(
        'SELECT target_id, state, attempts FROM replicas WHERE media_id = ? ORDER BY target_id',
      ).all(issue.mediaId)).toEqual(failedAttempts);
      expect(env.runtime.db.prepare(
        "SELECT COUNT(*) AS n FROM backup_logs WHERE kind = 'backfill' AND doubtful_json <> '[]'",
      ).get()).toEqual({ n: 1 });

      // Explicitly restoring the photo from the phone removes the exclusion:
      // a later target is again eligible for backfill.
      clock.advance(1000);
      const restored = await createOperation(env, [ITEM]);
      expect(restored.items[0].action).toBe('upload');
      expect(expectStatus(await uploadWhole(env, restored.items[0].uploadSessionId, DATA)!, 200).state).toBe('COMPLETED');
      expect((await waitOperation(env, restored.id)).state).toBe('COMPLETED');
      expect(env.runtime.db.prepare('SELECT active FROM backfill_exclusions').get()).toEqual({ active: 0 });
      expect(await exists(join(a.path, 'Camera', ITEM.originalName))).toBe(true);
      expect(await exists(join(b.path, 'Camera', ITEM.originalName))).toBe(true);
      expect(await exists(join(c.path, 'Camera', ITEM.originalName))).toBe(true);
      const d = await env.addTarget('新增盘 D');
      const retryStart = clock.now() + 1000;
      const retryPlan = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt: retryStart }),
        200,
      );
      clock.advance(1000);
      const retried = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === retryPlan.plan.id && bf.plan.state === 'COMPLETED' ? bf : null;
      }, { timeoutMs: 20_000, label: 're-uploaded media is eligible for backfill again' });
      expect(retried).toMatchObject({ doubtful: [] });
      expect(retried.lastResult).toMatchObject({ kind: 'backfill', successCount: 1, doubtful: [] });
      expect(await exists(join(d.path, 'Camera', ITEM.originalName))).toBe(true);
    } finally {
      await env.dispose();
    }
  });

  it('keeps an acknowledged old doubt hidden after re-upload and a new missing target', async () => {
    const clock = new ManualClock(1_845_000_000_000);
    const env = await TestEnv.create({ clock, start: false });
    try {
      const a = await env.addTarget('归档盘 A');
      const b = await env.addTarget('相册盘 B');
      const first = await createOperation(env, [ITEM]);
      expect(expectStatus(await uploadWhole(env, first.items[0].uploadSessionId, DATA)!, 200).state).toBe('COMPLETED');
      await env.start();
      expect((await waitOperation(env, first.id)).state).toBe('COMPLETED');

      await rm(join(a.path, 'Camera', ITEM.originalName));
      await rm(join(b.path, 'Camera', ITEM.originalName));
      const c = await env.addTarget('新增盘 C');
      const startAt = clock.now() + 1000;
      const firstPlan = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt }),
        200,
      );
      clock.advance(1000);
      const completed = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === firstPlan.plan.id && bf.plan.state === 'COMPLETED' ? bf : null;
      }, { timeoutMs: 20_000, label: 'create a doubt for acknowledgement' });
      const mediaId = completed.doubtful[0].mediaId as string;
      expect(completed.doubtful).toHaveLength(1);
      expect(expectStatus(await env.client('DELETE', `/api/v1/settings/backfill/doubtful/${mediaId}`), 200).doubtful)
        .toEqual([]);

      // Re-upload before starting any newer plan. The old completed plan's
      // logged doubt is still in history, but its live acknowledgement persists.
      const restored = await createOperation(env, [ITEM]);
      expect(restored.items[0].action).toBe('upload');
      expect(expectStatus(await uploadWhole(env, restored.items[0].uploadSessionId, DATA)!, 200).state).toBe('COMPLETED');
      expect((await waitOperation(env, restored.id)).state).toBe('COMPLETED');
      const firstOperationId = (env.runtime.db.prepare(
        'SELECT operation_id FROM backfill_plans WHERE id = ?',
      ).get(firstPlan.plan.id) as { operation_id: string }).operation_id;
      expect(env.runtime.db.prepare('SELECT active, source_operation_id FROM backfill_exclusions').get())
        .toEqual({ active: 0, source_operation_id: firstOperationId });
      const d = await env.addTarget('新增盘 D');
      const whileMissing = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
      expect(whileMissing.plan.id).toBe(firstPlan.plan.id);
      expect(whileMissing.doubtful).toEqual([]);
      expect(whileMissing.lastResult.doubtful).toHaveLength(1);

      const retryStart = clock.now() + 1000;
      const retryPlan = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt: retryStart }),
        200,
      );
      clock.advance(1000);
      const retried = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === retryPlan.plan.id && bf.plan.state === 'COMPLETED' ? bf : null;
      }, { timeoutMs: 20_000, label: 'restored media can backfill a newer target' });
      expect(retried).toMatchObject({ enabled: false, invalidatedStartAt: retryStart, doubtful: [] });
      expect(retried.lastResult).toMatchObject({ kind: 'backfill', successCount: 1, doubtful: [] });
      expect(await exists(join(d.path, 'Camera', ITEM.originalName))).toBe(true);
      expect(env.runtime.db.prepare('SELECT active FROM backfill_exclusions').get()).toEqual({ active: 0 });

      // A restored media that fails a later plan is a new actionable doubt.
      await rm(join(a.path, 'Camera', ITEM.originalName));
      await rm(join(b.path, 'Camera', ITEM.originalName));
      await rm(join(c.path, 'Camera', ITEM.originalName));
      await rm(join(d.path, 'Camera', ITEM.originalName));
      await env.addTarget('新增盘 E');
      const nextStart = clock.now() + 1000;
      const thirdPlan = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt: nextStart }),
        200,
      );
      clock.advance(1000);
      const thirdDone = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === thirdPlan.plan.id && bf.plan.state === 'COMPLETED' ? bf : null;
      }, { timeoutMs: 20_000, label: 'a new plan may create a fresh doubt after restoration' });
      expect(thirdDone.doubtful).toEqual([
        {
          mediaId,
          albumName: 'Camera',
          originalName: ITEM.originalName,
          reason: expect.stringContaining('新增盘 E'),
        },
      ]);
    } finally {
      await env.dispose();
    }
  });
});
