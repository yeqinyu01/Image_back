import { access, mkdir, readdir } from 'node:fs/promises';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  TestEnv,
  createOperation,
  errorOf,
  expectStatus,
  putChunk,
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

describe('protocol edge cases: by_count notes, concurrent idempotency, case-only album collisions', () => {
  it('accepts the client-authored by_count snapshot without re-picking, and records requested vs actual in notes', async () => {
    const env = await TestEnv.create({ start: false });
    try {
      await env.addTarget('归档盘 A');
      const first = { originalName: 'q-first.jpg', data: Buffer.from('by_count first selected item') };
      const second = { originalName: 'q-second.mp4', mediaKind: 'video' as const, mimeType: 'video/mp4', data: Buffer.from('by_count video counts as one item') };
      const op = await createOperation(env, [first, second], { mode: 'by_count', requestedCount: 5 });
      expect(op).toMatchObject({ state: 'OPEN', kind: 'by_count', mode: 'by_count' });
      expect(op.items).toHaveLength(2);
      expect(op.items.map((i: any) => i.ordinal)).toEqual([0, 1]);
      for (const [index, item] of [first, second].entries()) {
        expect(expectStatus(await uploadWhole(env, op.items[index].uploadSessionId, item.data), 200).state).toBe('COMPLETED');
      }
      await env.start();
      const done = await waitOperation(env, op.id);
      expect(done.state).toBe('COMPLETED');
      const log = expectStatus(await env.client('GET', `/api/v1/logs/${done.logId}`), 200);
      expect(log).toMatchObject({ kind: 'by_count', successCount: 2, doubtful: [] });
      expect(log.notes).toContain('按数量 5 发起，本次实际处理 2 项。');
      expect(log.notes.join('\n')).not.toContain('0 项');
    } finally {
      await env.dispose();
    }
  });

  it('coalesces concurrent same-Idempotency-Key creates and concurrent identical chunk retries', async () => {
    const env = await TestEnv.create({ start: false });
    try {
      await env.addTarget('归档盘 A');
      const data = Buffer.from('concurrent create and duplicate chunk body: fixed bytes');
      const item = { originalName: 'concurrent.jpg', data };
      const key = 'aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee';
      const body = {
        albumName: 'Camera',
        mode: 'manual',
        requestedCount: null,
        items: [{
          ordinal: 0,
          albumName: 'Camera',
          originalName: item.originalName,
          mediaKind: 'image',
          mimeType: 'image/jpeg',
          sizeBytes: data.length,
          sha256: sha256(data),
          dateAdded: null,
          dateModified: null,
        }],
      };
      const responses = await Promise.all(
        Array.from({ length: 8 }, () => env.client('POST', '/api/v1/operations', body, { 'idempotency-key': key })),
      );
      const codes = responses.map((r) => r.statusCode).sort();
      expect(codes).toEqual([200, 200, 200, 200, 200, 200, 200, 201]);
      const ids = new Set(responses.map((r) => expectStatus(r, r.statusCode).id));
      expect(ids.size).toBe(1);
      const op = responses[0]!.statusCode === 201 ? responses[0]!.json() : responses.find((r) => r.statusCode === 201)!.json();
      expect(env.runtime.db.prepare('SELECT COUNT(*) AS n FROM operations').get()).toEqual({ n: 1 });
      expect(env.runtime.db.prepare('SELECT COUNT(*) AS n FROM upload_sessions').get()).toEqual({ n: 1 });
      expect(env.runtime.db.prepare('SELECT COUNT(*) AS n FROM operation_items').get()).toEqual({ n: 1 });
      const uploadId = op.items[0].uploadSessionId as string;
      // For a one-chunk file, the final partial chunk is the first chunk.
      const [r1, r2] = await Promise.all([
        putChunk(env, uploadId, 0, data),
        putChunk(env, uploadId, 0, data),
      ]);
      expect(r1!.statusCode).toBe(200);
      expect(r2!.statusCode).toBe(200);
      const d1 = expectStatus(r1!, 200);
      expect(expectStatus(r2!, 200)).toEqual(d1);
      expect(d1).toMatchObject({ receivedBytes: data.length, nextChunk: 1, state: 'UPLOADING' });
      expect(env.runtime.db.prepare('SELECT COUNT(*) AS n FROM upload_chunks WHERE upload_id = ?').get(uploadId)).toEqual({ n: 1 });
      expect(expectStatus(await env.client('POST', `/api/v1/uploads/${uploadId}/complete`, {}), 200).state).toBe('COMPLETED');
      await env.start();
      expect((await waitOperation(env, op.id)).state).toBe('COMPLETED');
      expect((await statusFor(env, item)).state).toBe('green');
    } finally {
      await env.dispose();
    }
  });

  it('rejects a case-only album folder collision instead of merging or renaming, and logs a readable doubtful reason', async () => {
    const env = await TestEnv.create({ start: false });
    try {
      const targetPath = join(env.targetsRoot, 'case-target');
      await mkdir(join(targetPath, 'camera'), { recursive: true });
      const added = await env.admin('POST', '/api/v1/admin/targets', { displayName: '大小写测试盘', path: targetPath });
      expect(added.statusCode).toBe(201);
      const data = Buffer.from('album collision: must not merge Camera into camera or change the name');
      const item = { originalName: 'CaseSensitive.jpg', data };
      const op = await createOperation(env, [item]);
      expect(expectStatus(await uploadWhole(env, op.items[0].uploadSessionId, data), 200).state).toBe('COMPLETED');
      await env.start();
      const terminal = await waitOperation(env, op.id);
      expect(terminal.state).toBe('FAILED');
      expect(terminal.items[0]).toMatchObject({ state: 'DOUBTFUL', errorCode: 'ALBUM_NAME_COLLISION', verifiedCount: 0, enabledCount: 1 });
      expect(terminal.items[0].hint).toContain('仅大小写不同');
      const log = expectStatus(await env.client('GET', `/api/v1/logs/${terminal.logId}`), 200);
      expect(log).toMatchObject({ successCount: 0 });
      expect(log.doubtful[0].name).toBe(item.originalName);
      expect(log.doubtful[0].reason).toContain('仅大小写不同');
      expect(log.doubtful[0].reason).toContain('未合并或改名');
      // Existing lowercase album remains untouched and no differently-cased sibling was created.
      expect((await readdir(targetPath)).filter((name) => name.toLowerCase() === 'camera')).toEqual(['camera']);
      expect(await exists(join(targetPath, 'camera', item.originalName))).toBe(false);
      expect((await statusFor(env, item)).state).toBe('blue');
    } finally {
      await env.dispose();
    }
  });
});
