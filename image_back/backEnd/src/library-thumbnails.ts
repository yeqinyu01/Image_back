import { randomUUID } from 'node:crypto';
import { spawn, type ChildProcessWithoutNullStreams } from 'node:child_process';
import { existsSync } from 'node:fs';
import { mkdir, open, readdir, readFile, rename, rm, stat, utimes, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { Worker } from 'node:worker_threads';
import sharp from 'sharp';
import ffmpegInstaller from '@ffmpeg-installer/ffmpeg';
import type { Diagnostic } from './diagnostics.js';
import { Errors } from './errors.js';
import {
  sameFileIdentity,
  type LibraryOpenedSource,
  type LibraryService,
} from './library-service.js';
import { sha256Hex } from './security.js';
import type { MediaKind } from './types.js';

const THUMBNAIL_VERSION = 'v1';
const THUMBNAIL_MAX_EDGE = 512;
const MAX_THUMBNAIL_BYTES = 4 * 1024 * 1024;
const MAX_INPUT_PIXELS = 80_000_000;
// HEIC decoding materializes full RGBA pixels in a worker. Keep that path
// below 50 megapixels (e.g. 48 MP phone sensors fit) to bound transient RAM.
const MAX_HEIC_PIXELS = 50_000_000;
const MAX_HEIC_INPUT_BYTES = 64 * 1024 * 1024;
const HEIC_BRANDS = new Set(['heic', 'heix', 'hevc', 'hevx', 'heim', 'heis', 'hevm', 'hevs']);
const NEGATIVE_TTL_MS = 30_000;
const MAX_NEGATIVE_ENTRIES = 256;
const DEFAULT_CACHE_BYTES = 256 * 1024 * 1024;
const DEFAULT_CONCURRENCY = 2;
const DEFAULT_TIMEOUT_MS = 15_000;
const MAX_QUEUED = 64;

export interface LibraryThumbnailResult {
  body: Buffer;
  contentType: 'image/webp' | 'image/jpeg';
  etag: string;
}

interface RenderedThumbnail {
  body: Buffer;
  /** Releases the image read stream or deletes the private video work snapshot. */
  disposeInput: () => void | Promise<void>;
}

interface HeicDecodeOutput {
  width: number;
  height: number;
  data: Uint8ClampedArray;
}

function codedThumbnailError(code: string, message: string): NodeJS.ErrnoException {
  const error: NodeJS.ErrnoException = new Error(message);
  error.code = code;
  return error;
}

/** Actual HEIF brands in an ISO-BMFF ftyp box; file extensions are not trusted. */
function isHeicHeader(header: Buffer): boolean {
  if (header.length < 16 || header.toString('ascii', 4, 8) !== 'ftyp') return false;
  const declaredSize = header.readUInt32BE(0);
  if (declaredSize < 16) return false;
  const boxEnd = Math.min(header.length, declaredSize);
  for (let offset = 8; offset + 4 <= boxEnd; offset += 4) {
    // Bytes 12..15 are the minor version, not a brand identifier.
    if (offset !== 12 && HEIC_BRANDS.has(header.toString('ascii', offset, offset + 4))) return true;
  }
  return false;
}

function envInteger(name: string, fallback: number, min: number, max: number): number {
  const raw = process.env[name];
  if (raw === undefined || raw === '') return fallback;
  if (!/^[0-9]+$/.test(raw)) return fallback;
  const value = Number(raw);
  if (!Number.isSafeInteger(value) || value < min || value > max) return fallback;
  return value;
}

/** Small bounded semaphore: active work plus a limited number of waiters. */
class BoundedSemaphore {
  private active = 0;
  private readonly waiters: Array<(release: () => void) => void> = [];

  constructor(
    private readonly maxActive: number,
    private readonly maxQueued: number,
  ) {}

  acquire(timeoutMs?: number): Promise<(() => void) | null> {
    if (this.active < this.maxActive) {
      this.active++;
      return Promise.resolve(this.grant());
    }
    if (this.waiters.length >= this.maxQueued) return Promise.resolve(null);
    return new Promise((resolve) => {
      let settled = false;
      let timer: NodeJS.Timeout | undefined;
      const waiter = (release: () => void): void => {
        if (settled) return;
        settled = true;
        if (timer) clearTimeout(timer);
        resolve(release);
      };
      this.waiters.push(waiter);
      if (timeoutMs !== undefined) {
        timer = setTimeout(() => {
          if (settled) return;
          settled = true;
          const index = this.waiters.indexOf(waiter);
          if (index >= 0) this.waiters.splice(index, 1);
          resolve(null);
        }, timeoutMs);
        timer.unref?.();
      }
    });
  }

  private grant(): () => void {
    let released = false;
    return () => {
      if (released) return;
      released = true;
      const next = this.waiters.shift();
      if (next) next(this.grant());
      else this.active--;
    };
  }
}

function formatFor(kind: MediaKind): { extension: 'webp' | 'jpg'; contentType: 'image/webp' | 'image/jpeg' } {
  return kind === 'image'
    ? { extension: 'webp', contentType: 'image/webp' }
    : { extension: 'jpg', contentType: 'image/jpeg' };
}

function cacheKey(mediaId: string, sha256: string, sizeBytes: number, kind: MediaKind): string {
  return sha256Hex(
    `imageback:thumbnail:${THUMBNAIL_VERSION}\u0000${mediaId}\u0000${sha256}\u0000${sizeBytes}\u0000${kind}\u0000${THUMBNAIL_MAX_EDGE}`,
  );
}

function etagFor(key: string): string {
  return `"tb-${sha256Hex(`thumb-etag:${key}`).slice(0, 32)}"`;
}

/**
 * Per-process thumbnail worker. Files are content-addressed derived data in
 * `<dataDir>/derived/thumbnails`, never in a backup target and never referenced
 * by the database. Deleting the whole directory is safe; entries regenerate.
 */
export class LibraryThumbnailer {
  readonly cacheDir: string;
  private readonly workDir: string;
  private readonly maxCacheBytes: number;
  private readonly timeoutMs: number;
  private readonly semaphore: BoundedSemaphore;
  private readonly hitSemaphore: BoundedSemaphore;
  private readonly inflight = new Map<string, Promise<Buffer>>();
  private readonly negative = new Map<string, number>();
  private cacheBytes: number | null = null;
  private measuring: Promise<void> | null = null;
  private cacheTasks: Promise<void> = Promise.resolve();

  constructor(
    private readonly library: LibraryService,
    dataDir: string,
    private readonly diag: Diagnostic,
  ) {
    this.cacheDir = join(dataDir, 'derived', 'thumbnails');
    this.workDir = join(dataDir, 'derived', 'thumbnail-work');
    this.maxCacheBytes = envInteger(
      'IMAGEBACK_THUMBNAIL_CACHE_MB',
      DEFAULT_CACHE_BYTES / (1024 * 1024),
      1,
      16_384,
    ) * 1024 * 1024;
    this.timeoutMs = envInteger('IMAGEBACK_THUMBNAIL_TIMEOUT_MS', DEFAULT_TIMEOUT_MS, 1000, 120_000);
    this.semaphore = new BoundedSemaphore(
      envInteger('IMAGEBACK_THUMBNAIL_CONCURRENCY', DEFAULT_CONCURRENCY, 1, 8),
      MAX_QUEUED,
    );
    this.hitSemaphore = new BoundedSemaphore(
      envInteger('IMAGEBACK_THUMBNAIL_READ_CONCURRENCY', 8, 1, 32),
      MAX_QUEUED,
    );
  }

  async getThumbnail(mediaId: string): Promise<LibraryThumbnailResult> {
    const source = await this.library.openVerifiedSource(mediaId);
    try {
      const kind = source.media.media_kind;
      const key = cacheKey(source.media.id, source.media.sha256, source.media.size_bytes, kind);
      const format = formatFor(kind);
      const etag = etagFor(key);
      const expiredAt = this.negative.get(key);
      if (expiredAt !== undefined) {
        if (expiredAt > Date.now()) throw Errors.thumbnailUnavailable();
        this.negative.delete(key);
      }
      const path = this.pathFor(key, format.extension);
      const releaseRead = await this.hitSemaphore.acquire(this.timeoutMs);
      if (!releaseRead) {
        throw Errors.thumbnailUnavailable('缩略图读取正忙，请稍后重试或直接查看原文件');
      }
      let cached: Buffer | null;
      try {
        cached = await this.readCache(path);
      } finally {
        releaseRead();
      }
      if (cached) {
        this.touch(path);
        return { body: cached, contentType: format.contentType, etag };
      }
      const body = await this.generateShared(key, source);
      return { body, contentType: format.contentType, etag };
    } finally {
      await source.file.handle.close().catch(() => undefined);
    }
  }

  private pathFor(key: string, extension: 'webp' | 'jpg'): string {
    return join(this.cacheDir, `${key}.${extension}`);
  }

  private async readCache(path: string): Promise<Buffer | null> {
    try {
      const body = await readFile(path);
      return body.length > 0 ? body : null;
    } catch {
      return null;
    }
  }

  private touch(path: string): void {
    const now = new Date();
    void utimes(path, now, now).catch(() => undefined);
  }

  private generateShared(key: string, source: LibraryOpenedSource): Promise<Buffer> {
    const existing = this.inflight.get(key);
    if (existing) return existing;
    const pending = this.generate(key, source).finally(() => {
      this.inflight.delete(key);
    });
    this.inflight.set(key, pending);
    return pending;
  }

  private async generate(key: string, source: LibraryOpenedSource): Promise<Buffer> {
    const release = await this.semaphore.acquire(this.timeoutMs);
    if (!release) throw Errors.thumbnailUnavailable('缩略图生成正忙，请稍后重试或直接查看原文件');
    try {
      const format = formatFor(source.media.media_kind);
      const path = this.pathFor(key, format.extension);
      // Another queued request may have generated this entry while we waited.
      const already = await this.readCache(path);
      if (already) return already;
      await this.ensureCacheMeasured();
      let body: Buffer;
      let rendered: RenderedThumbnail | undefined;
      try {
        rendered = source.media.media_kind === 'image'
          ? await this.renderImage(source)
          : await this.renderVideo(source);
        body = rendered.body;
        if (body.length === 0 || body.length > MAX_THUMBNAIL_BYTES) {
          throw new Error('thumbnail output is empty or too large');
        }
        const after = await source.file.handle.stat({ bigint: true });
        if (
          !sameFileIdentity(source.file.identity, {
            dev: after.dev,
            ino: after.ino,
            size: after.size,
            mtimeNs: after.mtimeNs,
            ctimeNs: after.ctimeNs,
          })
        ) {
          throw new Error('verified source changed while deriving thumbnail');
        }
        await this.store(key, format.extension, path, body);
      } catch (error) {
        this.noteNegative(key);
        this.library.noteThumbnailFailure(source.media.id, error);
        throw Errors.thumbnailUnavailable();
      } finally {
        // Only after the post-read fstat check: images destroy their
        // FileHandle-backed stream; videos delete the private work snapshot.
        await rendered?.disposeInput();
      }
      return body;
    } finally {
      release();
    }
  }

  private noteNegative(key: string): void {
    this.negative.delete(key);
    this.negative.set(key, Date.now() + NEGATIVE_TTL_MS);
    while (this.negative.size > MAX_NEGATIVE_ENTRIES) {
      const first = this.negative.keys().next();
      if (first.done) break;
      this.negative.delete(first.value);
    }
  }

  private async renderImage(source: LibraryOpenedSource): Promise<RenderedThumbnail> {
    // libvips' prebuilt Windows build recognizes the HEIF container but does
    // not include an HEVC decoder. Phone HEICs (and some uploads named .png
    // whose actual bytes are HEIC) therefore need the separate libheif/WASM
    // path below. Decide from the verified file's bytes, never its extension
    // or client-supplied MIME type.
    const header = Buffer.allocUnsafe(64);
    const { bytesRead } = await source.file.handle.read(header, 0, header.length, 0);
    if (isHeicHeader(header.subarray(0, bytesRead))) return this.renderHeic(source);
    return this.renderSharpImage(source);
  }

  private async renderSharpImage(source: LibraryOpenedSource): Promise<RenderedThumbnail> {
    // Decode from a stream on the already-open, verified handle. Do not let
    // libvips reopen the user-visible path: that could point elsewhere after
    // the eligibility check. Sharp's stream form is an input-less pipeline fed
    // by a readable stream (not a stream passed to the constructor).
    const input = source.file.handle.createReadStream({
      start: 0,
      end: Number(source.file.identity.size - 1n),
      autoClose: false,
      highWaterMark: 64 * 1024,
    });
    const onInputError = (error: Error): void => {
      transformer.destroy(error);
    };
    const transformer = sharp({
      failOn: 'error',
      limitInputPixels: MAX_INPUT_PIXELS,
      animated: false,
      pages: 1,
      sequentialRead: true,
    })
      .rotate()
      .resize({
        width: THUMBNAIL_MAX_EDGE,
        height: THUMBNAIL_MAX_EDGE,
        fit: 'inside',
        withoutEnlargement: true,
      })
      .webp({ quality: 76, effort: 4 })
      .timeout({ seconds: Math.ceil(this.timeoutMs / 1000) });
    const output = transformer.toBuffer();
    input.on('error', onInputError);
    input.pipe(transformer);
    try {
      const body = await output;
      input.off('error', onInputError);
      return {
        body,
        disposeInput: () => {
          input.destroy();
        },
      };
    } catch (error) {
      input.off('error', onInputError);
      input.destroy();
      throw error;
    }
  }

  /**
   * Decode an HEVC-compressed HEIF on a worker, then resize the RGBA pixels
   * through Sharp. The copy comes from the already-verified file handle; no
   * decoder receives a user-visible path. The parent identity re-check in
   * generate() still covers the source while the worker is running.
   */
  private async renderHeic(source: LibraryOpenedSource): Promise<RenderedThumbnail> {
    const size = Number(source.file.identity.size);
    if (!Number.isSafeInteger(size) || size <= 0 || size > MAX_HEIC_INPUT_BYTES) {
      throw codedThumbnailError('HEIC_SIZE_LIMIT', 'HEIC source is empty or exceeds the thumbnail input limit');
    }
    const input = Buffer.allocUnsafe(size);
    let position = 0;
    while (position < size) {
      const { bytesRead } = await source.file.handle.read(input, position, size - position, position);
      if (bytesRead <= 0) {
        throw codedThumbnailError('HEIC_SOURCE_CHANGED', 'verified source ended while preparing HEIC decode');
      }
      position += bytesRead;
    }
    let metadata;
    try {
      metadata = await sharp(input, {
        failOn: 'error',
        limitInputPixels: MAX_INPUT_PIXELS,
      }).metadata();
    } catch {
      throw codedThumbnailError('HEIC_METADATA_FAILED', 'could not read HEIC image metadata');
    }
    if (
      metadata.compression !== 'hevc' ||
      !metadata.width ||
      !metadata.height ||
      metadata.width * metadata.height > MAX_HEIC_PIXELS
    ) {
      throw codedThumbnailError('HEIC_FORMAT_UNSUPPORTED', 'HEIC metadata is unsupported or too large');
    }
    const decoded = await this.decodeHeicInWorker(input);
    if (
      decoded.width <= 0 ||
      decoded.height <= 0 ||
      decoded.width * decoded.height > MAX_HEIC_PIXELS ||
      decoded.data.byteLength !== decoded.width * decoded.height * 4
    ) {
      throw codedThumbnailError('HEIC_PIXEL_LIMIT', 'HEIC decoded pixels are malformed or too large');
    }
    const raw = Buffer.from(decoded.data.buffer, decoded.data.byteOffset, decoded.data.byteLength);
    let body: Buffer;
    try {
      body = await sharp(raw, {
        raw: { width: decoded.width, height: decoded.height, channels: 4 },
        limitInputPixels: MAX_INPUT_PIXELS,
      })
        .resize({
          width: THUMBNAIL_MAX_EDGE,
          height: THUMBNAIL_MAX_EDGE,
          fit: 'inside',
          withoutEnlargement: true,
        })
        .webp({ quality: 76, effort: 4 })
        .timeout({ seconds: Math.ceil(this.timeoutMs / 1000) })
        .toBuffer();
    } catch {
      throw codedThumbnailError('HEIC_RESIZE_FAILED', 'could not resize decoded HEIC pixels');
    }
    return { body, disposeInput: () => undefined };
  }

  private async decodeHeicInWorker(input: Buffer): Promise<HeicDecodeOutput> {
    // Build output is JavaScript, while Vitest/tsx execute the source .ts
    // directly. Node 24 can run this small erasable-TypeScript worker entry.
    const workerUrl = new URL(
      import.meta.url.endsWith('.ts') ? './heic-worker.ts' : './heic-worker.js',
      import.meta.url,
    );
    return await new Promise<HeicDecodeOutput>((resolve, reject) => {
      let settled = false;
      let worker: Worker | undefined;
      let timer: NodeJS.Timeout | undefined;
      const finish = (error?: Error, decoded?: HeicDecodeOutput): void => {
        if (settled) return;
        settled = true;
        if (timer) clearTimeout(timer);
        if (worker) void worker.terminate().catch(() => undefined);
        if (error) reject(error);
        else resolve(decoded!);
      };
      try {
        // Transfer a dedicated allocation; small pooled Buffers are copied
        // instead so unrelated Buffer pool memory is never detached.
        const dedicated = input.byteOffset === 0 && input.byteLength === input.buffer.byteLength;
        worker = new Worker(workerUrl, {
          workerData: { imageBackHeicWorker: true, buffer: input },
          transferList: dedicated ? [input.buffer as ArrayBuffer] : [],
        });
      } catch {
        finish(codedThumbnailError('HEIC_WORKER_START_FAILED', 'could not start HEIC thumbnail worker'));
        return;
      }
      timer = setTimeout(() => {
        finish(codedThumbnailError('HEIC_TIMEOUT', 'HEIC thumbnail timed out'));
      }, this.timeoutMs);
      timer.unref?.();
      worker.once('message', (message: unknown) => {
        if (!message || typeof message !== 'object' || !('ok' in message)) {
          finish(codedThumbnailError('HEIC_WORKER_INVALID', 'HEIC worker returned an invalid response'));
          return;
        }
        const response = message as {
          ok: unknown;
          width?: unknown;
          height?: unknown;
          data?: unknown;
        };
        if (
          response.ok === true &&
          typeof response.width === 'number' &&
          typeof response.height === 'number' &&
          response.data instanceof Uint8ClampedArray
        ) {
          finish(undefined, {
            width: response.width,
            height: response.height,
            data: response.data,
          });
        } else {
          finish(codedThumbnailError('HEIC_DECODE_FAILED', 'could not decode HEVC HEIF image'));
        }
      });
      worker.once('error', () => {
        finish(codedThumbnailError('HEIC_WORKER_FAILED', 'HEIC thumbnail worker failed'));
      });
      worker.once('exit', () => {
        if (!settled) {
          finish(codedThumbnailError('HEIC_WORKER_EXITED', 'HEIC thumbnail worker exited without a result'));
        }
      });
    });
  }

  private ffmpegPath(): string | null {
    const configured = process.env.IMAGEBACK_FFMPEG_PATH;
    if (configured) return configured;
    return ffmpegInstaller.path;
  }

  private async renderVideo(source: LibraryOpenedSource): Promise<RenderedThumbnail> {
    const executable = this.ffmpegPath();
    if (!executable || !existsSync(executable)) {
      throw new Error('ffmpeg is not available');
    }
    // FFmpeg needs a seekable input for common phone videos whose MP4/MOV
    // index (moov) is at EOF. Copy the already-opened, verified handle to a
    // private, randomly named work snapshot and feed FFmpeg only that path.
    // The snapshot is not a cache and is removed immediately after the frame
    // is produced (or on failure); no user path is ever reopened by FFmpeg.
    const snapshot = await this.writeSeekableSnapshot(source);
    const args = [
      '-hide_banner',
      '-loglevel',
      'error',
      '-threads',
      '1',
      '-protocol_whitelist',
      'file',
      '-i',
      snapshot,
      '-an',
      '-frames:v',
      '1',
      '-vf',
      `scale=${THUMBNAIL_MAX_EDGE}:${THUMBNAIL_MAX_EDGE}:force_original_aspect_ratio=decrease`,
      '-c:v',
      'mjpeg',
      '-q:v',
      '4',
      '-f',
      'image2pipe',
      'pipe:1',
    ];
    const env: NodeJS.ProcessEnv = {};
    for (const key of ['SystemRoot', 'WINDIR', 'PATH', 'TEMP', 'TMP']) {
      const value = process.env[key];
      if (value !== undefined) env[key] = value;
    }
    let child: ChildProcessWithoutNullStreams | undefined;
    try {
      const body = await new Promise<Buffer>((resolve, reject) => {
        const spawned = spawn(executable, args, {
          windowsHide: true,
          stdio: ['pipe', 'pipe', 'pipe'],
          env,
        }) as ChildProcessWithoutNullStreams;
        child = spawned;
        spawned.stdin.end();
        const chunks: Buffer[] = [];
        let outputBytes = 0;
        let stderrBytes = 0;
        let settled = false;
        const finish = (error: Error | null, body?: Buffer): void => {
          if (settled) return;
          settled = true;
          clearTimeout(timer);
          if (error) reject(error);
          else resolve(body!);
        };
        const fail = (error: Error): void => {
          finish(error);
          if (spawned.exitCode === null) spawned.kill();
        };
        const timer = setTimeout(() => {
          fail(new Error('ffmpeg thumbnail timed out'));
        }, this.timeoutMs);
        timer.unref?.();
        spawned.on('error', (error) => finish(error));
        spawned.stdout.on('data', (chunk: Buffer) => {
          outputBytes += chunk.length;
          if (outputBytes > MAX_THUMBNAIL_BYTES) {
            fail(new Error('ffmpeg thumbnail output exceeded limit'));
            return;
          }
          chunks.push(chunk);
        });
        spawned.stderr.on('data', (chunk: Buffer) => {
          // Never log decoder stderr: it may include media text or host paths.
          stderrBytes += chunk.length;
          if (stderrBytes > 64 * 1024) fail(new Error('ffmpeg wrote too much diagnostic output'));
        });
        spawned.on('close', (code) => {
          if (code === 0 && outputBytes > 0) finish(null, Buffer.concat(chunks));
          else finish(new Error('ffmpeg did not produce a video frame'));
        });
      });
      return {
        body,
        disposeInput: async () => {
          await rm(snapshot, { force: true }).catch(() => undefined);
        },
      };
    } catch (error) {
      await rm(snapshot, { force: true }).catch(() => undefined);
      throw error;
    }
  }

  private async writeSeekableSnapshot(source: LibraryOpenedSource): Promise<string> {
    await this.cleanupStaleWork();
    await mkdir(this.workDir, { recursive: true, mode: 0o700 });
    const path = join(this.workDir, `.${randomUUID()}.source`);
    const destination = await open(path, 'wx', 0o600);
    try {
      const size = Number(source.file.identity.size);
      const buffer = Buffer.allocUnsafe(1024 * 1024);
      let position = 0;
      while (position < size) {
        const wanted = Math.min(buffer.length, size - position);
        const read = await source.file.handle.read(buffer, 0, wanted, position);
        if (read.bytesRead !== wanted) {
          throw new Error('verified source ended while preparing a seekable video snapshot');
        }
        let written = 0;
        while (written < read.bytesRead) {
          const result = await destination.write(
            buffer,
            written,
            read.bytesRead - written,
            position + written,
          );
          if (result.bytesWritten <= 0) {
            throw new Error('could not finish the temporary video snapshot');
          }
          written += result.bytesWritten;
        }
        position += read.bytesRead;
      }
      await destination.close();
      return path;
    } catch (error) {
      await destination.close().catch(() => undefined);
      await rm(path, { force: true }).catch(() => undefined);
      throw error;
    }
  }

  /** Removes abandoned video snapshots after a crash; active snapshots are young. */
  async cleanupStaleWork(now = Date.now()): Promise<void> {
    const staleBefore = now - Math.max(this.timeoutMs * 2, 60_000);
    let entries;
    try {
      entries = await readdir(this.workDir, { withFileTypes: true });
    } catch {
      return;
    }
    for (const entry of entries) {
      if (!entry.isFile() || !entry.name.startsWith('.')) continue;
      const path = join(this.workDir, entry.name);
      try {
        const info = await stat(path);
        if (info.mtimeMs < staleBefore) await rm(path, { force: true });
      } catch {
        // A concurrent cleanup/removal already handled it.
      }
    }
  }

  private async store(
    key: string,
    extension: 'webp' | 'jpg',
    path: string,
    body: Buffer,
  ): Promise<void> {
    await mkdir(this.cacheDir, { recursive: true, mode: 0o700 });
    const temporary = join(this.cacheDir, `.${key}.${randomUUID()}.tmp`);
    try {
      await writeFile(temporary, body, { flag: 'wx', mode: 0o600 });
      try {
        await rename(temporary, path);
      } catch (error) {
        // Windows refuses rename over an existing destination. Another
        // generator may have won; identical derived bytes are acceptable.
        await rm(temporary, { force: true }).catch(() => undefined);
        const existing = await this.readCache(path);
        if (!existing) throw error;
        return;
      }
    } catch (error) {
      await rm(temporary, { force: true }).catch(() => undefined);
      throw error;
    }
    this.scheduleCacheTask(async () => {
      try {
        await this.ensureCacheMeasured();
        this.cacheBytes = (this.cacheBytes ?? 0) + body.length;
        if (this.cacheBytes !== null && this.cacheBytes > this.maxCacheBytes) {
          await this.evict();
        }
      } catch {
        // Cache accounting is best effort; a successful thumbnail was already
        // published and must not become a request failure.
      }
    });
  }

  private async ensureCacheMeasured(): Promise<void> {
    if (this.cacheBytes !== null) return;
    if (!this.measuring) {
      this.measuring = this.measureCache().finally(() => {
        this.measuring = null;
      });
    }
    await this.measuring;
  }

  private async measureCache(): Promise<void> {
    let total = 0;
    try {
      const entries = await readdir(this.cacheDir, { withFileTypes: true });
      for (const entry of entries) {
        if (!entry.isFile() || !/\.(webp|jpg)$/.test(entry.name)) continue;
        try {
          total += (await stat(join(this.cacheDir, entry.name))).size;
        } catch {
          // Eviction or an external deletion may race with measurement.
        }
      }
    } catch {
      total = 0;
    }
    this.cacheBytes = total;
  }

  private async evict(): Promise<void> {
    const entries = await readdir(this.cacheDir, { withFileTypes: true });
    const files: Array<{ path: string; size: number; mtimeMs: number }> = [];
    for (const entry of entries) {
      if (!entry.isFile() || !/\.(webp|jpg)$/.test(entry.name)) continue;
      const path = join(this.cacheDir, entry.name);
      try {
        const info = await stat(path);
        files.push({ path, size: info.size, mtimeMs: info.mtimeMs });
      } catch {
        // already removed
      }
    }
    files.sort((a, b) => a.mtimeMs - b.mtimeMs || (a.path < b.path ? -1 : 1));
    let remaining = files.reduce((sum, file) => sum + file.size, 0);
    const target = Math.floor(this.maxCacheBytes * 0.9);
    for (const file of files) {
      if (remaining <= target) break;
      try {
        await rm(file.path, { force: true });
        remaining -= file.size;
      } catch {
        // A cache file being read on another platform may fail to unlink;
        // leave it for a later eviction cycle.
      }
    }
    this.cacheBytes = remaining;
  }

  private scheduleCacheTask(task: () => Promise<void>): void {
    const next = this.cacheTasks.then(task, task);
    this.cacheTasks = next.catch(() => undefined);
  }
}
