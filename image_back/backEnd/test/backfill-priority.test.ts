import { describe, expect, it } from 'vitest';
import { backfillCopyLimit } from '../src/workers.js';
import {
  TestEnv,
  createOperation,
  expectStatus,
  uploadWhole,
  waitOperation,
} from './helpers.js';

const DATA = Buffer.from('foreground upload must not wait behind old-file backfill');

describe('backfill cannot starve interactive uploads', () => {
  it('reserves a copy slot for foreground work and ranks new upload replicas before backfill replicas', async () => {
    expect(backfillCopyLimit(1)).toBe(1);
    expect(backfillCopyLimit(2)).toBe(1);
    expect(backfillCopyLimit(4)).toBe(3);
    expect(backfillCopyLimit(8)).toBe(7);

    const env = await TestEnv.create({
      initialSettings: { globalCopyConcurrency: 4, perMediaCopyConcurrency: 2 },
    });
    try {
      const targetA = await env.addTarget('Original A');
      const targetB = await env.addTarget('Original B');
      const old = await createOperation(env, [{ originalName: 'old-photo.jpg', data: DATA }]);
      expect(expectStatus(await uploadWhole(env, old.items[0].uploadSessionId, DATA)!, 200).state).toBe('COMPLETED');
      await env.start();
      expect((await waitOperation(env, old.id)).state).toBe('COMPLETED');

      // Pause workers to inspect queue ordering deterministically.
      await env.runtime.replication.stop();
      const newTarget = await env.addTarget('Backfill C');
      const now = Date.now();
      const scheduled = expectStatus(
        await env.client('PUT', '/api/v1/settings/backfill', { enabled: true, startAt: now - 1 }),
        200,
      );
      expect(scheduled.plan.state).toBe('RUNNING');
      const oldPending = env.runtime.db
        .prepare(
          `SELECT r.media_id, r.target_id, r.state FROM replicas r
           JOIN media m ON m.id = r.media_id
           WHERE m.original_name = 'old-photo.jpg' AND r.target_id = ?`,
        )
        .get(newTarget.id) as { media_id: string; target_id: string; state: string };
      expect(oldPending.state).toBe('PENDING');

      const freshData = Buffer.from('fresh upload for interactive backup');
      const fresh = await createOperation(env, [{ originalName: 'fresh-photo.jpg', data: freshData }]);
      expect(expectStatus(await uploadWhole(env, fresh.items[0].uploadSessionId, freshData), 200).state).toBe('COMPLETED');
      const freshMedia = env.runtime.db
        .prepare("SELECT id FROM media WHERE original_name = 'fresh-photo.jpg'")
        .get() as { id: string };
      expect(freshMedia.id).not.toBe(oldPending.media_id);
      // A normal upload/reuse operation owns these replicas even while a
      // backfill plan also wants the missing target copy.
      const claimNow = Date.now();
      const foreground = env.runtime.service.claimNextReplica([], 30 * 60 * 1000, claimNow, 'foreground');
      expect(foreground).not.toBeNull();
      expect(foreground!.media_id).toBe(freshMedia.id);
      expect(foreground!.work_class).toBe('foreground');

      // Background claims skip that same media and continue old-file work.
      const background = env.runtime.service.claimNextReplica([], 30 * 60 * 1000, claimNow, 'backfill');
      expect(background).not.toBeNull();
      expect(background!.media_id).toBe(oldPending.media_id);
      expect(background!.target_id).toBe(newTarget.id);
      expect(background!.target_id).not.toBe(targetA.id);
      expect(background!.target_id).not.toBe(targetB.id);
      expect(background!.work_class).toBe('backfill');
    } finally {
      await env.dispose();
    }
  });
});
