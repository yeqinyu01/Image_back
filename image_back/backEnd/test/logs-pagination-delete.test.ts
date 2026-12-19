import { readdir } from 'node:fs/promises';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  TestEnv,
  createOperation,
  errorOf,
  expectStatus,
  fileStats,
  getOperation,
  json,
  statusFor,
  uploadWhole,
  waitOperation,
} from './helpers.js';

describe('permanent user logs: keyset pagination, exact-content shape and deletion isolation', () => {
  it('paginates stably, deletes single/batch logs without touching backups/timestamps, and never resurrects after restart', async () => {
    const env = await TestEnv.create({ start: true });
    try {
      const a = await env.addTarget('归档盘 A');
      const data = Buffer.from('permanent-log fixture original bytes');
      const item = { originalName: 'log-fixture.jpg', data };
      const first = await createOperation(env, [item]);
      expect(expectStatus(await uploadWhole(env, first.items[0].uploadSessionId, data)!, 200).state).toBe('COMPLETED');
      const firstDone = await waitOperation(env, first.id);
      expect(firstDone.state).toBe('COMPLETED');
      for (let i = 0; i < 6; i++) {
        const noop = await createOperation(env, [item]);
        expect(noop.state).toBe('COMPLETED');
      }
      const all = expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200);
      expect(all.logs).toHaveLength(7);
      expect(all.nextCursor).toBeNull();
      for (const log of all.logs) {
        expect(log).toHaveProperty('successCount');
        expect(log).not.toHaveProperty('operationId');
        expect(log.doubtful).toEqual([]);
      }

      // Walk every two-row page via opaque cursor; no duplicates/skips.
      const pagedIds: string[] = [];
      let cursor: string | null = null;
      let pages = 0;
      let firstPage: any = null;
      let firstCursor: string | null = null;
      for (;;) {
        const url = `/api/v1/logs?limit=2${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ''}`;
        const page = expectStatus(await env.client('GET', url), 200);
        if (!firstPage) {
          firstPage = page;
          firstCursor = page.nextCursor;
        }
        pagedIds.push(...page.logs.map((l: any) => l.id));
        pages++;
        if (!page.nextCursor) break;
        expect(typeof page.nextCursor).toBe('string');
        cursor = page.nextCursor;
        if (pages > 10) throw new Error('pagination did not terminate');
      }
      expect(pages).toBe(4);
      expect(new Set(pagedIds).size).toBe(7);
      expect(pagedIds).toEqual(all.logs.map((l: any) => l.id));

      for (const badCursor of ['not-a-cursor', 'e30', '___']) {
        const response = await env.client('GET', `/api/v1/logs?limit=2&cursor=${badCursor}`);
        expect(response.statusCode).toBe(422);
        expect(errorOf(response).code).toBe('INVALID_INPUT');
      }
      for (const badLimit of ['0', '-1', 'abc', '101']) {
        const response = await env.client('GET', `/api/v1/logs?limit=${badLimit}`);
        expect(response.statusCode).toBe(422);
        expect(errorOf(response).code).toBe('INVALID_INPUT');
      }

      const db = env.runtime.db;
      const counts = (): any => db.prepare(`
        SELECT (SELECT COUNT(*) FROM media) AS media,
               (SELECT COUNT(*) FROM replicas) AS replicas,
               (SELECT COUNT(*) FROM operations) AS operations,
               (SELECT COUNT(*) FROM backup_logs) AS logs
      `).get();
      expect(counts()).toEqual({ media: 1, replicas: 1, operations: 7, logs: 7 });
      const beforeCounts = counts();
      const boundaryLog = firstPage.logs[1];
      const originalBoundaryCursor = firstCursor!;
      const logRow = db.prepare('SELECT operation_id FROM backup_logs WHERE id = ?').get(boundaryLog.id) as {
        operation_id: string;
      };
      const affectedOpBefore = await getOperation(env, logRow.operation_id);
      const filePath = join(a.path, 'Camera', 'log-fixture.jpg');
      const fileBefore = await fileStats(filePath);
      const dirBefore = (await readdir(a.path)).sort();
      const generatedBefore = (db.prepare('SELECT log_generated_at FROM operations WHERE id = ?').get(logRow.operation_id) as {
        log_generated_at: number;
      }).log_generated_at;
      expect(generatedBefore).toEqual(expect.any(Number));

      const deleted = await env.client('DELETE', `/api/v1/logs/${boundaryLog.id}`);
      expect(deleted.statusCode).toBe(200);
      expect(json(deleted)).toEqual({ deleted: true, id: boundaryLog.id });
      expect((await env.client('GET', `/api/v1/logs/${boundaryLog.id}`)).statusCode).toBe(404);
      const repeated = await env.client('DELETE', `/api/v1/logs/${boundaryLog.id}`);
      expect(repeated.statusCode).toBe(404);
      expect(errorOf(repeated).code).toBe('NOT_FOUND');

      const affectedOpAfter = await getOperation(env, logRow.operation_id);
      expect(affectedOpAfter.logId).toBeNull();
      expect(affectedOpAfter).toMatchObject({
        state: affectedOpBefore.state,
        createdAt: affectedOpBefore.createdAt,
        updatedAt: affectedOpBefore.updatedAt,
        finalizedAt: affectedOpBefore.finalizedAt,
        items: affectedOpBefore.items,
      });
      const afterDeleteCounts = counts();
      expect(afterDeleteCounts).toEqual({ ...beforeCounts, logs: 6 });
      expect(db.prepare('SELECT log_generated_at FROM operations WHERE id = ?').get(logRow.operation_id)).toEqual({
        log_generated_at: generatedBefore,
      });
      const fileAfter = await fileStats(filePath);
      expect(fileAfter.ino).toBe(fileBefore.ino);
      expect(fileAfter.mtimeMs).toBe(fileBefore.mtimeMs);
      expect((await readdir(a.path)).sort()).toEqual(dirBefore);
      expect((await statusFor(env, item)).state).toBe('green');

      // Cursor based on the deleted boundary row still yields the older page,
      // exactly those originally after the boundary (no shifted/skipped rows).
      const afterBoundary = expectStatus(
        await env.client('GET', `/api/v1/logs?limit=2&cursor=${encodeURIComponent(originalBoundaryCursor)}`),
        200,
      );
      expect(afterBoundary.logs.map((l: any) => l.id)).toEqual(
        pagedIds.slice(2, 4),
      );

      const remaining = expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200).logs.map((l: any) => l.id);
      const missingId = '00000000-0000-4000-8000-000000000000';
      const batchIds = [remaining[0], missingId, remaining[1], remaining[0]];
      const batch = expectStatus(
        await env.client('POST', '/api/v1/logs/batch-delete', batchIds),
        200,
      );
      expect(batch).toEqual({
        deletedIds: [remaining[0], remaining[1]],
        notFoundIds: [missingId],
      });
      expect(counts().logs).toBe(4);
      expect(counts().media).toBe(1);
      expect(counts().replicas).toBe(1);
      expect(counts().operations).toBe(7);

      const tooMany = new Array(501).fill('00000000-0000-4000-8000-000000000000');
      const over = await env.client('POST', '/api/v1/logs/batch-delete', tooMany);
      expect(over.statusCode).toBe(422);
      expect(errorOf(over).code).toBe('BATCH_LIMIT_EXCEEDED');
      const notAnArray = await env.client('POST', '/api/v1/logs/batch-delete', { ids: [] });
      expect(notAnArray.statusCode).toBe(422);
      expect(errorOf(notAnArray).code).toBe('INVALID_INPUT');
      expect(counts().logs).toBe(4);

      // Admin HTML uses the same logs endpoints with its own cookie + CSRF.
      const adminNoCsrf = await env.app.inject({
        method: 'POST',
        url: '/api/v1/logs/batch-delete',
        headers: { cookie: env.cookie, 'content-type': 'application/json' },
        payload: remaining.slice(2),
      });
      expect(adminNoCsrf.statusCode).toBe(403);
      expect(errorOf(adminNoCsrf).code).toBe('CSRF_FAILED');
      expect(counts().logs).toBe(4);
      const adminPage = await env.admin('GET', '/api/v1/logs?limit=30');
      expect(expectStatus(adminPage, 200).logs).toHaveLength(4);
      const adminDelete = await env.admin('POST', '/api/v1/logs/batch-delete', remaining.slice(2));
      expect(expectStatus(adminDelete, 200)).toEqual({ deletedIds: remaining.slice(2), notFoundIds: [] });
      expect(counts().logs).toBe(0);
      expect(expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200)).toEqual({ logs: [], nextCursor: null });

      // Restart the real DB/runtime. Deleted logs must not be auto-regenerated,
      // while media/replicas/operations and files remain intact.
      const opBeforeRestart = expectStatus(await env.client('GET', `/api/v1/operations/${first.id}`), 200);
      await env.restart({ start: true });
      expect(expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200)).toEqual({ logs: [], nextCursor: null });
      expect(env.runtime.db.prepare('SELECT COUNT(*) AS n FROM backup_logs').get()).toEqual({ n: 0 });
      const opAfterRestart = expectStatus(await env.client('GET', `/api/v1/operations/${first.id}`), 200);
      expect(opAfterRestart.id).toBe(opBeforeRestart.id);
      expect(opAfterRestart.state).toBe('COMPLETED');
      expect(opAfterRestart.finalizedAt).toBe(opBeforeRestart.finalizedAt);
      expect(opAfterRestart.logId).toBeNull();
      const generated = env.runtime.db.prepare('SELECT COUNT(*) AS n FROM operations WHERE log_generated_at IS NULL').get() as { n: number };
      expect(generated.n).toBe(0);
      expect((await statusFor(env, item)).state).toBe('green');
      expect((await fileStats(filePath)).ino).toBe(fileBefore.ino);
      expect((await fileStats(filePath)).mtimeMs).toBe(fileBefore.mtimeMs);
    } finally {
      await env.dispose();
    }
  });
});
