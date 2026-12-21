import { createHash } from 'node:crypto';
import type { Readable } from 'node:stream';
import { PassThrough, Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { Errors } from './errors.js';
import {
  sameFileIdentity,
  type LibraryFileIdentity,
  type LibraryOpenedFile,
} from './library-service.js';

export interface ByteRange {
  start: number;
  end: number;
}

export interface RangeDecision {
  partial: boolean;
  start: number;
  end: number;
}

function parseDecimal(value: string): bigint | null {
  if (!/^[0-9]+$/.test(value)) return null;
  try {
    return BigInt(value);
  } catch {
    return null;
  }
}

/**
 * Decide whether a GET/HEAD should return the whole verified file or one
 * single byte range. Invalid or unsatisfiable ranges throw the stable 416
 * error, which also carries `Content-Range: bytes *&#47;size` in its headers.
 * If-Range is checked before Range: a stale validator always gets a full 200.
 */
export function decideContentRange(
  rangeHeader: string | undefined,
  ifRangeHeader: string | undefined,
  etag: string,
  sizeBytes: number,
): RangeDecision {
  const full: RangeDecision = { partial: false, start: 0, end: sizeBytes - 1 };
  if (rangeHeader === undefined) return full;
  if (ifRangeHeader !== undefined && ifRangeHeader.trim() !== etag) return full;
  const text = rangeHeader.trim();
  // Range is an optional optimization; a server that does not recognize its
  // unit ignores the header and returns the complete representation.
  if (!/^bytes=/i.test(text)) return full;
  const spec = text.slice(text.indexOf('=') + 1).trim();
  if (spec.length === 0 || spec.includes(',')) throw Errors.rangeNotSatisfiable(sizeBytes);
  const bounds = /^([0-9]*)-([0-9]*)$/.exec(spec);
  if (!bounds || (bounds[1] === '' && bounds[2] === '')) {
    throw Errors.rangeNotSatisfiable(sizeBytes);
  }
  const size = BigInt(sizeBytes);
  if (sizeBytes <= 0) throw Errors.rangeNotSatisfiable(Math.max(0, sizeBytes));
  let start: bigint;
  let end: bigint;
  if (bounds[1] === '') {
    const suffix = parseDecimal(bounds[2]!);
    if (suffix === null || suffix <= 0n) throw Errors.rangeNotSatisfiable(sizeBytes);
    start = suffix >= size ? 0n : size - suffix;
    end = size - 1n;
  } else {
    const parsedStart = parseDecimal(bounds[1]!);
    if (parsedStart === null || parsedStart >= size) throw Errors.rangeNotSatisfiable(sizeBytes);
    start = parsedStart;
    if (bounds[2] === '') {
      end = size - 1n;
    } else {
      const parsedEnd = parseDecimal(bounds[2]!);
      if (parsedEnd === null || parsedEnd < start) throw Errors.rangeNotSatisfiable(sizeBytes);
      // RFC 9110 clamps a too-large last-byte-pos to the selected length.
      end = parsedEnd >= size ? size - 1n : parsedEnd;
    }
  }
  return { partial: true, start: Number(start), end: Number(end) };
}

/** RFC 5987 value plus a conservative ASCII fallback for Content-Disposition. */
export function contentDisposition(originalName: string): string {
  const fallback = originalName
    .replace(/[^\x20-\x7e]/g, '_')
    .replace(/["\\]/g, '_');
  const encoded = encodeURIComponent(originalName).replace(
    /[!'()*]/g,
    (char) => `%${char.charCodeAt(0).toString(16).toUpperCase()}`,
  );
  return `inline; filename="${fallback}"; filename*=UTF-8''${encoded}`;
}

export function contentEtag(sha256: string, sizeBytes: number): string {
  return `"${sha256}-${sizeBytes}"`;
}

function identityOf(info: {
  dev: bigint;
  ino: bigint;
  size: bigint;
  mtimeNs: bigint;
  ctimeNs: bigint;
}): LibraryFileIdentity {
  return {
    dev: info.dev,
    ino: info.ino,
    size: info.size,
    mtimeNs: info.mtimeNs,
    ctimeNs: info.ctimeNs,
  };
}

export interface LibraryContentStream {
  body: Readable;
  /** Resolves false if the source changed, was truncated, or the client aborted. */
  completed: Promise<boolean>;
}

/**
 * Streams from the already-open verified file handle with backpressure. The
 * final chunk is held by the transform's flush until byte count and identity
 * checks pass. A full-file response additionally hashes exactly the bytes it
 * sends and refuses to finish if their SHA-256 differs from the verified record.
 */
export function createContentStream(
  file: LibraryOpenedFile,
  start: number,
  end: number,
  expectedSha256: string,
): LibraryContentStream {
  const expectedLength = end - start + 1;
  const fullResponse = start === 0 && BigInt(end) === file.identity.size - 1n;
  const hash = createHash('sha256');
  let received = 0;
  let heldChunk: Buffer | null = null;
  const raw = file.handle.createReadStream({
    start,
    end,
    autoClose: false,
    highWaterMark: 64 * 1024,
  });
  const output = new PassThrough({ highWaterMark: 64 * 1024 });
  const verifier = new Transform({
    transform(chunk: Buffer, _encoding, callback) {
      received += chunk.length;
      if (fullResponse) hash.update(chunk);
      // Hold the newest chunk back until flush has checked byte count, file
      // identity and (for a full file) SHA-256. If verification fails, at
      // least one byte is never written, so a Content-Length response cannot
      // look complete to the HTTP client before the connection is aborted.
      if (heldChunk === null) {
        heldChunk = chunk;
        callback();
        return;
      }
      const previous = heldChunk;
      heldChunk = chunk;
      callback(null, previous);
    },
    flush(callback) {
      void (async () => {
        if (received !== expectedLength) throw new Error('source stream ended early');
        const after = await file.handle.stat({ bigint: true });
        if (!sameFileIdentity(file.identity, identityOf(after))) {
          throw new Error('source file changed while streaming');
        }
        if (fullResponse) {
          if (hash.copy().digest('hex') !== expectedSha256) {
            throw new Error('source bytes no longer match verified SHA-256');
          }
        }
      })().then(
        () => {
          const last = heldChunk;
          heldChunk = null;
          callback(null, last ?? undefined);
        },
        (error: unknown) => {
          heldChunk = null;
          callback(error instanceof Error ? error : new Error('source changed'));
        },
      );
    },
  });
  const completed = pipeline(raw, verifier, output)
    .then(
      () => true,
      () => false,
    )
    .finally(async () => {
      await file.handle.close().catch(() => undefined);
    });
  void completed;
  return { body: output, completed };
}
