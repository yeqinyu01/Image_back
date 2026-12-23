import type { BigIntStats } from 'node:fs';
import { lstat, open, readdir, realpath, stat } from 'node:fs/promises';
import type { FileHandle } from 'node:fs/promises';
import { resolve } from 'node:path';
import type { DatabaseSync } from 'node:sqlite';
import { albumIdentityKey } from './album-name.js';
import type { Diagnostic } from './diagnostics.js';
import { Errors } from './errors.js';
import { sha256Hex } from './security.js';
import { sqlAll, sqlGet } from './sql.js';
import { comparablePath, isPathInside } from './target-fs.js';
import type {
  LibraryAlbumDto,
  LibraryAlbumMediaPageDto,
  LibraryAlbumPageDto,
  LibraryMediaDto,
  MediaKind,
} from './types.js';

const ALBUM_ID_PREFIX = 'alb_';
const CURSOR_VERSION = 1;
const CURSOR_MAX_LENGTH = 2048;
const SCAN_CONCURRENCY = 16;
const SAFE_ID = /^[A-Za-z0-9_-]{1,100}$/;
const BASE64URL = /^[A-Za-z0-9_-]+$/;

interface AlbumIdentityRow {
  album_key: string;
  display_name: string;
}

interface LibraryMediaRow {
  id: string;
  album_name: string;
  original_name: string;
  media_kind: MediaKind;
  mime_type: string;
  size_bytes: number;
  sha256: string;
  created_at: number;
  updated_at: number;
  album_key: string;
  album_display_name: string;
}

interface LibraryCandidateRow {
  media_id: string;
  target_id: string;
  verified_at: number;
  canonical_path: string;
  enabled: number;
}

interface MediaRecord {
  row: LibraryMediaRow;
  dateAdded: number;
  /** Only the strict single-file reader populates candidates; catalogue rows leave this empty. */
  candidates: LibraryCandidateRow[];
}

interface AlbumCursor {
  v: 1;
  kind: 'albums';
  key: string;
  id: string;
}

interface MediaCursor {
  v: 1;
  kind: 'media';
  albumId: string;
  dateAdded: number;
  id: string;
}

/** Identity carried by an opened regular file; also used to detect in-place changes while streaming. */
export interface LibraryFileIdentity {
  dev: bigint;
  ino: bigint;
  size: bigint;
  mtimeNs: bigint;
  ctimeNs: bigint;
}

export interface LibraryOpenedFile {
  handle: FileHandle;
  path: string;
  targetId: string;
  identity: LibraryFileIdentity;
}

export interface LibraryOpenedSource {
  media: LibraryMediaRow;
  file: LibraryOpenedFile;
}

interface TargetView {
  root: string;
  entryNames: string[];
}

function errnoOf(error: unknown): string | undefined {
  if (typeof error === 'object' && error !== null && 'code' in error) {
    const code = (error as { code?: unknown }).code;
    if (typeof code === 'string') return code;
  }
  return undefined;
}

/**
 * Missing or non-regular candidates are ordinary eligibility failures. Other
 * filesystem errors (permissions, I/O, descriptor exhaustion, stale mounts)
 * must not silently turn a populated library into an authoritative empty one.
 */
function isEligibilityFsError(error: unknown): boolean {
  const code = errnoOf(error);
  return (
    code === 'ENOENT' ||
    code === 'ENOTDIR' ||
    code === 'ELOOP' ||
    code === 'ENAMETOOLONG'
  );
}

function identityOf(info: BigIntStats): LibraryFileIdentity {
  return {
    dev: info.dev,
    ino: info.ino,
    size: info.size,
    mtimeNs: info.mtimeNs,
    ctimeNs: info.ctimeNs,
  };
}

export function sameFileIdentity(a: LibraryFileIdentity, b: LibraryFileIdentity): boolean {
  return (
    a.dev === b.dev &&
    a.ino === b.ino &&
    a.size === b.size &&
    a.mtimeNs === b.mtimeNs &&
    a.ctimeNs === b.ctimeNs
  );
}

function compareText(a: string, b: string): number {
  return a < b ? -1 : a > b ? 1 : 0;
}

async function mapWithConcurrency<T, R>(
  items: readonly T[],
  concurrency: number,
  run: (item: T, index: number) => Promise<R>,
): Promise<R[]> {
  const result = new Array<R>(items.length);
  let next = 0;
  const workers = Array.from(
    { length: Math.min(Math.max(1, concurrency), items.length) },
    async () => {
      for (;;) {
        const index = next++;
        if (index >= items.length) return;
        result[index] = await run(items[index]!, index);
      }
    },
  );
  await Promise.all(workers);
  return result;
}

/** Stable, URL-safe opaque identity for the canonical album key. */
export function libraryAlbumId(albumKey: string): string {
  return `${ALBUM_ID_PREFIX}${sha256Hex(`imageback:library:album:v1\u0000${albumKey}`).slice(0, 32)}`;
}

function invalidCursor(): never {
  throw Errors.invalid('cursor 格式不正确');
}

function decodeCursor(cursor: unknown): Record<string, unknown> {
  if (
    typeof cursor !== 'string' ||
    cursor.length === 0 ||
    cursor.length > CURSOR_MAX_LENGTH ||
    !BASE64URL.test(cursor)
  ) {
    invalidCursor();
  }
  try {
    const text = Buffer.from(cursor, 'base64url').toString('utf8');
    if (Buffer.from(text, 'utf8').toString('base64url') !== cursor) invalidCursor();
    const value: unknown = JSON.parse(text);
    if (typeof value !== 'object' || value === null || Array.isArray(value)) invalidCursor();
    return value as Record<string, unknown>;
  } catch {
    return invalidCursor();
  }
}

function encodeCursor(value: AlbumCursor | MediaCursor): string {
  return Buffer.from(JSON.stringify(value), 'utf8').toString('base64url');
}

function decodeAlbumCursor(cursor: unknown): AlbumCursor | null {
  if (cursor === undefined) return null;
  const value = decodeCursor(cursor);
  if (
    value.v !== CURSOR_VERSION ||
    value.kind !== 'albums' ||
    typeof value.key !== 'string' ||
    value.key.length === 0 ||
    value.key.length > 512 ||
    typeof value.id !== 'string' ||
    !SAFE_ID.test(value.id)
  ) {
    invalidCursor();
  }
  return { v: 1, kind: 'albums', key: value.key, id: value.id };
}

function decodeMediaCursor(cursor: unknown, expectedAlbumId: string): MediaCursor | null {
  if (cursor === undefined) return null;
  const value = decodeCursor(cursor);
  if (
    value.v !== CURSOR_VERSION ||
    value.kind !== 'media' ||
    value.albumId !== expectedAlbumId ||
    typeof value.dateAdded !== 'number' ||
    !Number.isSafeInteger(value.dateAdded) ||
    value.dateAdded < 0 ||
    typeof value.id !== 'string' ||
    !SAFE_ID.test(value.id)
  ) {
    invalidCursor();
  }
  return {
    v: 1,
    kind: 'media',
    albumId: expectedAlbumId,
    dateAdded: value.dateAdded,
    id: value.id,
  };
}

/**
 * Opens only regular, non-symlink formal files under still-configured targets.
 * Directory lookup is cached for one read request; it never caches the result
 * of an availability check across requests.
 */
class ReplicaReadSnapshot {
  private readonly roots = new Map<string, Promise<TargetView | null>>();
  private readonly albumDirectories = new Map<string, Promise<string | null>>();
  private readonly albumListings = new Map<string, Promise<AlbumListing | null>>();
  private infrastructureFailure: unknown = null;

  get hasInfrastructureFailure(): boolean {
    return this.infrastructureFailure !== null;
  }

  private noteInfrastructure(error: unknown): void {
    if (this.infrastructureFailure === null) this.infrastructureFailure = error;
  }

  private root(targetId: string, canonicalPath: string): Promise<TargetView | null> {
    let pending = this.roots.get(targetId);
    if (!pending) {
      pending = this.loadRoot(canonicalPath);
      this.roots.set(targetId, pending);
    }
    return pending;
  }

  private async loadRoot(canonicalPath: string): Promise<TargetView | null> {
    try {
      const real = await realpath(canonicalPath);
      if (comparablePath(real) !== comparablePath(canonicalPath)) {
        this.noteInfrastructure(new Error('target root path changed'));
        return null;
      }
      const info = await stat(real);
      if (!info.isDirectory()) {
        this.noteInfrastructure(new Error('target root is not a directory'));
        return null;
      }
      const entries = await readdir(real, { withFileTypes: true });
      return { root: real, entryNames: entries.map((entry) => entry.name) };
    } catch (error) {
      // A missing target root is not the same as a missing media file: the
      // mount/root itself is unavailable. ENOENT/ENOTDIR here must surface as
      // a retryable infrastructure failure, never as a successful empty library.
      this.noteInfrastructure(error);
      return null;
    }
  }

  private albumDirectory(
    targetId: string,
    canonicalPath: string,
    albumName: string,
  ): Promise<string | null> {
    const key = `${targetId}\u0000${albumName}`;
    let pending = this.albumDirectories.get(key);
    if (!pending) {
      pending = this.loadAlbumDirectory(targetId, canonicalPath, albumName);
      this.albumDirectories.set(key, pending);
    }
    return pending;
  }

  /**
   * Directory enumeration is the cheap eligibility check used by catalogue
   * pages. It confirms that a regular, non-symlink directory entry still
   * exists without opening every file (and re-resolving its path several
   * times). It is deliberately separate from albumDirectory/openFirst, which
   * keep doing the strict single-file checks before content is served.
   */
  private albumListing(
    targetId: string,
    canonicalPath: string,
    albumName: string,
  ): Promise<AlbumListing | null> {
    const key = `${targetId}\u0000${albumName}`;
    let pending = this.albumListings.get(key);
    if (!pending) {
      pending = this.loadAlbumListing(targetId, canonicalPath, albumName);
      this.albumListings.set(key, pending);
    }
    return pending;
  }

  private async loadAlbumListing(
    targetId: string,
    canonicalPath: string,
    albumName: string,
  ): Promise<AlbumListing | null> {
    const directory = await this.albumDirectory(targetId, canonicalPath, albumName);
    if (!directory) return null;
    try {
      const entries = await readdir(directory, { withFileTypes: true });
      const names = new Set<string>();
      const foldedNames = process.platform === 'win32' ? new Set<string>() : null;
      for (const entry of entries) {
        let regular = entry.isFile();
        if (
          !regular &&
          !entry.isDirectory() &&
          !entry.isSymbolicLink() &&
          !entry.isFIFO() &&
          !entry.isSocket() &&
          !entry.isBlockDevice() &&
          !entry.isCharacterDevice()
        ) {
          // Some filesystems do not return a d_type in readdir. Resolve only
          // those platform-dependent unknowns; NTFS and usual POSIX filesystems
          // already classify the entry above.
          try {
            const info = await lstat(resolve(directory, entry.name));
            regular = info.isFile() && !info.isSymbolicLink();
          } catch (error) {
            if (!isEligibilityFsError(error)) this.noteInfrastructure(error);
          }
        }
        if (regular) {
          names.add(entry.name);
          foldedNames?.add(entry.name.toLowerCase());
        }
      }
      return { names, foldedNames };
    } catch (error) {
      if (!isEligibilityFsError(error)) this.noteInfrastructure(error);
      return null;
    }
  }

  private async loadAlbumDirectory(
    targetId: string,
    canonicalPath: string,
    albumName: string,
  ): Promise<string | null> {
    const view = await this.root(targetId, canonicalPath);
    if (!view) return null;
    const wanted = albumIdentityKey(albumName);
    const matches = view.entryNames
      .filter((name) => albumIdentityKey(name) === wanted)
      .sort((a, b) => {
        if (a === albumName) return -1;
        if (b === albumName) return 1;
        return compareText(a, b);
      });
    if (matches.length === 0) return null;
    const directory = resolve(view.root, matches[0]!);
    try {
      const info = await lstat(directory);
      if (info.isSymbolicLink() || !info.isDirectory()) return null;
      return directory;
    } catch (error) {
      if (!isEligibilityFsError(error)) this.noteInfrastructure(error);
      return null;
    }
  }

  async openFirst(
    media: Pick<LibraryMediaRow, 'album_name' | 'original_name' | 'size_bytes'>,
    candidates: readonly LibraryCandidateRow[],
  ): Promise<LibraryOpenedFile | null> {
    for (const candidate of candidates) {
      const view = await this.root(candidate.target_id, candidate.canonical_path);
      if (!view) continue;
      const directory = await this.albumDirectory(
        candidate.target_id,
        candidate.canonical_path,
        media.album_name,
      );
      if (!directory) continue;
      const path = resolve(directory, media.original_name);
      if (resolve(path, '..') !== resolve(directory)) continue;
      let before: BigIntStats;
      try {
        before = await lstat(path, { bigint: true });
      } catch (error) {
        if (!isEligibilityFsError(error)) this.noteInfrastructure(error);
        continue;
      }
      if (
        before.isSymbolicLink() ||
        !before.isFile() ||
        before.size !== BigInt(media.size_bytes)
      ) {
        continue;
      }
      let handle: FileHandle | undefined;
      try {
        handle = await open(path, 'r');
        const after = await handle.stat({ bigint: true });
        if (
          !after.isFile() ||
          after.size !== before.size ||
          after.dev !== before.dev ||
          after.ino !== before.ino
        ) {
          await handle.close();
          continue;
        }
        // Re-resolve the path after opening the handle. This closes the
        // parent-directory TOCTOU window: a directory swapped to a junction,
        // symlink or different location during the lookup must not turn an
        // outside regular file into a VERIFIED library source.
        const real = await realpath(path);
        if (!isPathInside(view.root, real) || !isPathInside(directory, real)) {
          await handle.close();
          continue;
        }
        const current = await lstat(real, { bigint: true });
        const currentAtPath = await lstat(path, { bigint: true });
        if (
          current.isSymbolicLink() ||
          !current.isFile() ||
          currentAtPath.isSymbolicLink() ||
          !currentAtPath.isFile() ||
          current.dev !== after.dev ||
          current.ino !== after.ino ||
          current.size !== after.size ||
          currentAtPath.dev !== after.dev ||
          currentAtPath.ino !== after.ino
        ) {
          await handle.close();
          continue;
        }
        // Opening in read mode is not enough on every filesystem/mount to
        // prove that bytes can actually be read. Read one byte and discard it.
        const probe = Buffer.allocUnsafe(1);
        const read = await handle.read(probe, 0, 1, 0);
        if (read.bytesRead !== 1) {
          await handle.close();
          continue;
        }
        return {
          handle,
          path,
          targetId: candidate.target_id,
          identity: identityOf(after),
        };
      } catch (error) {
        if (!isEligibilityFsError(error)) this.noteInfrastructure(error);
        await handle?.close().catch(() => undefined);
      }
    }
    return null;
  }

  /** True when the target directory still lists the media as a regular file. */
  async listsRegularFile(
    media: Pick<LibraryMediaRow, 'album_name' | 'original_name'>,
    targetId: string,
    canonicalPath: string,
  ): Promise<boolean> {
    const view = await this.root(targetId, canonicalPath);
    if (!view) return false;
    const listing = await this.albumListing(targetId, canonicalPath, media.album_name);
    if (!listing) return false;
    if (listing.names.has(media.original_name)) return true;
    return listing.foldedNames?.has(media.original_name.toLowerCase()) ?? false;
  }
}

interface AlbumListing {
  names: Set<string>;
  foldedNames: Set<string> | null;
}

/**
 * Read-only projection of albums, media and still-readable VERIFIED replicas.
 * No method here updates media, replicas, targets, operations or logs.
 */
export class LibraryService {
  constructor(
    private readonly db: DatabaseSync,
    readonly dataDir: string,
    private readonly diag: Diagnostic,
  ) {}

  /**
   * Mirror targets are parallel backups, not interchangeable read shards.
   * Online reading is pinned to the first still-configured target (including
   * a temporarily disabled one) for the whole request. Reading other mirrors
   * would compete with backfill writes and could show a different partial
   * view of the library on each refresh.
   */
  private primaryTarget(): { id: string; canonical_path: string } | null {
    return sqlGet<{ id: string; canonical_path: string }>(
      this.db,
      `SELECT id, canonical_path FROM backup_targets
       WHERE removed_at IS NULL
       ORDER BY created_at ASC, rowid ASC
       LIMIT 1`,
    ) ?? null;
  }

  private primaryTargetId(): string | null {
    return this.primaryTarget()?.id ?? null;
  }

  private loadRecords(targetId: string, albumName?: string): MediaRecord[] {
    const albumFilter = albumName === undefined ? '' : 'AND m.album_name = ?';
    const params = albumName === undefined ? [targetId] : [targetId, albumName];
    const mediaRows = sqlAll<LibraryMediaRow>(
      this.db,
      `SELECT m.id, m.album_name, m.original_name, m.media_kind, m.mime_type,
              m.size_bytes, m.sha256, m.created_at, m.updated_at,
              a.album_key, a.display_name AS album_display_name
       FROM replicas r
       JOIN backup_targets t ON t.id = r.target_id
       JOIN media m ON m.id = r.media_id
       JOIN albums a ON a.display_name = m.album_name
       WHERE r.target_id = ?
         AND r.state = 'VERIFIED'
         AND r.verified_at IS NOT NULL
         AND r.verified_size = m.size_bytes
         AND r.verified_sha256 = m.sha256
         AND t.removed_at IS NULL
       ${albumFilter}
       ORDER BY m.id ASC`,
      ...params,
    );
    if (mediaRows.length === 0) return [];
    return mediaRows.map((row) => ({ row, dateAdded: row.created_at, candidates: [] }));
  }

  private loadOneRecord(mediaId: string, targetId: string): MediaRecord | null {
    const row = sqlGet<LibraryMediaRow>(
      this.db,
      `SELECT m.id, m.album_name, m.original_name, m.media_kind, m.mime_type,
              m.size_bytes, m.sha256, m.created_at, m.updated_at,
              a.album_key, a.display_name AS album_display_name
       FROM media m
       LEFT JOIN albums a ON a.display_name = m.album_name
       WHERE m.id = ?`,
      mediaId,
    );
    if (!row || !row.album_key) return null;
    const candidates = sqlAll<LibraryCandidateRow>(
      this.db,
      `SELECT r.media_id, r.target_id, r.verified_at, t.canonical_path, t.enabled
         FROM replicas r
         JOIN backup_targets t ON t.id = r.target_id
         WHERE r.media_id = ?
           AND r.target_id = ?
           AND r.state = 'VERIFIED'
         AND r.verified_at IS NOT NULL
         AND r.verified_size = ?
         AND r.verified_sha256 = ?
         AND t.removed_at IS NULL
       ORDER BY (t.enabled = 1) DESC, r.verified_at DESC, t.id ASC`,
      mediaId,
      targetId,
      row.size_bytes,
      row.sha256,
    );
    if (candidates.length === 0) return null;
    return { row, dateAdded: row.created_at, candidates };
  }

  private async resolveVisible(
    records: readonly MediaRecord[],
    targetId: string,
    canonicalPath: string,
  ): Promise<{ records: MediaRecord[]; infrastructureFailure: boolean }> {
    const snapshot = new ReplicaReadSnapshot();
    const checked = await mapWithConcurrency(records, SCAN_CONCURRENCY, async (record) => {
      return (await snapshot.listsRegularFile(record.row, targetId, canonicalPath)) ? record : null;
    });
    return {
      records: checked.filter((record): record is MediaRecord => record !== null),
      infrastructureFailure: snapshot.hasInfrastructureFailure,
    };
  }

  private static mediaDto(record: MediaRecord): LibraryMediaDto {
    return {
      mediaId: record.row.id,
      originalName: record.row.original_name,
      mediaKind: record.row.media_kind,
      mimeType: record.row.mime_type,
      sizeBytes: record.row.size_bytes,
      sha256: record.row.sha256,
      dateAdded: record.dateAdded,
      durationMs: null,
    };
  }

  private static albumDto(albumKey: string, name: string, items: readonly MediaRecord[]): LibraryAlbumDto {
    const sorted = [...items].sort(compareMediaNewestFirst);
    let imageCount = 0;
    let videoCount = 0;
    let totalBytes = 0;
    let coverMediaId: string | null = null;
    for (const item of sorted) {
      if (item.row.media_kind === 'image') {
        imageCount++;
        if (coverMediaId === null) coverMediaId = item.row.id;
      } else {
        videoCount++;
      }
      totalBytes += item.row.size_bytes;
    }
    if (coverMediaId === null && sorted.length > 0) coverMediaId = sorted[0]!.row.id;
    return {
      albumId: libraryAlbumId(albumKey),
      name,
      availableCount: sorted.length,
      imageCount,
      videoCount,
      totalBytes,
      coverMediaId,
    };
  }

  async listAlbums(limit: number, cursorInput?: unknown): Promise<LibraryAlbumPageDto> {
    const cursor = decodeAlbumCursor(cursorInput);
    const target = this.primaryTarget();
    if (!target) return { items: [], nextCursor: null };
    const resolved = await this.resolveVisible(
      this.loadRecords(target.id),
      target.id,
      target.canonical_path,
    );
    const visible = resolved.records;
    const byAlbum = new Map<string, { key: string; name: string; items: MediaRecord[] }>();
    for (const record of visible) {
      const key = record.row.album_key;
      let group = byAlbum.get(key);
      if (!group) {
        group = { key, name: record.row.album_display_name, items: [] };
        byAlbum.set(key, group);
      }
      group.items.push(record);
    }
    const albums = [...byAlbum.values()]
      .map((group) => ({
        key: group.key,
        dto: LibraryService.albumDto(group.key, group.name, group.items),
      }))
      .sort((a, b) => compareText(a.key, b.key) || compareText(a.dto.albumId, b.dto.albumId));
    if (albums.length === 0 && resolved.infrastructureFailure) {
      throw Errors.targetUnavailable('在线图库暂时无法读取备份目录，请稍后重试');
    }
    const after = cursor
      ? albums.filter(
          (entry) =>
            compareText(entry.key, cursor.key) > 0 ||
            (entry.key === cursor.key && compareText(entry.dto.albumId, cursor.id) > 0),
        )
      : albums;
    const page = after.slice(0, limit);
    const hasMore = after.length > limit;
    const last = page[page.length - 1];
    return {
      items: page.map((entry) => entry.dto),
      nextCursor:
        hasMore && last
          ? encodeCursor({ v: 1, kind: 'albums', key: last.key, id: last.dto.albumId })
          : null,
    };
  }

  async getAlbumMedia(
    albumId: string,
    limit: number,
    cursorInput?: unknown,
  ): Promise<LibraryAlbumMediaPageDto> {
    const cursor = decodeMediaCursor(cursorInput, albumId);
    const albumRows = sqlAll<AlbumIdentityRow>(
      this.db,
      'SELECT album_key, display_name FROM albums ORDER BY album_key ASC',
    );
    const album = albumRows.find((row) => libraryAlbumId(row.album_key) === albumId);
    if (!album) throw Errors.libraryAlbumUnavailable();
    const target = this.primaryTarget();
    if (!target) throw Errors.libraryAlbumUnavailable();
    const resolved = await this.resolveVisible(
      this.loadRecords(target.id, album.display_name),
      target.id,
      target.canonical_path,
    );
    const visible = resolved.records;
    if (visible.length === 0) {
      if (resolved.infrastructureFailure) {
        throw Errors.targetUnavailable('在线图库暂时无法读取备份目录，请稍后重试');
      }
      throw Errors.libraryAlbumUnavailable();
    }
    const sorted = [...visible].sort(compareMediaNewestFirst);
    const after = cursor
      ? sorted.filter((record) => {
          if (record.dateAdded !== cursor.dateAdded) return record.dateAdded < cursor.dateAdded;
          return compareText(record.row.id, cursor.id) < 0;
        })
      : sorted;
    const page = after.slice(0, limit);
    const hasMore = after.length > limit;
    const last = page[page.length - 1];
    return {
      album: LibraryService.albumDto(album.album_key, album.display_name, visible),
      items: page.map((record) => LibraryService.mediaDto(record)),
      nextCursor:
        hasMore && last
          ? encodeCursor({
              v: 1,
              kind: 'media',
              albumId,
              dateAdded: last.dateAdded,
              id: last.row.id,
            })
          : null,
    };
  }

  /**
   * Returns one verified formal file, already opened, for a content or
   * thumbnail reader. The caller owns the handle and must close it. Candidates
   * are only current non-removed targets whose VERIFIED record matches the
   * media and whose real file is a readable regular file of the stated size.
   */
  async openVerifiedSource(mediaId: string): Promise<LibraryOpenedSource> {
    if (!SAFE_ID.test(mediaId)) throw Errors.libraryMediaUnavailable();
    const targetId = this.primaryTargetId();
    const record = targetId ? this.loadOneRecord(mediaId, targetId) : null;
    if (!record) throw Errors.libraryMediaUnavailable();
    const snapshot = new ReplicaReadSnapshot();
    const file = await snapshot.openFirst(record.row, record.candidates);
    if (!file) {
      if (snapshot.hasInfrastructureFailure) {
        throw Errors.targetUnavailable('无法读取备份目录中的媒体，请稍后重试');
      }
      throw Errors.libraryMediaUnavailable();
    }
    return { media: record.row, file };
  }

  /** Diagnostic helper kept here so route code never needs target paths. */
  noteThumbnailFailure(mediaId: string, error: unknown): void {
    const code =
      typeof error === 'object' && error !== null && 'code' in error
        ? String((error as { code?: unknown }).code ?? '')
        : '';
    this.diag.warn('library.thumbnail_failed', {
      mediaId,
      errorName: error instanceof Error ? error.name : 'Error',
      errorCode: code || null,
    });
  }
}

function compareMediaNewestFirst(a: MediaRecord, b: MediaRecord): number {
  if (a.dateAdded !== b.dateAdded) return b.dateAdded - a.dateAdded;
  return compareText(b.row.id, a.row.id);
}
