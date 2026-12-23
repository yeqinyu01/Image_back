import { randomBytes } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { get as httpGet } from 'node:http';
import { mkdir, open, readFile, readdir, rename, rm, rmdir, stat, symlink, unlink, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import sharp from 'sharp';
import ffmpegInstaller from '@ffmpeg-installer/ffmpeg';
import { describe, expect, it } from 'vitest';
import { ManualClock } from '../src/clock.js';
import { createContentStream } from '../src/library-http.js';
import {
  TestEnv,
  createOperation,
  errorOf,
  expectStatus,
  sha256,
  uploadWhole,
  waitFor,
  waitOperation,
  type MediaInput,
} from './helpers.js';

const FIXTURE_DIR = fileURLToPath(new URL('./fixtures/', import.meta.url));

function topLevelAtomOffsets(data: Buffer): Record<string, number> {
  const offsets: Record<string, number> = {};
  let position = 0;
  while (position + 8 <= data.length) {
    let size = data.readUInt32BE(position);
    const type = data.toString('ascii', position + 4, position + 8);
    if (size === 1 && position + 16 <= data.length) {
      size = Number(data.readBigUInt64BE(position + 8));
    }
    if (size < 8 || position + size > data.length) break;
    if (!(type in offsets)) offsets[type] = position;
    position += size;
  }
  return offsets;
}

async function jpeg(background: { r: number; g: number; b: number }): Promise<Buffer> {
  return sharp({
    create: { width: 96, height: 64, channels: 3, background },
  })
    .jpeg({ quality: 88 })
    .toBuffer();
}

async function uploadReady(env: TestEnv, items: MediaInput[], albumName: string): Promise<any> {
  await env.start();
  const operation = await createOperation(env, items, { albumName });
  for (const item of operation.items) {
    const input = items[item.ordinal as number]!;
    expectStatus(await uploadWhole(env, item.uploadSessionId as string, input.data), 200);
  }
  const terminal = await waitOperation(env, operation.id as string);
  expect(terminal.state, JSON.stringify(terminal)).toBe('COMPLETED');
  await waitFor(async () => (await readdir(env.runtime.service.stagingDir)).length === 0, {
    label: 'terminal staging cleanup before library snapshot',
  });
  return terminal;
}

function dbFingerprint(env: TestEnv): Record<string, string> {
  const tables = [
    'settings',
    'backup_targets',
    'albums',
    'media',
    'operations',
    'operation_items',
    'upload_sessions',
    'upload_chunks',
    'replicas',
    'backup_logs',
    'backfill_controls',
    'backfill_plans',
    'backfill_exclusions',
    'verification_jobs',
  ];
  const result: Record<string, string> = {};
  for (const table of tables) {
    const rows = env.runtime.db.prepare(`SELECT * FROM ${table}`).all() as unknown[];
    result[table] = rows.map((row) => JSON.stringify(row)).sort().join('\n');
  }
  return result;
}

async function treeDigest(root: string): Promise<Record<string, string>> {
  const result: Record<string, string> = {};
  async function walk(directory: string, prefix: string): Promise<void> {
    let entries;
    try {
      entries = await readdir(directory, { withFileTypes: true });
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code === 'ENOENT') return;
      throw error;
    }
    for (const entry of entries.sort((a, b) => a.name.localeCompare(b.name))) {
      const relativeName = prefix ? `${prefix}/${entry.name}` : entry.name;
      const path = join(directory, entry.name);
      if (entry.isSymbolicLink()) result[relativeName] = 'symlink';
      else if (entry.isDirectory()) await walk(path, relativeName);
      else if (entry.isFile()) result[relativeName] = sha256(await readFile(path));
    }
  }
  await walk(root, '');
  return result;
}

async function drainStream(
  body: NodeJS.ReadableStream,
  completed: Promise<boolean>,
): Promise<{ chunks: Buffer[]; completed: boolean }> {
  const chunks: Buffer[] = [];
  await new Promise<void>((resolve) => {
    let settled = false;
    const done = (): void => {
      if (settled) return;
      settled = true;
      resolve();
    };
    body.on('data', (chunk: Buffer) => chunks.push(chunk));
    body.on('error', done);
    body.on('end', done);
    body.on('close', done);
  });
  return { chunks, completed: await completed };
}

describe('authenticated read-only online library', () => {
  it('lists canonical albums/media and serves authenticated bytes, ranges, HEAD and real thumbnails without writes', async () => {
    const env = await TestEnv.create();
    try {
      const targetA = await env.addTarget('Archive A');
      const targetB = await env.addTarget('Archive B');
      const image = await jpeg({ r: 25, g: 110, b: 190 });
      const video = await readFile(join(FIXTURE_DIR, 'tiny-h264.mp4'));
      const items: MediaInput[] = [
        { originalName: 'evidence.jpg', data: image },
        { originalName: 'movie.mp4', mediaKind: 'video', mimeType: 'video/mp4', data: video },
      ];
      await uploadReady(env, items, 'Camera');
      const dbBefore = dbFingerprint(env);
      const treeBefore = await treeDigest(env.targetsRoot);

      const albumPage = expectStatus(await env.client('GET', '/api/v1/library/albums?limit=50'), 200);
      expect(albumPage.nextCursor).toBeNull();
      expect(albumPage.items).toHaveLength(1);
      const album = albumPage.items[0];
      expect(Object.keys(album).sort()).toEqual([
        'albumId',
        'availableCount',
        'coverMediaId',
        'imageCount',
        'name',
        'totalBytes',
        'videoCount',
      ]);
      expect(album).toMatchObject({
        name: 'Camera',
        availableCount: 2,
        imageCount: 1,
        videoCount: 1,
        totalBytes: image.length + video.length,
      });
      expect(album.albumId).toMatch(/^alb_[0-9a-f]{32}$/);
      expect(album.coverMediaId).toMatch(/^[A-Za-z0-9_-]{1,100}$/);

      const mediaUrl = `/api/v1/library/albums/${album.albumId}/media?limit=60`;
      const mediaPage = expectStatus(await env.client('GET', mediaUrl), 200);
      expect(mediaPage.album).toEqual(album);
      expect(mediaPage.nextCursor).toBeNull();
      expect(mediaPage.items).toHaveLength(2);
      expect(mediaPage.items.map((item: any) => item.originalName).sort()).toEqual([
        'evidence.jpg',
        'movie.mp4',
      ]);
      const imageDto = mediaPage.items.find((item: any) => item.originalName === 'evidence.jpg');
      const videoDto = mediaPage.items.find((item: any) => item.originalName === 'movie.mp4');
      expect(imageDto).toEqual({
        mediaId: expect.any(String),
        originalName: 'evidence.jpg',
        mediaKind: 'image',
        mimeType: 'image/jpeg',
        sizeBytes: image.length,
        sha256: sha256(image),
        dateAdded: expect.any(Number),
        durationMs: null,
      });
      expect(videoDto).toMatchObject({
        originalName: 'movie.mp4',
        mediaKind: 'video',
        mimeType: 'video/mp4',
        sizeBytes: video.length,
        sha256: sha256(video),
      });
      expect(album.coverMediaId).toBe(imageDto.mediaId);
      expect(new Set(mediaPage.items.map((item: any) => item.mediaId)).size).toBe(2);

      const contentUrl = (id: string): string => `/api/v1/library/media/${id}/content`;
      const imageUrl = contentUrl(imageDto.mediaId);
      const videoUrl = contentUrl(videoDto.mediaId);
      const etag = `"${sha256(image)}-${image.length}"`;

      const full = await env.client('GET', imageUrl);
      expect(full.statusCode).toBe(200);
      expect(full.rawPayload).toEqual(image);
      expect(full.headers['content-type']).toBe('image/jpeg');
      expect(full.headers['content-length']).toBe(String(image.length));
      expect(full.headers['accept-ranges']).toBe('bytes');
      expect(full.headers.etag).toBe(etag);
      expect(full.headers.etag).toMatch(/^"[0-9a-f]{64}-[0-9]+"$/);
      expect(full.headers['cache-control']).toBe('private, no-store');
      expect(full.headers['content-disposition']).toContain("filename*=UTF-8''evidence.jpg");
      expect(full.headers['content-security-policy']).toContain("default-src 'none'");

      const head = await env.client('HEAD', imageUrl);
      expect(head.statusCode).toBe(200);
      expect(head.rawPayload.length).toBe(0);
      expect(head.headers['content-length']).toBe(String(image.length));
      expect(head.headers['content-type']).toBe('image/jpeg');
      expect(head.headers.etag).toBe(etag);
      expect(head.headers['accept-ranges']).toBe('bytes');
      expect(head.headers['cache-control']).toBe('private, no-store');

      const videoEtag = `"${sha256(video)}-${video.length}"`;
      const openRange = await env.client('GET', videoUrl, undefined, { range: 'bytes=48-' });
      expect(openRange.statusCode).toBe(206);
      expect(openRange.rawPayload).toEqual(video.subarray(48));
      expect(openRange.headers.etag).toBe(videoEtag);
      expect(openRange.headers['content-range']).toBe(`bytes 48-${video.length - 1}/${video.length}`);
      expect(openRange.headers['content-length']).toBe(String(video.length - 48));
      expect(openRange.headers['accept-ranges']).toBe('bytes');
      expect(openRange.headers['cache-control']).toBe('private, no-store');

      const closedRange = await env.client('GET', videoUrl, undefined, { range: 'bytes=3-17' });
      expect(closedRange.statusCode).toBe(206);
      expect(closedRange.rawPayload).toEqual(video.subarray(3, 18));
      expect(closedRange.headers['content-range']).toBe(`bytes 3-17/${video.length}`);

      const suffixRange = await env.client('GET', videoUrl, undefined, { range: 'bytes=-12' });
      expect(suffixRange.statusCode).toBe(206);
      expect(suffixRange.rawPayload).toEqual(video.subarray(video.length - 12));

      const matchingIfRange = await env.client('GET', videoUrl, undefined, {
        range: 'bytes=48-',
        'if-range': videoEtag,
      });
      expect(matchingIfRange.statusCode).toBe(206);
      expect(matchingIfRange.rawPayload).toEqual(video.subarray(48));

      const staleIfRange = await env.client('GET', videoUrl, undefined, {
        range: 'bytes=48-',
        'if-range': '"stale-etag"',
      });
      expect(staleIfRange.statusCode).toBe(200);
      expect(staleIfRange.rawPayload).toEqual(video);
      expect(staleIfRange.headers['content-range']).toBeUndefined();

      const unknownRangeUnit = await env.client('GET', videoUrl, undefined, { range: 'items=0-1' });
      expect(unknownRangeUnit.statusCode).toBe(200);
      expect(unknownRangeUnit.rawPayload).toEqual(video);
      expect(unknownRangeUnit.headers['content-range']).toBeUndefined();

      const invalidRanges = [
        `bytes=${video.length}-`,
        'bytes=20-10',
        'bytes=0-1,5-6',
        'bytes=-0',
      ];
      for (const range of invalidRanges) {
        const rejected = await env.client('GET', videoUrl, undefined, { range });
        expect(rejected.statusCode, range).toBe(416);
        expect(errorOf(rejected), range).toMatchObject({
          code: 'RANGE_NOT_SATISFIABLE',
          retryable: false,
        });
        expect(rejected.headers['content-range']).toBe(`bytes */${video.length}`);
        expect(rejected.headers['content-type']).toContain('application/json');
      }

      const thumbnailUrl = (id: string): string => `/api/v1/library/media/${id}/thumbnail`;
      const imageThumb = await env.client('GET', thumbnailUrl(imageDto.mediaId));
      expect(imageThumb.statusCode).toBe(200);
      expect(imageThumb.headers['content-type']).toBe('image/webp');
      expect(imageThumb.headers['cache-control']).toBe('private, max-age=3600');
      expect(imageThumb.headers['content-length']).toBe(String(imageThumb.rawPayload.length));
      expect(imageThumb.rawPayload.subarray(0, 4).toString('ascii')).toBe('RIFF');
      expect(imageThumb.rawPayload.subarray(8, 12).toString('ascii')).toBe('WEBP');
      expect(imageThumb.rawPayload.length).toBeGreaterThan(20);
      expect(imageThumb.rawPayload.length).toBeLessThan(image.length);
      expect(imageThumb.headers.etag).toMatch(/^"tb-[0-9a-f]{32}"$/);

      const videoThumb = await env.client('GET', thumbnailUrl(videoDto.mediaId));
      expect(videoThumb.statusCode).toBe(200);
      expect(videoThumb.headers['content-type']).toBe('image/jpeg');
      expect(videoThumb.rawPayload.subarray(0, 2)).toEqual(Buffer.from([0xff, 0xd8]));
      expect(videoThumb.rawPayload.length).toBeGreaterThan(100);

      const cacheDir = join(env.dataDir, 'derived', 'thumbnails');
      const cacheFiles = await readdir(cacheDir);
      expect(cacheFiles).toHaveLength(2);
      expect(cacheFiles.every((name) => /^[0-9a-f]{64}\.(webp|jpg)$/.test(name))).toBe(true);
      const imageThumbAgain = await env.client('GET', thumbnailUrl(imageDto.mediaId));
      expect(imageThumbAgain.statusCode).toBe(200);
      expect(imageThumbAgain.rawPayload).toEqual(imageThumb.rawPayload);
      expect(imageThumbAgain.headers.etag).toBe(imageThumb.headers.etag);
      expect(await readdir(cacheDir)).toHaveLength(2);

      // Every library route requires the client Bearer; an admin cookie is not
      // a substitute, and errors do not reveal a target path.
      const protectedGets = [
        '/api/v1/library/albums?limit=50',
        mediaUrl,
        thumbnailUrl(imageDto.mediaId),
        imageUrl,
      ];
      for (const url of protectedGets) {
        for (const headers of [
          {} as Record<string, string>,
          { authorization: 'Bearer wrong-token' },
          { cookie: env.cookie },
        ]) {
          const denied = await env.app.inject({ method: 'GET', url, headers });
          expect(denied.statusCode, url).toBe(401);
          expect(errorOf(denied).code, url).toBe('UNAUTHENTICATED');
          expect(denied.body).not.toContain(env.targetsRoot);
          expect(denied.headers.etag).toBeUndefined();
        }
      }
      const deniedHead = await env.app.inject({ method: 'HEAD', url: imageUrl });
      expect(deniedHead.statusCode).toBe(401);
      expect(deniedHead.rawPayload.length).toBe(0);
      // Restoring Fastify's normal automatic HEAD behavior also preserves the
      // pre-existing non-library surfaces such as /health.
      const healthHead = await env.app.inject({ method: 'HEAD', url: '/health' });
      expect(healthHead.statusCode).toBe(200);
      expect(healthHead.rawPayload.length).toBe(0);
      // Only original content may be probed with HEAD. The three metadata/
      // thumbnail GET routes explicitly suppress Fastify's automatic HEAD.
      for (const url of ['/api/v1/library/albums?limit=50', mediaUrl, thumbnailUrl(imageDto.mediaId)]) {
        const notAllowed = await env.client('HEAD', url);
        expect(notAllowed.statusCode, url).toBe(404);
        expect(notAllowed.rawPayload.length, url).toBe(0);
      }

      // Unsupported write verbs are not routes; reads never alter backup state.
      const post = await env.client('POST', '/api/v1/library/albums?limit=50');
      expect(post.statusCode).toBe(404);
      expect(errorOf(post).code).toBe('NOT_FOUND');

      expect(dbFingerprint(env)).toEqual(dbBefore);
      expect(await treeDigest(env.targetsRoot)).toEqual(treeBefore);
      expect(await readFile(join(targetA.path, 'Camera', 'evidence.jpg'))).toEqual(image);
      expect(await readFile(join(targetB.path, 'Camera', 'movie.mp4'))).toEqual(video);
    } finally {
      await env.dispose();
    }
  });

  it('pins online reads to the first live target, does not fall back to a mirror, allows a disabled primary, and promotes the next target only after removal', async () => {
      const env = await TestEnv.create();
    try {
      const targetA = await env.addTarget('Target A');
      const targetB = await env.addTarget('Target B');
      const data = await jpeg({ r: 120, g: 40, b: 150 });
      const items: MediaInput[] = [{ originalName: 'evidence.jpg', data }];
      await uploadReady(env, items, 'Live');

      const albumPage = expectStatus(await env.client('GET', '/api/v1/library/albums'), 200);
      const album = albumPage.items[0];
      const mediaPage = expectStatus(
        await env.client('GET', `/api/v1/library/albums/${album.albumId}/media`),
        200,
      );
      const mediaId = mediaPage.items[0].mediaId as string;
      const contentUrl = `/api/v1/library/media/${mediaId}/content`;
      const thumbnailUrl = `/api/v1/library/media/${mediaId}/thumbnail`;

      // A database-external file in the same target folder is never a media entry.
      await writeFile(join(targetA.path, 'Live', 'manual.jpg'), Buffer.from('not registered'));
      expect(expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items[0]).toMatchObject({
        availableCount: 1,
        imageCount: 1,
      });

      const source = await env.client('GET', contentUrl);
      expect(source.statusCode).toBe(200);
      expect(source.rawPayload).toEqual(data);
      expect((await env.client('GET', thumbnailUrl)).statusCode).toBe(200);

      // The second target is a backup mirror, not an online read fallback.
      // Missing bytes in the first target must not silently be served from it.
      await unlink(join(targetA.path, 'Live', 'evidence.jpg'));
      for (const url of [contentUrl, thumbnailUrl]) {
        const noMirrorFallback = await env.client('GET', url);
        expect(noMirrorFallback.statusCode, url).toBe(404);
        expect(errorOf(noMirrorFallback), url).toMatchObject({
          code: 'LIBRARY_MEDIA_UNAVAILABLE',
          retryable: false,
        });
      }
      expect(expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items).toHaveLength(0);
      expect(
        env.runtime.db
          .prepare('SELECT state FROM replicas WHERE media_id = ? AND target_id = ?')
          .get(mediaId, targetA.id),
      ).toEqual({ state: 'VERIFIED' });
      expect(await readFile(join(targetB.path, 'Live', 'evidence.jpg'))).toEqual(data);

      // Restoration is visible immediately. A disabled target is still the
      // same first target for reads: enabled only controls backup writes.
      await writeFile(join(targetA.path, 'Live', 'evidence.jpg'), data);
      expect((await env.client('GET', contentUrl)).rawPayload).toEqual(data);
      const offlineA = `${targetA.path}-offline`;
      await rename(targetA.path, offlineA);
      try {
        for (const url of ['/api/v1/library/albums', contentUrl]) {
          const firstTargetDown = await env.client('GET', url);
          expect(firstTargetDown.statusCode, url).toBe(503);
          expect(errorOf(firstTargetDown), url).toMatchObject({
            code: 'TARGET_UNAVAILABLE',
            retryable: true,
          });
        }
      } finally {
        await rename(offlineA, targetA.path);
      }
      expectStatus(await env.admin('PATCH', `/api/v1/admin/targets/${targetA.id}`, { enabled: false }), 200);
      const fromDisabledTarget = await env.client('GET', contentUrl);
      expect(fromDisabledTarget.statusCode).toBe(200);
      expect(fromDisabledTarget.rawPayload).toEqual(data);
      expect(expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items).toHaveLength(1);

      // Removing the first target promotes the next still-configured target;
      // the removed target is no longer a candidate.
      expectStatus(await env.admin('DELETE', `/api/v1/admin/targets/${targetA.id}`), 200);
      const fromPromotedTarget = await env.client('GET', contentUrl);
      expect(fromPromotedTarget.statusCode).toBe(200);
      expect(fromPromotedTarget.rawPayload).toEqual(data);
      expect(
        env.runtime.db
          .prepare('SELECT state FROM replicas WHERE media_id = ? AND target_id = ?')
          .get(mediaId, targetA.id),
      ).toEqual({ state: 'VERIFIED' });
      // Once the last readable formal source is removed, no cached thumbnail
      // or file from the removed target can keep the media visible.
      expectStatus(await env.admin('DELETE', `/api/v1/admin/targets/${targetB.id}`), 200);
      for (const url of [contentUrl, thumbnailUrl]) {
        const unavailable = await env.client('GET', url);
        expect(unavailable.statusCode, url).toBe(404);
        expect(errorOf(unavailable), url).toMatchObject({
          code: 'LIBRARY_MEDIA_UNAVAILABLE',
          retryable: false,
        });
      }
      expect(expectStatus(await env.client('GET', '/api/v1/library/albums'), 200)).toEqual({
        items: [],
        nextCursor: null,
      });
      const albumUnavailable = await env.client(
        'GET',
        `/api/v1/library/albums/${album.albumId}/media`,
      );
      expect(albumUnavailable.statusCode).toBe(404);
      expect(errorOf(albumUnavailable).code).toBe('LIBRARY_ALBUM_UNAVAILABLE');
      // Removal excluded the source from the read view but did not delete its file.
      expect(await readFile(join(targetB.path, 'Live', 'evidence.jpg'))).toEqual(data);
    } finally {
      await env.dispose();
    }
  });

  it('aggregates album aliases, keeps deterministic keyset pages, and remains stable after files disappear', async () => {
    const clock = new ManualClock(1_800_000_000_000);
    const env = await TestEnv.create({ clock });
    try {
      const target = await env.addTarget('Archive');
      const tiny = (label: string): MediaInput => ({
        originalName: `${label}.png`,
        mediaKind: 'image',
        mimeType: 'image/png',
        data: Buffer.from(`stored-media-fixture-${label}-`.repeat(3)),
      });

      for (const [albumName, label] of [
        ['Gamma', 'g1'],
        ['Alpha', 'a1'],
        ['Beta', 'b1'],
        ['ALPHA', 'a2'],
      ] as const) {
        await uploadReady(env, [tiny(label)], albumName);
        clock.advance(1000);
      }
      const allAlbums = expectStatus(await env.client('GET', '/api/v1/library/albums?limit=100'), 200);
      expect(allAlbums.nextCursor).toBeNull();
      expect(allAlbums.items.map((item: any) => item.name)).toEqual(['Alpha', 'Beta', 'Gamma']);
      expect(allAlbums.items.map((item: any) => item.availableCount)).toEqual([2, 1, 1]);
      const alphaId = allAlbums.items.find((item: any) => item.name === 'Alpha').albumId as string;
      expect(
        env.runtime.db.prepare("SELECT COUNT(*) AS n FROM albums WHERE album_key = 'alpha'").get(),
      ).toEqual({ n: 1 });
      expect(env.runtime.db.prepare("SELECT COUNT(*) AS n FROM media WHERE album_name = 'Alpha'").get()).toEqual({
        n: 2,
      });

      const first = expectStatus(await env.client('GET', '/api/v1/library/albums?limit=1'), 200);
      expect(first.items.map((item: any) => item.name)).toEqual(['Alpha']);
      expect(typeof first.nextCursor).toBe('string');

      // Delete the boundary album's formal files after obtaining its cursor.
      // A keyset cursor still continues at Beta rather than skipping a row as
      // an offset cursor would.
      await unlink(join(target.path, 'Alpha', 'a1.png'));
      await unlink(join(target.path, 'Alpha', 'a2.png'));
      const second = expectStatus(
        await env.client(
          'GET',
          `/api/v1/library/albums?limit=1&cursor=${encodeURIComponent(first.nextCursor)}`,
        ),
        200,
      );
      expect(second.items.map((item: any) => item.name)).toEqual(['Beta']);
      expect(typeof second.nextCursor).toBe('string');
      const third = expectStatus(
        await env.client(
          'GET',
          `/api/v1/library/albums?limit=1&cursor=${encodeURIComponent(second.nextCursor)}`,
        ),
        200,
      );
      expect(third.items.map((item: any) => item.name)).toEqual(['Gamma']);
      expect(third.nextCursor).toBeNull();
      expect(expectStatus(await env.client('GET', '/api/v1/library/albums?limit=100'), 200).items.map((item: any) => item.name)).toEqual([
        'Beta',
        'Gamma',
      ]);
      const hiddenAlbum = await env.client('GET', `/api/v1/library/albums/${alphaId}/media`);
      expect(hiddenAlbum.statusCode).toBe(404);
      expect(errorOf(hiddenAlbum).code).toBe('LIBRARY_ALBUM_UNAVAILABLE');

      for (let index = 1; index <= 5; index++) {
        await uploadReady(env, [tiny(`p${index}`)], 'Paged');
        clock.advance(1000);
      }
      const paged = expectStatus(await env.client('GET', '/api/v1/library/albums?limit=100'), 200).items.find(
        (item: any) => item.name === 'Paged',
      );
      expect(paged).toMatchObject({
        availableCount: 5,
        imageCount: 5,
        videoCount: 0,
      });

      const pagedUrl = (cursor: string | null, limit = 2): string =>
        `/api/v1/library/albums/${paged.albumId}/media?limit=${limit}` +
        (cursor === null ? '' : `&cursor=${encodeURIComponent(cursor)}`);
      const mediaFirst = expectStatus(await env.client('GET', pagedUrl(null)), 200);
      expect(mediaFirst.album).toEqual(paged);
      expect(mediaFirst.items.map((item: any) => item.originalName)).toEqual(['p5.png', 'p4.png']);
      expect(mediaFirst.items[0].dateAdded).toBeGreaterThan(mediaFirst.items[1].dateAdded);
      expect(typeof mediaFirst.nextCursor).toBe('string');

      // Remove both rows already returned on page one, including the boundary
      // row. The old cursor still resumes at p3 without a skip or duplicate.
      await unlink(join(target.path, 'Paged', 'p5.png'));
      await unlink(join(target.path, 'Paged', 'p4.png'));
      const mediaSecond = expectStatus(
        await env.client('GET', pagedUrl(mediaFirst.nextCursor)),
        200,
      );
      expect(mediaSecond.items.map((item: any) => item.originalName)).toEqual(['p3.png', 'p2.png']);
      expect(mediaSecond.album).toMatchObject({ availableCount: 3, imageCount: 3 });
      const seenIds = [...mediaFirst.items, ...mediaSecond.items].map((item: any) => item.mediaId);
      expect(new Set(seenIds).size).toBe(4);
      const mediaThird = expectStatus(
        await env.client('GET', pagedUrl(mediaSecond.nextCursor)),
        200,
      );
      expect(mediaThird.items.map((item: any) => item.originalName)).toEqual(['p1.png']);
      expect(mediaThird.nextCursor).toBeNull();

      const betaId = allAlbums.items.find((item: any) => item.name === 'Beta').albumId as string;
      for (const url of [
        `/api/v1/library/albums/${betaId}/media?cursor=${encodeURIComponent(mediaFirst.nextCursor)}`,
        `/api/v1/library/albums?cursor=not-a-real-cursor`,
        `/api/v1/library/albums?cursor=`,
        `/api/v1/library/albums/${betaId}/media?cursor=${encodeURIComponent(first.nextCursor)}`,
        '/api/v1/library/albums?limit=0',
        '/api/v1/library/albums?limit=101',
      ]) {
        const invalid = await env.client('GET', url);
        expect(invalid.statusCode, url).toBe(422);
        expect(errorOf(invalid).code, url).toBe('INVALID_INPUT');
      }
      const unknownAlbum = await env.client('GET', '/api/v1/library/albums/alb_notreal/media');
      expect(unknownAlbum.statusCode).toBe(404);
      expect(errorOf(unknownAlbum).code).toBe('LIBRARY_ALBUM_UNAVAILABLE');
      const tamperedMedia = await env.client(
        'GET',
        '/api/v1/library/media/..%2F..%2Fdata%2Fapp.db/content',
      );
      expect(tamperedMedia.statusCode).toBe(404);
      expect(errorOf(tamperedMedia).code).toBe('LIBRARY_MEDIA_UNAVAILABLE');
    } finally {
      await env.dispose();
    }
  });

  it('lists from live directory entries and hides a verified filename replaced by a non-regular entry', async () => {
    const env = await TestEnv.create();
    try {
      const target = await env.addTarget('Directory Listing');
      const data = await jpeg({ r: 40, g: 150, b: 90 });
      await uploadReady(env, [{ originalName: 'entry.jpg', data }], 'Entries');
      expect(expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items[0]).toMatchObject({
        availableCount: 1,
        imageCount: 1,
      });

      const formalPath = join(target.path, 'Entries', 'entry.jpg');
      const preservedPath = join(target.path, 'Entries', 'entry.jpg.preserved');
      await rename(formalPath, preservedPath);
      await mkdir(formalPath);
      try {
        expect(expectStatus(await env.client('GET', '/api/v1/library/albums'), 200)).toEqual({
          items: [],
          nextCursor: null,
        });
        const mediaId = env.runtime.db.prepare('SELECT id FROM media').get() as { id: string };
        expect((await env.client('GET', `/api/v1/library/media/${mediaId.id}/content`)).statusCode).toBe(404);
      } finally {
        await rmdir(formalPath);
        await rename(preservedPath, formalPath);
      }
      expect(expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items[0]).toMatchObject({
        availableCount: 1,
        imageCount: 1,
      });
    } finally {
      await env.dispose();
    }
  });

  it('keeps media and original reads available when thumbnails cannot be decoded', async () => {
    const env = await TestEnv.create();
    try {
      await env.addTarget('Archive');
      const brokenImage = Buffer.from('not-an-image-but-a-verified-original-file-'.repeat(2));
      const brokenVideo = Buffer.from('not-a-video-but-a-verified-original-file-'.repeat(2));
      await uploadReady(
        env,
        [
          { originalName: 'broken.jpg', data: brokenImage },
          { originalName: 'broken.mp4', mediaKind: 'video', mimeType: 'video/mp4', data: brokenVideo },
        ],
        'Broken',
      );
      const album = expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items[0];
      expect(album).toMatchObject({ availableCount: 2, imageCount: 1, videoCount: 1 });
      const media = expectStatus(
        await env.client('GET', `/api/v1/library/albums/${album.albumId}/media`),
        200,
      ).items;
      for (const item of media) {
        const thumbnail = await env.client(
          'GET',
          `/api/v1/library/media/${item.mediaId}/thumbnail`,
        );
        expect(thumbnail.statusCode, item.originalName).toBe(404);
        expect(errorOf(thumbnail), item.originalName).toMatchObject({
          code: 'THUMBNAIL_UNAVAILABLE',
          retryable: false,
        });
        expect(thumbnail.body).not.toContain(env.targetsRoot);
        const content = await env.client('GET', `/api/v1/library/media/${item.mediaId}/content`);
        expect(content.statusCode).toBe(200);
        expect(content.rawPayload).toEqual(item.mediaKind === 'image' ? brokenImage : brokenVideo);
      }
      // Decode failure is non-fatal: both entries and their counts stay visible.
      const after = expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items[0];
      expect(after).toEqual(album);
      const dbRows = env.runtime.db
        .prepare("SELECT state FROM replicas ORDER BY media_id, target_id")
        .all() as Array<{ state: string }>;
      expect(dbRows).toHaveLength(2);
      expect(dbRows.every((row) => row.state === 'VERIFIED')).toBe(true);
    } finally {
      await env.dispose();
    }
  });

  it('holds back bytes and reports failure when a partial verified stream changes', async () => {
    const env = await TestEnv.create();
    try {
      await env.addTarget('Archive');
      const data = Buffer.from('immutable-verified-source-before-external-change');
      await uploadReady(env, [{ originalName: 'stream.jpg', data }], 'Streaming');
      const album = expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items[0];
      const mediaId = expectStatus(
        await env.client('GET', `/api/v1/library/albums/${album.albumId}/media`),
        200,
      ).items[0].mediaId as string;
      const opened = await env.runtime.library.openVerifiedSource(mediaId);
      try {
        const writer = await open(opened.file.path, 'r+');
        try {
          await writer.write(Buffer.alloc(data.length, 0x58), 0, data.length, 0);
        } finally {
          await writer.close();
        }
        const start = 10;
        const stream = createContentStream(opened.file, start, opened.media.size_bytes - 1, opened.media.sha256);
        const result = await drainStream(stream.body, stream.completed);
        expect(result.completed).toBe(false);
        expect(Buffer.concat(result.chunks).length).toBeLessThan(data.length - start);
      } finally {
        await opened.file.handle.close().catch(() => undefined);
      }
      // The read did not repair, hide, or rewrite the externally changed file.
      const replica = env.runtime.db
        .prepare('SELECT state FROM replicas WHERE media_id = ?')
        .get(mediaId);
      expect(replica).toEqual({ state: 'VERIFIED' });
      expect(await readFile(opened.file.path)).toEqual(Buffer.alloc(data.length, 0x58));
    } finally {
      await env.dispose();
    }
  });

  it('aborts a real HTTP full response before Content-Length is reached when verified bytes fail SHA-256', async () => {
    const env = await TestEnv.create();
    try {
      const target = await env.addTarget('Archive');
      const data = Buffer.alloc(200_000);
      for (let index = 0; index < data.length; index++) data[index] = (index * 13 + 7) & 0xff;
      await uploadReady(env, [{ originalName: 'network-stream.jpg', data }], 'Network Streaming');
      const album = expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items[0];
      const mediaId = expectStatus(
        await env.client('GET', `/api/v1/library/albums/${album.albumId}/media`),
        200,
      ).items[0].mediaId as string;
      const address = await env.app.listen({ host: '127.0.0.1', port: 0 });
      const url = `${address}/api/v1/library/media/${mediaId}/content`;
      const token = env.token;
      const request = (): Promise<{
        status: number;
        bytes: number;
        complete: boolean;
        ended: boolean;
        error: string | null;
      }> =>
        new Promise((resolve) => {
          let settled = false;
          let status = 0;
          let bytes = 0;
          let ended = false;
          let complete = false;
          let error: string | null = null;
          const finish = (): void => {
            if (settled) return;
            settled = true;
            resolve({ status, bytes, complete, ended, error });
          };
          const req = httpGet(
            url,
            { headers: { authorization: `Bearer ${token}`, 'accept-encoding': 'identity' } },
            (res) => {
              status = res.statusCode ?? 0;
              res.on('data', (chunk: Buffer) => {
                bytes += chunk.length;
              });
              res.on('end', () => {
                ended = true;
                complete = res.complete;
                finish();
              });
              res.on('error', (streamError) => {
                error = streamError.message;
                complete = res.complete;
                finish();
              });
              res.on('close', () => {
                complete = res.complete;
                finish();
              });
            },
          );
          req.on('error', (requestError) => {
            error = requestError.message;
            finish();
          });
          req.setTimeout(5000, () => {
            error = 'timeout';
            req.destroy();
            finish();
          });
        });

      const intact = await request();
      expect(intact).toEqual({ status: 200, bytes: data.length, complete: true, ended: true, error: null });

      // Same length, different bytes, after VERIFIED was recorded. The server
      // cannot know from size alone, so the streaming SHA-256 check must stop
      // the response before the declared Content-Length becomes complete.
      const path = join(target.path, 'Network Streaming', 'network-stream.jpg');
      const writer = await open(path, 'r+');
      try {
        await writer.write(Buffer.alloc(data.length, 0x42), 0, data.length, 0);
      } finally {
        await writer.close();
      }
      const changed = await request();
      expect(changed.status).toBe(200);
      expect(changed.bytes).toBeLessThan(data.length);
      expect(changed.complete).toBe(false);
      expect(changed.ended).toBe(false);
      expect(await readFile(path)).toEqual(Buffer.alloc(data.length, 0x42));
    } finally {
      await env.dispose();
    }
  });

  it('evicts the least recently used derived files to keep the thumbnail cache bounded', async () => {
    const previousLimit = process.env.IMAGEBACK_THUMBNAIL_CACHE_MB;
    process.env.IMAGEBACK_THUMBNAIL_CACHE_MB = '1';
    let env: TestEnv | undefined;
    try {
      env = await TestEnv.create();
      await env.addTarget('Thumbnail Cache');
      const items: MediaInput[] = [];
      for (let index = 0; index < 9; index++) {
        const raw = randomBytes(512 * 512 * 3);
        const noisyJpeg = await sharp(raw, { raw: { width: 512, height: 512, channels: 3 } })
          .jpeg({ quality: 82 })
          .toBuffer();
        items.push({ originalName: `noise-${index}.jpg`, data: noisyJpeg });
      }
      await uploadReady(env, items, 'Noise');
      const album = expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items[0];
      const media = expectStatus(
        await env.client('GET', `/api/v1/library/albums/${album.albumId}/media?limit=100`),
        200,
      ).items;
      expect(media).toHaveLength(9);
      for (const item of media) {
        const thumbnail = await env.client(
          'GET',
          `/api/v1/library/media/${item.mediaId}/thumbnail`,
        );
        expect(thumbnail.statusCode).toBe(200);
        expect(thumbnail.rawPayload.length).toBeGreaterThan(100_000);
      }
      const cacheDir = join(env.dataDir, 'derived', 'thumbnails');
      const maximum = 1024 * 1024;
      await waitFor(
        async () => {
          const names = await readdir(cacheDir);
          let total = 0;
          for (const name of names) {
            if (!/\.(webp|jpg)$/.test(name)) continue;
            total += (await stat(join(cacheDir, name))).size;
          }
          return total <= maximum ? total : null;
        },
        { timeoutMs: 8000, label: 'thumbnail cache eviction' },
      );
      const remaining = (await readdir(cacheDir)).filter((name) => /\.(webp|jpg)$/.test(name));
      expect(remaining.length).toBeGreaterThan(0);
      expect(remaining.length).toBeLessThan(9);
      let total = 0;
      for (const name of remaining) total += (await stat(join(cacheDir, name))).size;
      expect(total).toBeLessThanOrEqual(maximum);
    } finally {
      if (env) await env.dispose();
      if (previousLimit === undefined) delete process.env.IMAGEBACK_THUMBNAIL_CACHE_MB;
      else process.env.IMAGEBACK_THUMBNAIL_CACHE_MB = previousLimit;
    }
  });

  it('returns retryable TARGET_UNAVAILABLE instead of a successful empty library when a target becomes unreadable', async () => {
    const env = await TestEnv.create();
    try {
      const target = await env.addTarget('Fault Target');
      const data = Buffer.from('real-bytes-before-target-fault-injection');
      await uploadReady(env, [{ originalName: 'fault.jpg', data }], 'Fault Album');
      const album = expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items[0];
      const mediaId = expectStatus(
        await env.client('GET', `/api/v1/library/albums/${album.albumId}/media`),
        200,
      ).items[0].mediaId as string;
      const contentUrl = `/api/v1/library/media/${mediaId}/content`;
      const moved = `${target.path}-temporarily-offline`;
      await rename(target.path, moved);
      await writeFile(target.path, Buffer.from('target root replaced by a regular file'));
      try {
        for (const url of [
          '/api/v1/library/albums',
          `/api/v1/library/albums/${album.albumId}/media`,
          contentUrl,
          `/api/v1/library/media/${mediaId}/thumbnail`,
        ]) {
          const failed = await env.client('GET', url);
          expect(failed.statusCode, url).toBe(503);
          expect(errorOf(failed), url).toMatchObject({
            code: 'TARGET_UNAVAILABLE',
            retryable: true,
          });
        }
      } finally {
        await unlink(target.path);
        await rename(moved, target.path);
      }
      // A vanished mount/root (ENOENT rather than a file in its place) is also
      // an infrastructure failure, not proof that the library is empty.
      const vanished = `${target.path}-vanished`;
      await rename(target.path, vanished);
      try {
        const missingRoot = await env.client('GET', '/api/v1/library/albums');
        expect(missingRoot.statusCode).toBe(503);
        expect(errorOf(missingRoot)).toMatchObject({
          code: 'TARGET_UNAVAILABLE',
          retryable: true,
        });
      } finally {
        await rename(vanished, target.path);
      }
      // The failure was transient and read-only: the original library returns
      // as soon as the target is restored, without a rescan or status mutation.
      expect(expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items).toHaveLength(1);
      const restored = await env.client('GET', contentUrl);
      expect(restored.statusCode).toBe(200);
      expect(restored.rawPayload).toEqual(data);
    } finally {
      await env.dispose();
    }
  });

  it('refuses an album directory replaced by a junction pointing outside every target', async () => {
    const env = await TestEnv.create();
    try {
      const target = await env.addTarget('Link Target');
      const data = Buffer.from('linked-media-must-come-only-from-target-formal-file');
      await uploadReady(env, [{ originalName: 'aliased.jpg', data }], 'Linked');
      const album = expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items[0];
      const mediaId = expectStatus(
        await env.client('GET', `/api/v1/library/albums/${album.albumId}/media`),
        200,
      ).items[0].mediaId as string;
      const realDirectory = join(target.path, 'Linked');
      const storedDirectory = join(target.path, 'Linked.real-store');
      const outside = join(env.initialDir, 'outside-album');
      await rename(realDirectory, storedDirectory);
      await mkdir(outside, { recursive: true });
      await writeFile(join(outside, 'aliased.jpg'), data);
      await symlink(outside, realDirectory, process.platform === 'win32' ? 'junction' : 'dir');
      try {
        expect(expectStatus(await env.client('GET', '/api/v1/library/albums'), 200)).toEqual({
          items: [],
          nextCursor: null,
        });
        const blocked = await env.client('GET', `/api/v1/library/media/${mediaId}/content`);
        expect(blocked.statusCode).toBe(404);
        expect(errorOf(blocked).code).toBe('LIBRARY_MEDIA_UNAVAILABLE');
      } finally {
        await rm(realDirectory, { recursive: false, force: true });
        await rename(storedDirectory, realDirectory);
      }
      expect(expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items).toHaveLength(1);
    } finally {
      await env.dispose();
    }
  });

  it('derives a real video thumbnail when a non-faststart MP4 index is at EOF', async () => {
    const env = await TestEnv.create();
    try {
      await env.addTarget('Archive');
      const clip = join(env.initialDir, 'moov-at-end.mp4');
      const generated = spawnSync(
        ffmpegInstaller.path,
        [
          '-hide_banner',
          '-loglevel',
          'error',
          '-y',
          '-f',
          'lavfi',
          '-i',
          'testsrc2=size=1280x720:rate=24:duration=8',
          '-c:v',
          'libx264',
          '-preset',
          'veryfast',
          '-crf',
          '8',
          '-pix_fmt',
          'yuv420p',
          '-an',
          clip,
        ],
        { encoding: 'utf8', windowsHide: true },
      );
      expect(generated.status, generated.stderr).toBe(0);
      const data = await readFile(clip);
      expect(data.length).toBeGreaterThan(3_500_000);
      const atoms = topLevelAtomOffsets(data);
      expect(atoms.ftyp).toBe(0);
      expect(atoms.mdat).toBeGreaterThanOrEqual(0);
      expect(atoms.moov).toBeGreaterThan(atoms.mdat ?? -1);

      await uploadReady(
        env,
        [{ originalName: 'moov-at-end.mp4', mediaKind: 'video', mimeType: 'video/mp4', data }],
        'EOF Index',
      );
      const album = expectStatus(await env.client('GET', '/api/v1/library/albums'), 200).items[0];
      const media = expectStatus(
        await env.client('GET', `/api/v1/library/albums/${album.albumId}/media`),
        200,
      ).items[0];
      const thumbnail = await env.client(
        'GET',
        `/api/v1/library/media/${media.mediaId}/thumbnail`,
      );
      expect(thumbnail.statusCode).toBe(200);
      expect(thumbnail.headers['content-type']).toBe('image/jpeg');
      expect(thumbnail.rawPayload.subarray(0, 2)).toEqual(Buffer.from([0xff, 0xd8]));
      expect(thumbnail.rawPayload.length).toBeGreaterThan(1000);
      // The private seekable snapshot is removed right after the frame; only
      // the small derived thumbnail remains in the cache.
      expect(await readdir(join(env.dataDir, 'derived', 'thumbnail-work'))).toEqual([]);
      const content = await env.client(
        'GET',
        `/api/v1/library/media/${media.mediaId}/content`,
      );
      expect(content.statusCode).toBe(200);
      expect(content.rawPayload).toEqual(data);
    } finally {
      await env.dispose();
    }
  });

  it('derives real thumbnails from HEVC HEIF photos regardless of misleading extension and MIME', async () => {
    const env = await TestEnv.create();
    try {
      await env.addTarget('Phone Archive');
      const heic = await readFile(join(FIXTURE_DIR, 'example-heic.heic'));
      // libheif's example is a real HEVC-compressed HEIF. It starts with the
      // generic mif1 major brand and another HEIC brand in its compatible list.
      expect(heic.subarray(4, 8).toString('ascii')).toBe('ftyp');
      expect(heic.subarray(8, 12).toString('ascii')).toBe('mif1');
      expect(heic.includes(Buffer.from('heic'))).toBe(true);
      await uploadReady(
        env,
        [
          { originalName: 'comment_camera_export.png', mimeType: 'image/png', data: heic },
          { originalName: 'IMG_real_camera.heic', mimeType: 'image/heic', data: heic },
        ],
        'comment',
      );
      const dbBefore = dbFingerprint(env);
      const treeBefore = await treeDigest(env.targetsRoot);
      const album = expectStatus(
        await env.client('GET', '/api/v1/library/albums?limit=50'),
        200,
      ).items[0];
      const media = expectStatus(
        await env.client('GET', `/api/v1/library/albums/${album.albumId}/media`),
        200,
      ).items as Array<{ mediaId: string; originalName: string; mimeType: string }>;
      expect(media.map((item) => [item.originalName, item.mimeType])).toEqual([
        ['IMG_real_camera.heic', 'image/heic'],
        ['comment_camera_export.png', 'image/png'],
      ]);
      for (const item of media) {
        const thumbnail = await env.client(
          'GET',
          `/api/v1/library/media/${item.mediaId}/thumbnail`,
        );
        expect(thumbnail.statusCode, item.originalName).toBe(200);
        expect(thumbnail.headers['content-type']).toBe('image/webp');
        expect(thumbnail.rawPayload.subarray(0, 4).toString('ascii')).toBe('RIFF');
        expect(thumbnail.rawPayload.subarray(8, 12).toString('ascii')).toBe('WEBP');
        const metadata = await sharp(thumbnail.rawPayload).metadata();
        expect(metadata.width).toBe(512);
        expect(metadata.height).toBe(342);
        expect(metadata.hasAlpha).toBe(false);
      }
      // The worker decodes the verified bytes, not the extension: both media
      // get a cache entry and no video/HEIC temporary snapshot is retained.
      expect(await readdir(join(env.dataDir, 'derived', 'thumbnails'))).toHaveLength(2);
      const workEntries = await readdir(join(env.dataDir, 'derived', 'thumbnail-work')).catch(
        (error: NodeJS.ErrnoException) => {
          if (error.code === 'ENOENT') return [] as string[];
          throw error;
        },
      );
      expect(workEntries).toEqual([]);
      expect(dbFingerprint(env)).toEqual(dbBefore);
      expect(await treeDigest(env.targetsRoot)).toEqual(treeBefore);
      // The original HEIF bytes remain available unchanged for direct view/save.
      for (const item of media) {
        const original = await env.client(
          'GET',
          `/api/v1/library/media/${item.mediaId}/content`,
        );
        expect(original.statusCode, item.originalName).toBe(200);
        expect(original.rawPayload).toEqual(heic);
      }
    } finally {
      await env.dispose();
    }
  });
});
