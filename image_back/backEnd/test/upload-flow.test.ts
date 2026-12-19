import { readFile, readdir } from 'node:fs/promises';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  TestEnv,
  chunkPlan,
  createOperation,
  errorOf,
  expectStatus,
  fileDigest,
  fileStats,
  getOperation,
  json,
  operationItem,
  putChunk,
  sha256,
  statusFor,
  uploadWhole,
  waitFor,
  waitOperation,
} from './helpers.js';

const IMAGE = Buffer.from(
  'fake-jpeg-bytes-for-lossless-backend-test:0123456789abcdefghijklmnopqrstuvwxyz-'.repeat(17),
  'utf8',
);
const VIDEO = Buffer.alloc(9 * 1024 * 1024 + 4096);
for (let i = 0; i < VIDEO.length; i += 1) VIDEO[i] = (i * 31 + 17) & 0xff;

describe('real chunked upload, multi-target replication and terminal logs', () => {
  it('uploads image + 9 MiB video once, fans out to 3 targets, verifies bytes, and is idempotent/noop on replay', async () => {
    const env = await TestEnv.create();
    try {
      const targets = [
        await env.addTarget('归档盘 A'),
        await env.addTarget('相册盘 B'),
        await env.addTarget('离线盘 C'),
      ];
      const items = [
        { originalName: 'IMG_20261201_090500.jpg', data: IMAGE },
        {
          originalName: 'VID_20261202_120000.mp4',
          mediaKind: 'video' as const,
          mimeType: 'video/mp4',
          data: VIDEO,
        },
      ];
      const before = await statusFor(env, items[0]!);
      expect(before).toMatchObject({
        state: 'blue',
        verifiedCount: 0,
        enabledCount: 3,
        conflict: false,
        mediaId: null,
      });
      expect(before.targets.map((t: any) => t.state)).toEqual(['PENDING', 'PENDING', 'PENDING']);
      expect(before.targets.map((t: any) => t.displayName)).toEqual(['归档盘 A', '相册盘 B', '离线盘 C']);
      expect(typeof before.lastConfirmedAt).toBe('number');

      const key = '00000000-0000-4000-8000-000000000001';
      const op = await createOperation(env, items, { key });
      expect(op).toMatchObject({ kind: 'manual', mode: 'manual', albumName: 'Camera', state: 'OPEN' });
      expect(op.items).toHaveLength(2);
      expect(op.items.map((i: any) => i.ordinal)).toEqual([0, 1]);
      expect(op.items.every((i: any) => i.action === 'upload')).toBe(true);
      expect(op.items.every((i: any) => i.state === 'WAITING_UPLOAD' && typeof i.uploadSessionId === 'string')).toBe(true);
      expect(op.items[0].enabledCount).toBe(3);
      expect(op.finalizedAt).toBeNull();
      expect(op.logId).toBeNull();

      // Same Idempotency-Key returns the same operation even if the body differs.
      const replay = await env.client('POST', '/api/v1/operations', {
        albumName: 'Camera',
        mode: 'manual',
        requestedCount: null,
        items: [operationItem({ ...items[0]!, originalName: 'something-else.jpg' }, 0)],
      }, { 'idempotency-key': key });
      expect(replay.statusCode).toBe(200);
      expect(expectStatus(replay, 200).id).toBe(op.id);

      // Acceptance / partial bytes never make an object green.
      expect((await statusFor(env, items[0]!)).state).toBe('blue');

      const imageUpload = op.items[0].uploadSessionId;
      const initial = expectStatus(await env.client('GET', `/api/v1/uploads/${imageUpload}`), 200);
      expect(initial).toEqual({
        id: imageUpload,
        chunkSize: 4 * 1024 * 1024,
        receivedBytes: 0,
        nextChunk: 0,
        state: 'OPEN',
      });
      const tooEarly = await env.client('POST', `/api/v1/uploads/${imageUpload}/complete`, {});
      expect(tooEarly.statusCode).toBe(409);
      expect(errorOf(tooEarly).code).toBe('UPLOAD_STATE_INVALID');

      const imageComplete = await uploadWhole(env, imageUpload, IMAGE);
      expect(expectStatus(imageComplete!, 200)).toMatchObject({
        id: imageUpload,
        receivedBytes: IMAGE.length,
        state: 'COMPLETED',
      });

      // 9 MiB + 4 KiB video -> 3 chunks: 4 MiB + 4 MiB + 1 MiB + 4 KiB.
      const videoUpload = op.items[1].uploadSessionId;
      const videoChunks = chunkPlan(VIDEO, 4 * 1024 * 1024);
      expect(videoChunks.map((c) => c.length)).toEqual([4194304, 4194304, 1052672]);
      const first = expectStatus(await putChunk(env, videoUpload, 0, videoChunks[0]!), 200);
      expect(first).toMatchObject({ receivedBytes: 4194304, nextChunk: 1, state: 'UPLOADING' });
      // replay of the already committed seq 0 is idempotent
      expect(expectStatus(await putChunk(env, videoUpload, 0, videoChunks[0]!), 200)).toEqual(first);
      const differentReplay = await putChunk(
        env, videoUpload, 0, Buffer.from('different'), '0'.repeat(64),
      );
      expect(differentReplay.statusCode).toBe(409);
      expect(errorOf(differentReplay).code).toBe('CHUNK_REJECTED');
      expect(expectStatus(await env.client('GET', `/api/v1/uploads/${videoUpload}`), 200)).toEqual(first);

      const gap = await putChunk(env, videoUpload, 2, videoChunks[2]!);
      expect(gap.statusCode).toBe(409);
      expect(errorOf(gap).code).toBe('CHUNK_REJECTED');
      const wrongLength = await putChunk(env, videoUpload, 1, Buffer.from('not the full chunk'));
      expect(wrongLength.statusCode).toBe(422);
      expect(errorOf(wrongLength).code).toBe('CHUNK_REJECTED');
      const wrongDigest = await putChunk(env, videoUpload, 1, videoChunks[1]!, '0'.repeat(64));
      expect(wrongDigest.statusCode).toBe(422);
      expect(errorOf(wrongDigest).code).toBe('CHUNK_REJECTED');
      expect(expectStatus(await env.client('GET', `/api/v1/uploads/${videoUpload}`), 200)).toEqual(first);

      const second = expectStatus(await putChunk(env, videoUpload, 1, videoChunks[1]!), 200);
      expect(second).toMatchObject({ receivedBytes: 8388608, nextChunk: 2, state: 'UPLOADING' });
      const third = expectStatus(await putChunk(env, videoUpload, 2, videoChunks[2]!), 200);
      expect(third).toMatchObject({
        receivedBytes: VIDEO.length,
        nextChunk: 3,
        state: 'UPLOADING',
      });
      const finalChunkReplay = expectStatus(await putChunk(env, videoUpload, 2, videoChunks[2]!), 200);
      expect(finalChunkReplay).toEqual(third);

      const prematurelyDone = await getOperation(env, op.id);
      expect(prematurelyDone.state).toBe('OPEN');
      expect(prematurelyDone.items[1].state).toBe('WAITING_UPLOAD');

      const completed = expectStatus(await env.client('POST', `/api/v1/uploads/${videoUpload}/complete`, {}), 200);
      expect(completed).toMatchObject({ state: 'COMPLETED', receivedBytes: VIDEO.length, nextChunk: 3 });
      const repeatedComplete = expectStatus(await env.client('POST', `/api/v1/uploads/${videoUpload}/complete`, {}), 200);
      expect(repeatedComplete).toEqual(completed);

      const waitingRemote = expectStatus(await env.client('GET', `/api/v1/operations/${op.id}`), 200);
      expect(waitingRemote.state).toBe('RUNNING');
      expect(waitingRemote.items.every((i: any) => i.state === 'REPLICATING' && i.verifiedCount === 0)).toBe(true);
      // All bytes arrived but no replica is verified yet -> still blue.
      expect((await statusFor(env, items[1]!)).state).toBe('blue');

      await env.start();
      const terminal = await waitOperation(env, op.id);
      expect(terminal.state).toBe('COMPLETED');
      expect(terminal.finalizedAt).toEqual(expect.any(Number));
      expect(terminal.hint).toBeNull();
      expect(terminal.logId).toEqual(expect.any(String));
      expect(terminal.items.every((i: any) => i.state === 'DONE' && i.action === 'upload')).toBe(true);
      expect(terminal.items.every((i: any) => i.verifiedCount === 3 && i.enabledCount === 3)).toBe(true);
      expect(terminal.items.every((i: any) => i.targets.length === 3 && i.targets.every((t: any) => t.state === 'VERIFIED'))).toBe(true);

      // Regression for real-device finding: Worker-driven terminal transition
      // must clean staging immediately when a VERIFIED source exists, without
      // waiting for a later no-op operation or a server restart to do it.
      await waitFor(async () => (await readdir(env.runtime.service.stagingDir)).length === 0, {
        label: 'staging cleanup right after Worker terminal transition',
      });
      const immediateMediaRows = env.runtime.db.prepare('SELECT source_upload_id FROM media').all() as Array<{
        source_upload_id: string | null;
      }>;
      expect(immediateMediaRows.every((m) => m.source_upload_id === null)).toBe(true);

      for (const media of items) {
        for (const target of targets) {
          const expectedPath = join(target.path, 'Camera', media.originalName);
          const actual = await readFile(expectedPath);
          expect(actual.equals(media.data), expectedPath).toBe(true);
          expect(await fileDigest(expectedPath)).toEqual({ size: media.data.length, sha256: sha256(media.data) });
        }
        const status = await statusFor(env, media);
        expect(status).toMatchObject({ state: 'green', verifiedCount: 3, enabledCount: 3, conflict: false });
        expect(typeof status.mediaId).toBe('string');
        expect(status.targets.every((t: any) => t.state === 'VERIFIED' && t.reason === null)).toBe(true);
        expect(status.lastConfirmedAt).toEqual(expect.any(Number));
      }

      const logs = expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200);
      expect(logs.logs).toHaveLength(1);
      expect(logs.nextCursor).toBeNull();
      const log = logs.logs[0];
      expect(Object.keys(log).sort()).toEqual(
        ['id', 'kind', 'createdAt', 'finalizedAt', 'successCount', 'doubtful', 'notes'].sort(),
      );
      expect(log).toMatchObject({
        id: terminal.logId,
        kind: 'manual',
        successCount: 2,
        doubtful: [],
      });
      expect(log.finalizedAt).toEqual(expect.any(Number));
      const logText = JSON.stringify(log);
      for (const forbidden of ['sha256', 'sizeBytes', 'size_bytes', 'errorCode', 'targets', 'replicas', 'stack']) {
        expect(logText).not.toContain(forbidden);
      }

      // Every final file is the original name under the album; only internal staging is extra.
      const cameraA = await readdir(join(targets[0]!.path, 'Camera'));
      expect(cameraA.sort()).toEqual(items.map((i) => i.originalName).sort());
      expect((await readdir(targets[0]!.path)).sort()).toEqual(['.imageback', 'Camera']);

      // A new operation on already-green items is a noop: no upload, no new writes, success count 0.
      const beforeStats = new Map<string, Awaited<ReturnType<typeof fileStats>>>();
      for (const media of items) {
        for (const target of targets) {
          const p = join(target.path, 'Camera', media.originalName);
          beforeStats.set(p, await fileStats(p));
        }
      }
      const noop = await createOperation(env, items);
      expect(noop.id).not.toBe(op.id);
      expect(noop.state).toBe('COMPLETED');
      expect(noop.items.every((i: any) => i.action === 'noop' && i.state === 'NOOP' && i.uploadSessionId === null)).toBe(true);
      expect(noop.logId).toEqual(expect.any(String));
      const noopLog = expectStatus(await env.client('GET', `/api/v1/logs/${noop.logId}`), 200);
      expect(noopLog).toMatchObject({ kind: 'manual', successCount: 0, doubtful: [] });
      expect(noopLog.notes.join('\n')).toContain('2 项已全部校验，无需重复写入');
      for (const [p, beforeStat] of beforeStats) {
        const afterStat = await fileStats(p);
        expect(afterStat.ino).toBe(beforeStat.ino);
        expect(afterStat.mtimeMs).toBe(beforeStat.mtimeMs);
      }
      expect(expectStatus(await env.client('GET', '/api/v1/logs?limit=30'), 200).logs).toHaveLength(2);

      // Staging is removed only after a terminal operation with at least one VERIFIED source exists.
      await waitFor(async () => (await readdir(env.runtime.service.stagingDir)).length === 0, {
        label: 'staging cleanup',
      });
      const mediaRows = env.runtime.db.prepare('SELECT source_upload_id FROM media').all() as Array<{
        source_upload_id: string | null;
      }>;
      expect(mediaRows.every((m) => m.source_upload_id === null)).toBe(true);
    } finally {
      await env.dispose();
    }
  });
});
