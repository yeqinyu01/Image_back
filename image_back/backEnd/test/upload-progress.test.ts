import { readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  TestEnv,
  createOperation,
  expectStatus,
  getOperation,
  statusFor,
  uploadWhole,
  waitFor,
  waitOperation,
} from './helpers.js';

describe('per-item progress while other uploads are still pending', () => {
  it('finishes and verifies an uploaded item before later items are uploaded', async () => {
    const env = await TestEnv.create({ start: true });
    try {
      const targets = [await env.addTarget('进度盘 A'), await env.addTarget('进度盘 B')];
      const items = [
        { originalName: 'progress-1.jpg', data: Buffer.from('first image bytes ready for immediate verification') },
        { originalName: 'progress-2.jpg', data: Buffer.from('second image bytes must remain waiting for upload') },
        { originalName: 'progress-3.jpg', data: Buffer.from('third image bytes are still a queued snapshot item') },
      ];
      const op = await createOperation(env, items);
      expect(op.items.map((item: any) => item.state)).toEqual([
        'WAITING_UPLOAD',
        'WAITING_UPLOAD',
        'WAITING_UPLOAD',
      ]);

      expect(expectStatus(await uploadWhole(env, op.items[0].uploadSessionId, items[0]!.data), 200).state).toBe('COMPLETED');
      const afterFirst = await waitFor(async () => {
        const snapshot = await getOperation(env, op.id);
        return snapshot.items[0].state === 'DONE' ? snapshot : null;
      }, { label: 'first uploaded item verified before any later upload' });

      expect(afterFirst.state).toBe('OPEN');
      expect(afterFirst.finalizedAt).toBeNull();
      expect(afterFirst.items.map((item: any) => item.state)).toEqual([
        'DONE',
        'WAITING_UPLOAD',
        'WAITING_UPLOAD',
      ]);
      expect(afterFirst.items.map((item: any) => item.verifiedCount)).toEqual([2, 0, 0]);
      expect(afterFirst.items[0].targets.every((target: any) => target.state === 'VERIFIED')).toBe(true);
      for (const target of targets) {
        expect(await readFile(join(target.path, 'Camera', items[0]!.originalName))).toEqual(items[0]!.data);
      }
      expect(await statusFor(env, items[0]!)).toMatchObject({ state: 'green', verifiedCount: 2, enabledCount: 2 });
      expect(await statusFor(env, items[1]!)).toMatchObject({ state: 'blue', mediaId: null });

      expect(expectStatus(await uploadWhole(env, op.items[1].uploadSessionId, items[1]!.data), 200).state).toBe('COMPLETED');
      const afterSecond = await waitFor(async () => {
        const snapshot = await getOperation(env, op.id);
        return snapshot.items[1].state === 'DONE' ? snapshot : null;
      }, { label: 'second uploaded item verified while third remains pending' });
      expect(afterSecond.state).toBe('OPEN');
      expect(afterSecond.items.map((item: any) => item.state)).toEqual(['DONE', 'DONE', 'WAITING_UPLOAD']);
      expect(afterSecond.items.map((item: any) => item.verifiedCount)).toEqual([2, 2, 0]);

      expect(expectStatus(await uploadWhole(env, op.items[2].uploadSessionId, items[2]!.data), 200).state).toBe('COMPLETED');
      const terminal = await waitOperation(env, op.id);
      expect(terminal.state).toBe('COMPLETED');
      expect(terminal.items.map((item: any) => item.state)).toEqual(['DONE', 'DONE', 'DONE']);
      expect(terminal.items.every((item: any) => item.verifiedCount === 2 && item.enabledCount === 2)).toBe(true);
    } finally {
      await env.dispose();
    }
  });
});
