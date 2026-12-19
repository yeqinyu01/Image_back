import { createHash, randomBytes } from 'node:crypto';
import { createReadStream } from 'node:fs';
import {
  link,
  lstat,
  mkdir,
  open,
  readFile,
  readdir,
  realpath,
  rename,
  rm,
  stat,
  statfs,
  unlink,
} from 'node:fs/promises';
import { isAbsolute, join, relative, resolve, sep } from 'node:path';
import { sha256Hex } from './security.js';

export type TargetFsErrorCode =
  | 'TARGET_UNAVAILABLE'
  | 'TARGET_NO_SPACE'
  | 'TARGET_IO_ERROR'
  | 'NAME_CONTENT_CONFLICT'
  | 'ALBUM_NAME_COLLISION';

export class TargetFsError extends Error {
  constructor(
    readonly code: TargetFsErrorCode,
    message: string,
    readonly retryable: boolean,
    readonly errno?: string,
  ) {
    super(message);
    this.name = 'TargetFsError';
  }
}

/** A source candidate no longer matches the media it claims to contain. */
export class SourceContentMismatch extends Error {
  constructor() {
    super('source content does not match the expected size/sha256');
    this.name = 'SourceContentMismatch';
  }
}

export const RESERVED_INTERNAL_DIR = '.imageback';

export function targetErrorMessage(code: TargetFsErrorCode | 'NO_SOURCE' | 'SOURCE_MISMATCH'): string {
  switch (code) {
    case 'TARGET_UNAVAILABLE':
      return '备份目录当前不可用，请管理员检查目录或挂载状态。';
    case 'TARGET_NO_SPACE':
      return '备份目录空间不足，需管理员清理空间。';
    case 'TARGET_IO_ERROR':
      return '写入备份目录失败，请管理员检查磁盘或权限。';
    case 'NAME_CONTENT_CONFLICT':
      return '同一图集中已有同名但内容不同的文件，服务器未覆盖。';
    case 'ALBUM_NAME_COLLISION':
      return '图集文件夹名与现有目录仅大小写不同，服务器未合并或改名。';
    case 'NO_SOURCE':
      return '没有可读取的已校验源副本，无法完成该目录的补齐。';
    case 'SOURCE_MISMATCH':
      return '已有校验源读取结果不一致，已撤销该源并继续尝试其他目录。';
  }
}

function errnoOf(error: unknown): string | undefined {
  if (typeof error === 'object' && error !== null && 'code' in error) {
    return String((error as { code?: unknown }).code ?? '');
  }
  return undefined;
}

export function asTargetError(error: unknown): TargetFsError {
  if (error instanceof TargetFsError) return error;
  const errno = errnoOf(error);
  if (errno === 'ENOSPC' || errno === 'EDQUOT') {
    return new TargetFsError('TARGET_NO_SPACE', targetErrorMessage('TARGET_NO_SPACE'), true, errno);
  }
  if (
    errno === 'EACCES' ||
    errno === 'EPERM' ||
    errno === 'ENOENT' ||
    errno === 'ENOTDIR' ||
    errno === 'EROFS' ||
    errno === 'EIO' ||
    errno === 'EBUSY' ||
    errno === 'ENODEV' ||
    errno === 'ENXIO' ||
    errno === 'ESTALE'
  ) {
    return new TargetFsError('TARGET_UNAVAILABLE', targetErrorMessage('TARGET_UNAVAILABLE'), true, errno);
  }
  return new TargetFsError('TARGET_IO_ERROR', targetErrorMessage('TARGET_IO_ERROR'), true, errno);
}

export function isPathInside(parent: string, child: string): boolean {
  let a = resolve(parent);
  let b = resolve(child);
  if (process.platform === 'win32') {
    a = a.toLowerCase();
    b = b.toLowerCase();
  }
  const rel = relative(a, b);
  return rel === '' || (!rel.startsWith(`..${sep}`) && rel !== '..' && !isAbsolute(rel));
}

export function pathsOverlap(a: string, b: string): boolean {
  return isPathInside(a, b) || isPathInside(b, a);
}

export function comparablePath(canonical: string): string {
  const normalized = resolve(canonical).replace(/[\\/]+$/, '');
  return process.platform === 'win32' || process.platform === 'darwin' ? normalized.toLowerCase() : normalized;
}

export async function canonicalizeExistingDirectory(inputPath: string): Promise<string> {
  if (
    typeof inputPath !== 'string' ||
    inputPath.length === 0 ||
    inputPath.length > 2048 ||
    inputPath.includes('\u0000') ||
    !isAbsolute(inputPath)
  ) {
    throw new Error('备份根目录必须是绝对路径');
  }
  const resolved = resolve(inputPath);
  try {
    const real = await realpath(resolved);
    const info = await stat(real);
    if (!info.isDirectory()) throw new Error('备份根目录必须是已存在的目录');
    if (resolve(real) === resolve(real, '..')) throw new Error('不能直接使用磁盘根目录作为备份目标');
    return real;
  } catch (error) {
    if (error instanceof Error && (error.message === '备份根目录必须是已存在的目录' || error.message.includes('磁盘根目录'))) {
      throw error;
    }
    if (error instanceof Error && error.message === '备份根目录必须是绝对路径') throw error;
    throw new Error('备份根目录不存在、不可访问或不是目录');
  }
}

export async function ensureTargetRoot(canonicalPath: string): Promise<string> {
  try {
    const real = await realpath(canonicalPath);
    if (comparablePath(real) !== comparablePath(canonicalPath)) {
      throw new TargetFsError('TARGET_UNAVAILABLE', '备份根目录路径已变化，请管理员检查挂载状态。', true, 'ROOT_CHANGED');
    }
    const info = await stat(real);
    if (!info.isDirectory()) {
      throw new TargetFsError('TARGET_UNAVAILABLE', '备份根目录已不是目录。', true, 'NOT_DIRECTORY');
    }
    return real;
  } catch (error) {
    if (error instanceof TargetFsError) throw error;
    throw asTargetError(error);
  }
}

async function ensureRealDirectory(parent: string, name: string): Promise<string> {
  const path = join(parent, name);
  try {
    let info;
    try {
      info = await lstat(path);
    } catch (error) {
      if (errnoOf(error) !== 'ENOENT') throw error;
      try {
        await mkdir(path, { mode: 0o700 });
      } catch (mkdirError) {
        if (errnoOf(mkdirError) !== 'EEXIST') throw mkdirError;
      }
      info = await lstat(path);
    }
    if (info.isSymbolicLink() || !info.isDirectory()) {
      throw new TargetFsError('TARGET_UNAVAILABLE', '备份目标的内部暂存目录不安全或不可用。', true, 'INTERNAL_DIR');
    }
    return path;
  } catch (error) {
    throw asTargetError(error);
  }
}

/** Creates/checks `<root>/.imageback/tmp`; rejects symlinks and non-directories. */
export async function ensureInternalTmp(rootCanonical: string): Promise<string> {
  const root = await ensureTargetRoot(rootCanonical);
  const internal = await ensureRealDirectory(root, RESERVED_INTERNAL_DIR);
  return ensureRealDirectory(internal, 'tmp');
}

function albumPathChecked(root: string, albumName: string): string {
  const candidate = resolve(root, albumName);
  if (resolve(candidate, '..') !== resolve(root)) {
    throw new TargetFsError('ALBUM_NAME_COLLISION', '图集目录越出备份根目录，已拒绝。', false, 'ALBUM_ESCAPE');
  }
  return candidate;
}

/**
 * Ensures exactly `<root>/<albumName>` and rejects case-only aliases (even on
 * a case-sensitive host) so moving the data to Windows can never merge albums.
 */
export async function ensureAlbumDirectory(rootCanonical: string, albumName: string): Promise<string> {
  const root = await ensureTargetRoot(rootCanonical);
  const candidate = albumPathChecked(root, albumName);
  try {
    const entries = await readdir(root, { withFileTypes: true });
    const lower = albumName.toLowerCase();
    const matches = entries.filter((entry) => entry.name.toLowerCase() === lower);
    if (matches.some((entry) => entry.name !== albumName)) {
      throw new TargetFsError('ALBUM_NAME_COLLISION', targetErrorMessage('ALBUM_NAME_COLLISION'), false);
    }
    const exact = matches.find((entry) => entry.name === albumName);
    if (exact) {
      const info = await lstat(candidate);
      if (info.isSymbolicLink() || !info.isDirectory()) {
        throw new TargetFsError('ALBUM_NAME_COLLISION', '图集同名路径已被非目录或符号链接占用，未合并或改名。', false);
      }
      return candidate;
    }
    try {
      await mkdir(candidate, { mode: 0o755 });
    } catch (error) {
      if (errnoOf(error) !== 'EEXIST') throw error;
    }
    const info = await lstat(candidate);
    if (info.isSymbolicLink() || !info.isDirectory()) {
      throw new TargetFsError('ALBUM_NAME_COLLISION', '图集目录不可安全创建，未合并或改名。', false);
    }
    return candidate;
  } catch (error) {
    throw asTargetError(error);
  }
}

export function formalPath(rootCanonical: string, albumName: string, originalName: string): string {
  const root = resolve(rootCanonical);
  const albumDir = resolve(root, albumName);
  const path = resolve(albumDir, originalName);
  if (resolve(albumDir, '..') !== root || resolve(path, '..') !== albumDir) {
    throw new TargetFsError('NAME_CONTENT_CONFLICT', '媒体路径未通过根目录隔离校验，已拒绝写入。', false, 'PATH_ESCAPE');
  }
  return path;
}

export async function sha256File(path: string): Promise<{ size: number; sha256: string }> {
  const hash = createHash('sha256');
  let size = 0;
  try {
    const stream = createReadStream(path, { highWaterMark: 1024 * 1024 });
    for await (const chunk of stream) {
      const bytes = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
      hash.update(bytes);
      size += bytes.length;
    }
    return { size, sha256: hash.digest('hex') };
  } catch (error) {
    throw asTargetError(error);
  }
}

export type ExistingFormal =
  | { kind: 'missing' }
  | { kind: 'not-regular' }
  | { kind: 'file'; size: number; sha256: string };

/** Cheap metadata-only lookup with the same no-symlink/album rules as inspectFormal. */
export async function statFormal(
  rootCanonical: string,
  albumName: string,
  originalName: string,
): Promise<{ kind: 'missing' } | { kind: 'not-regular' } | { kind: 'file'; size: number }> {
  const root = await ensureTargetRoot(rootCanonical);
  try {
    const entries = await readdir(root, { withFileTypes: true });
    const lower = albumName.toLowerCase();
    const matches = entries.filter((entry) => entry.name.toLowerCase() === lower);
    if (matches.some((entry) => entry.name !== albumName)) {
      throw new TargetFsError('ALBUM_NAME_COLLISION', targetErrorMessage('ALBUM_NAME_COLLISION'), false);
    }
    if (matches.length === 0) return { kind: 'missing' };
    const albumDir = join(root, albumName);
    const albumInfo = await lstat(albumDir);
    if (albumInfo.isSymbolicLink() || !albumInfo.isDirectory()) {
      throw new TargetFsError('ALBUM_NAME_COLLISION', '图集路径已被符号链接或非目录占用，拒绝跟随。', false);
    }
    const path = formalPath(root, albumName, originalName);
    let info;
    try {
      info = await lstat(path);
    } catch (error) {
      if (errnoOf(error) === 'ENOENT') return { kind: 'missing' };
      throw error;
    }
    if (info.isSymbolicLink() || !info.isFile()) return { kind: 'not-regular' };
    return { kind: 'file', size: info.size };
  } catch (error) {
    throw asTargetError(error);
  }
}

/** Read-only inspection of the exact formal path. Never follows a symlink. */
export async function inspectFormal(
  rootCanonical: string,
  albumName: string,
  originalName: string,
): Promise<ExistingFormal> {
  const root = await ensureTargetRoot(rootCanonical);
  try {
    const entries = await readdir(root, { withFileTypes: true });
    const lower = albumName.toLowerCase();
    const matches = entries.filter((entry) => entry.name.toLowerCase() === lower);
    if (matches.some((entry) => entry.name !== albumName)) {
      throw new TargetFsError('ALBUM_NAME_COLLISION', targetErrorMessage('ALBUM_NAME_COLLISION'), false);
    }
    if (matches.length === 0) return { kind: 'missing' };
    const albumDir = join(root, albumName);
    const albumInfo = await lstat(albumDir);
    if (albumInfo.isSymbolicLink() || !albumInfo.isDirectory()) {
      throw new TargetFsError('ALBUM_NAME_COLLISION', '图集路径已被符号链接或非目录占用，拒绝跟随。', false);
    }
    const path = formalPath(root, albumName, originalName);
    let info;
    try {
      info = await lstat(path);
    } catch (error) {
      if (errnoOf(error) === 'ENOENT') return { kind: 'missing' };
      throw error;
    }
    if (info.isSymbolicLink() || !info.isFile()) return { kind: 'not-regular' };
    const digest = await sha256File(path);
    return { kind: 'file', ...digest };
  } catch (error) {
    throw asTargetError(error);
  }
}

export async function freeBytes(path: string): Promise<number> {
  try {
    const stats = await statfs(path);
    return Number(stats.bavail) * Number(stats.bsize);
  } catch (error) {
    throw asTargetError(error);
  }
}

export async function checkTargetFreeSpace(rootCanonical: string, sizeBytes: number): Promise<void> {
  const root = await ensureTargetRoot(rootCanonical);
  const free = await freeBytes(root);
  // Leave a small safety margin so a successful copy can also be fsynced and
  // renamed without consuming the last free blocks.
  if (free < sizeBytes + 1024 * 1024) {
    throw new TargetFsError('TARGET_NO_SPACE', targetErrorMessage('TARGET_NO_SPACE'), true, 'ENOSPC');
  }
}

export function tempPartPath(tmpDir: string, mediaId: string, targetId: string): string {
  return join(tmpDir, `${sha256Hex(`${mediaId}\u0000${targetId}`).slice(0, 40)}.part`);
}

/**
 * Atomic no-clobber publish using a same-volume hard link. Both the temp file
 * and final name reference the already fsynced inode; an existing final name
 * makes the link fail instead of replacing it.
 */
export async function linkNoClobber(tempPath: string, finalPath: string): Promise<void> {
  try {
    await link(tempPath, finalPath);
  } catch (error) {
    throw asTargetError(error);
  }
}

async function writeAll(handle: Awaited<ReturnType<typeof open>>, bytes: Buffer): Promise<void> {
  let offset = 0;
  while (offset < bytes.length) {
    const result = await handle.write(bytes, offset, bytes.length - offset, null);
    if (result.bytesWritten <= 0) throw new Error('short write');
    offset += result.bytesWritten;
  }
}

/**
 * Streams a source into a brand-new temp file, computes SHA-256 while writing,
 * fsyncs, and verifies both byte count and digest before returning success.
 * The temp file is removed on every failure.
 */
export async function copySourceToTemp(
  sourcePath: string,
  tempPath: string,
  expectedSize: number,
  expectedSha256: string,
): Promise<{ size: number; sha256: string }> {
  let handle: Awaited<ReturnType<typeof open>> | null = null;
  try {
    await rm(tempPath, { force: true });
    handle = await open(tempPath, 'wx', 0o600);
    const hash = createHash('sha256');
    let size = 0;
    const stream = createReadStream(sourcePath, { highWaterMark: 1024 * 1024 });
    for await (const chunk of stream) {
      const bytes = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
      hash.update(bytes);
      size += bytes.length;
      await writeAll(handle, bytes);
    }
    await handle.sync();
    await handle.close();
    handle = null;
    const digest = hash.digest('hex');
    if (size !== expectedSize || digest !== expectedSha256) {
      await rm(tempPath, { force: true });
      throw new SourceContentMismatch();
    }
    return { size, sha256: digest };
  } catch (error) {
    if (handle) {
      try {
        await handle.close();
      } catch {
        // ignore
      }
    }
    try {
      await rm(tempPath, { force: true });
    } catch {
      // ignore
    }
    if (error instanceof SourceContentMismatch) throw error;
    throw asTargetError(error);
  }
}

export interface ProbeResult {
  ok: boolean;
  message: string | null;
  freeBytes: number | null;
}

/**
 * Writes a probe inside `.imageback/tmp`, checks fsync, same-volume hard-link
 * publish, no-clobber and byte-for-byte readback, then removes both temp names.
 * No user-named file or album is created by a health probe.
 */
export async function probeTarget(rootCanonical: string): Promise<ProbeResult> {
  let tmp = '';
  let source = '';
  let dest = '';
  try {
    const root = await ensureTargetRoot(rootCanonical);
    tmp = await ensureInternalTmp(rootCanonical);
    const available = await freeBytes(root);
    const token = randomBytes(12).toString('hex');
    source = join(tmp, `.probe-${token}.src`);
    dest = join(tmp, `.probe-${token}.dst`);
    const payload = Buffer.from(`image-back target probe ${token}\n`, 'utf8');
    const handle = await open(source, 'wx', 0o600);
    try {
      await writeAll(handle, payload);
      await handle.sync();
    } finally {
      await handle.close();
    }
    await link(source, dest);
    let noClobber = false;
    try {
      await link(source, dest);
    } catch (error) {
      if (errnoOf(error) === 'EEXIST') noClobber = true;
      else throw error;
    }
    if (!noClobber) throw new TargetFsError('TARGET_IO_ERROR', '目标文件系统不支持无覆盖原子提交。', false, 'NO_CLOBBER');
    const actual = await readFile(dest);
    if (!actual.equals(payload)) {
      throw new TargetFsError('TARGET_IO_ERROR', '目标目录写入后回读不一致。', true, 'READBACK');
    }
    await unlink(dest);
    dest = '';
    await unlink(source);
    source = '';
    return { ok: true, message: null, freeBytes: available };
  } catch (error) {
    const mapped = asTargetError(error);
    const extra =
      mapped.code === 'TARGET_IO_ERROR' && mapped.errno === 'NO_CLOBBER'
        ? '该目录所在文件系统不支持无覆盖原子提交，不能作为备份目标。'
        : mapped.code === 'TARGET_IO_ERROR'
          ? '目标目录无法完成写入或原子提交能力探测，请检查文件系统类型与权限。'
          : mapped.message;
    return { ok: false, message: extra, freeBytes: null };
  } finally {
    for (const path of [dest, source]) {
      if (path) {
        try {
          await rm(path, { force: true });
        } catch {
          // best-effort cleanup of a probe file
        }
      }
    }
  }
}

/** Best-effort removal of leftover target temp files at service startup. */
export async function cleanupTargetTemp(rootCanonical: string): Promise<number> {
  let removed = 0;
  try {
    const tmp = await ensureInternalTmp(rootCanonical);
    const entries = await readdir(tmp, { withFileTypes: true });
    for (const entry of entries) {
      if (!entry.isFile() && !entry.isSymbolicLink()) continue;
      try {
        await rm(join(tmp, entry.name), { force: true });
        removed++;
      } catch {
        // another process or a lock; retried next startup only
      }
    }
  } catch {
    // an unavailable target is reported by its own health/worker state
  }
  return removed;
}

export { rename };
