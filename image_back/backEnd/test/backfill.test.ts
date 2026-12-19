import { access, readFile, rename } from 'node:fs/promises';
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

  it('stays running with attention while a new target is unavailable, retries until repaired, and admin cancel preserves verified copies', async () => {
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
      const attention = await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.state === 'RUNNING' && bf.plan.attentionMessage ? bf : null;
      }, { label: 'backfill attention on unavailable target' });
      expect(attention.enabled).toBe(true);
      expect(attention.plan.id).toBe(planId);
      expect(attention.plan.attentionMessage).toContain('有');
      expect(attention.plan.attentionMessage).toContain('不可用');
      expect(attention.plan.finishedAt).toBeNull();
      expect(attention.lastResult).toBeNull();
      expect(env.runtime.db.prepare("SELECT COUNT(*) AS n FROM backup_logs WHERE kind = 'backfill'").get()).toEqual({ n: 0 });
      const runStatus = await statusFor(env, ITEM);
      expect(runStatus).toMatchObject({ state: 'blue', verifiedCount: 2, enabledCount: 3 });
      expect(JSON.stringify(runStatus)).not.toContain(brokenC);

      // The plan keeps retrying (no terminal failure/log) while the target is down.
      for (let i = 0; i < 3; i++) {
        clock.advance(200);
        await new Promise((resolve) => setTimeout(resolve, 80));
        const still = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        expect(still.enabled).toBe(true);
        expect(still.plan.state).toBe('RUNNING');
        expect(still.plan.finishedAt).toBeNull();
        expect(env.runtime.db.prepare("SELECT COUNT(*) AS n FROM backup_logs WHERE kind = 'backfill'").get()).toEqual({ n: 0 });
      }

      await rename(brokenC, c.path);
      const completed = await waitFor(async () => {
        clock.advance(100);
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === planId && bf.plan.state === 'COMPLETED' ? bf : null;
      }, { label: 'backfill completes after repair' });
      expect(completed.enabled).toBe(false);
      expect(completed.invalidatedStartAt).toBe(startAt);
      expect(completed.plan.attentionMessage).toBeNull();
      expect(completed.lastResult).toMatchObject({ kind: 'backfill', successCount: 1, doubtful: [] });
      expect((await statusFor(env, ITEM)).state).toBe('green');
      expect(await fileDigest(join(c.path, 'Camera', ITEM.originalName))).toEqual({ size: DATA.length, sha256: sha256(DATA) });
      expect((await fileStats(join(a.path, 'Camera', ITEM.originalName))).ino).toBe(statsA.ino);
      expect((await fileStats(join(a.path, 'Camera', ITEM.originalName))).mtimeMs).toBe(statsA.mtimeMs);
      expect((await fileStats(join(b.path, 'Camera', ITEM.originalName))).ino).toBe(statsB.ino);
      const invalidatedFromFirst = completed.invalidatedStartAt;

      // A second backfill for a newly added but unavailable target stays running;
      // admin cancel produces a terminal backfill log without changing verified copies.
      const d = await env.addTarget('新盘 D');
      const brokenD = `${d.path}.offline`;
      await rename(d.path, brokenD);
      clock.advance(1000);
      const canceledStart = clock.now() + 1000;
      const second = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt: canceledStart }),
        200,
      );
      expect(second.plan.id).not.toBe(planId);
      clock.advance(1000);
      await waitFor(async () => {
        const bf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
        return bf.plan?.id === second.plan.id && bf.plan.state === 'RUNNING' && bf.plan.attentionMessage ? bf : null;
      }, { label: 'second backfill attention' });
      const adminCurrent = expectStatus(await env.admin('GET', '/api/v1/admin/backfill'), 200);
      expect(adminCurrent.plan.id).toBe(second.plan.id);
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
        invalidatedStartAt: invalidatedFromFirst,
        plan: { id: second.plan.id, state: 'CANCELLED', attentionMessage: null },
      });
      expect(canceled.plan.finishedAt).toEqual(expect.any(Number));
      expect(canceled.lastResult).toMatchObject({ kind: 'backfill', successCount: 0 });
      expect(canceled.lastResult.doubtful).toHaveLength(1);
      expect(canceled.lastResult.doubtful[0].name).toBe(ITEM.originalName);
      expect(canceled.lastResult.doubtful[0].reason).toContain('尚未补齐');
      expect(canceled.lastResult.notes.join('\n')).toContain('管理员取消');
      expect(canceled.lastResult.notes.join('\n')).toContain('已完成的校验副本保留');
      expect((await fileDigest(join(c.path, 'Camera', ITEM.originalName))).sha256).toBe(sha256(DATA));
      expect((await fileStats(join(a.path, 'Camera', ITEM.originalName))).ino).toBe(statsA.ino);
      expect((await fileStats(join(b.path, 'Camera', ITEM.originalName))).ino).toBe(statsB.ino);
      // Still blue because D remains enabled but unverified; cancel did not delete C or other successes.
      const afterCancel = await statusFor(env, ITEM);
      expect(afterCancel).toMatchObject({ state: 'blue', verifiedCount: 3, enabledCount: 4 });
      // No further plan reactivation or backfill log on later clock advances.
      clock.advance(10_000);
      await new Promise((resolve) => setTimeout(resolve, 150));
      const finalBf = expectStatus(await env.client('GET', '/api/v1/settings/backfill'), 200);
      expect(finalBf.enabled).toBe(false);
      expect(finalBf.plan.state).toBe('CANCELLED');
      expect(env.runtime.db.prepare("SELECT COUNT(*) AS n FROM backup_logs WHERE kind = 'backfill'").get()).toEqual({ n: 2 });
      // Disabling the unavailable new target removes it from the denominator
      // without touching files; the three existing copies are fully verified.
      expect(expectStatus(await env.admin('PATCH', `/api/v1/admin/targets/${d.id}`, { enabled: false }), 200).enabled).toBe(false);
      expect((await statusFor(env, ITEM))).toMatchObject({ state: 'green', verifiedCount: 3, enabledCount: 3 });
      expect(await exists(join(brokenD, 'Camera', ITEM.originalName))).toBe(false);
      await rename(brokenD, d.path);
    } finally {
      await env.dispose();
    }
  });
});
