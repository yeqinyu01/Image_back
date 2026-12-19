import { Errors } from './errors.js';
import type {
  CreateOperationInput,
  MediaKind,
  OperationItemInput,
  StatusQueryItem,
} from './types.js';

export const MAX_STATUS_ITEMS = 500;
export const MAX_LOG_BATCH = 500;

const IMAGE_EXTENSIONS = new Set([
  'jpg', 'jpeg', 'jpe', 'png', 'gif', 'webp', 'bmp', 'tif', 'tiff', 'heic', 'heif', 'avif',
  'jxl', 'dng', 'raf', 'cr2', 'cr3', 'nef', 'arw', 'orf', 'rw2', 'pef', 'srw', 'svg',
]);
const VIDEO_EXTENSIONS = new Set([
  'mp4', 'm4v', 'mov', 'qt', '3gp', '3g2', 'webm', 'mkv', 'avi', 'mpg', 'mpeg', 'mpe',
  'ts', 'mts', 'm2ts', 'wmv', 'asf', 'flv', 'ogv', 'vob',
]);
const WINDOWS_RESERVED = /^(con|prn|aux|nul|clock\$|com[1-9]|lpt[1-9])(\..*)?$/i;
const WINDOWS_BAD_CHARS = /[<>:"/\\|?*\u0000-\u001f\u007f]/;
const MIME_RE = /^(image|video)\/[a-z0-9][a-z0-9!#$&^_.+-]*$/;
const SHA_RE = /^[0-9a-f]{64}$/;
const ID_RE = /^[A-Za-z0-9_-]{1,100}$/;

function plainObject(value: unknown, what: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    throw Errors.invalid(`${what}必须是 JSON 对象`);
  }
  return value as Record<string, unknown>;
}

function pathSegment(value: unknown, label: string, maxLength: number, isAlbum: boolean): string {
  if (typeof value !== 'string' || value.length === 0 || value.length > maxLength) {
    throw Errors.invalid(`${label}必须是 1 到 ${maxLength} 个字符的单个名称`);
  }
  if (value === '.' || value === '..') throw Errors.invalid(`${label}不能是 . 或 ..`);
  if (isAlbum && value.toLowerCase() === '.imageback') {
    throw Errors.invalid('图集名不能使用后端保留名称 .imageback');
  }
  if (
    WINDOWS_BAD_CHARS.test(value) ||
    WINDOWS_RESERVED.test(value) ||
    value.endsWith(' ') ||
    value.endsWith('.') ||
    value.startsWith(' ')
  ) {
    throw Errors.invalid(`${label}包含后端文件系统不允许的字符、保留名称或首尾空白`);
  }
  // Reject lone surrogates and other code points that cannot be represented on
  // a normal filesystem boundary. We never normalize or rename a name.
  if (value.includes('\ufffd')) throw Errors.invalid(`${label}包含无法识别的字符`);
  for (let i = 0; i < value.length; i++) {
    const code = value.charCodeAt(i);
    if (code >= 0xd800 && code <= 0xdbff) {
      const next = value.charCodeAt(i + 1);
      if (!(next >= 0xdc00 && next <= 0xdfff)) throw Errors.invalid(`${label}包含无效的 Unicode 字符`);
      i++;
    } else if (code >= 0xdc00 && code <= 0xdfff) {
      throw Errors.invalid(`${label}包含无效的 Unicode 字符`);
    }
  }
  return value;
}

export function validateAlbumName(value: unknown): string {
  return pathSegment(value, '图集名', 180, true);
}

export function validateOriginalName(value: unknown): string {
  return pathSegment(value, '原始文件名', 255, false);
}

export function extensionOf(name: string): string {
  const dot = name.lastIndexOf('.');
  return dot > 0 ? name.slice(dot + 1).toLowerCase() : '';
}

export function validateMediaMetadata(input: Record<string, unknown>, maxFileSizeBytes?: number): StatusQueryItem {
  const albumName = validateAlbumName(input.albumName);
  const originalName = validateOriginalName(input.originalName);
  if (input.mediaKind !== 'image' && input.mediaKind !== 'video') {
    throw Errors.invalid('mediaKind 必须是 image 或 video');
  }
  const mediaKind: MediaKind = input.mediaKind;
  if (typeof input.mimeType !== 'string' || input.mimeType.length > 150) {
    throw Errors.invalid('mimeType 格式不正确');
  }
  const mimeType = input.mimeType.toLowerCase();
  const mimeMatch = MIME_RE.exec(mimeType);
  if (!mimeMatch || mimeMatch[1] !== mediaKind) {
    throw Errors.invalid('文件类型与图片/视频类别不匹配');
  }
  const ext = extensionOf(originalName);
  const allowed = mediaKind === 'image' ? IMAGE_EXTENSIONS : VIDEO_EXTENSIONS;
  if (!ext || !allowed.has(ext)) {
    throw Errors.invalid('文件扩展名与图片/视频类别不匹配，或格式不在允许范围内');
  }
  if (typeof input.sizeBytes !== 'number' || !Number.isSafeInteger(input.sizeBytes) || input.sizeBytes <= 0) {
    throw Errors.invalid('文件大小必须是正整数字节数');
  }
  if (maxFileSizeBytes !== undefined && input.sizeBytes > maxFileSizeBytes) {
    throw Errors.invalid(`文件大小超过后端配置的上限（${maxFileSizeBytes} 字节）`);
  }
  if (typeof input.sha256 !== 'string' || !SHA_RE.test(input.sha256)) {
    throw Errors.invalid('sha256 必须是小写十六进制完整文件摘要');
  }
  return { albumName, originalName, mediaKind, mimeType, sizeBytes: input.sizeBytes, sha256: input.sha256 };
}

export function validateStatusRequest(body: unknown): StatusQueryItem[] {
  const obj = plainObject(body, '状态查询');
  if (!Array.isArray(obj.items)) throw Errors.invalid('items 必须是数组');
  if (obj.items.length > MAX_STATUS_ITEMS) {
    throw Errors.invalid(`单次状态查询最多 ${MAX_STATUS_ITEMS} 项，请分批发送`);
  }
  return obj.items.map((raw, index) => {
    try {
      return validateMediaMetadata(plainObject(raw, 'items[]'));
    } catch (error) {
      if (error instanceof Error) throw Errors.invalid(`第 ${index + 1} 项：${error.message}`);
      throw error;
    }
  });
}

function nullableTimestamp(value: unknown, label: string): number | null {
  if (value === null || value === undefined) return null;
  if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 0) {
    throw Errors.invalid(`${label} 必须是空值或非负整数 UTC 毫秒时间`);
  }
  return value;
}

export function validateCreateOperation(
  body: unknown,
  maxFileSizeBytes: number,
  maxOperationItems: number,
): CreateOperationInput {
  const obj = plainObject(body, '创建操作请求');
  const albumName = validateAlbumName(obj.albumName);
  if (obj.mode !== 'manual' && obj.mode !== 'by_count' && obj.mode !== 'retry') {
    throw Errors.invalid('mode 必须是 manual、by_count 或 retry');
  }
  const mode = obj.mode;
  let requestedCount: number | null = null;
  if (mode === 'by_count') {
    if (
      typeof obj.requestedCount !== 'number' ||
      !Number.isSafeInteger(obj.requestedCount) ||
      obj.requestedCount < 1
    ) {
      throw Errors.invalid('按数量备份时 requestedCount 必须是正整数');
    }
    requestedCount = obj.requestedCount;
  } else if (obj.requestedCount !== null && obj.requestedCount !== undefined) {
    throw Errors.invalid('只有 by_count 模式可以携带 requestedCount');
  }
  if (!Array.isArray(obj.items)) throw Errors.invalid('items 必须是数组');
  if (obj.items.length === 0) throw Errors.invalid('本次没有要处理的媒体，未创建任务');
  if (obj.items.length > maxOperationItems) {
    throw Errors.invalid(`单个操作最多包含 ${maxOperationItems} 项，请分批操作`);
  }
  if (requestedCount !== null && obj.items.length > requestedCount) {
    throw Errors.invalid('本次快照项数不能超过 requestedCount');
  }
  const seenNames = new Set<string>();
  const items: OperationItemInput[] = obj.items.map((raw, index) => {
    const item = plainObject(raw, 'items[]');
    const ordinal = item.ordinal;
    if (typeof ordinal !== 'number' || ordinal !== index) {
      throw Errors.invalid(`items[${index}] 的 ordinal 必须从 0 连续递增，并与当前顺序一致`);
    }
    let metadata: StatusQueryItem;
    try {
      metadata = validateMediaMetadata(item, maxFileSizeBytes);
    } catch (error) {
      if (error instanceof Error) throw Errors.invalid(`第 ${index + 1} 项：${error.message}`);
      throw error;
    }
    if (metadata.albumName !== albumName) {
      throw Errors.invalid('单个操作只能处理当前图集，items[].albumName 必须与顶层 albumName 一致');
    }
    if (seenNames.has(metadata.originalName)) {
      throw Errors.invalid('同一操作中不能重复包含同一个原始文件名');
    }
    seenNames.add(metadata.originalName);
    return {
      ...metadata,
      ordinal,
      dateAdded: nullableTimestamp(item.dateAdded, 'dateAdded'),
      dateModified: nullableTimestamp(item.dateModified, 'dateModified'),
    };
  });
  return { albumName, mode, requestedCount, items };
}

export function validateId(value: unknown, what = 'ID'): string {
  if (typeof value !== 'string' || !ID_RE.test(value)) throw Errors.invalid(`${what}格式不正确`);
  return value;
}

export function validateIdempotencyKey(value: string | string[] | undefined): string {
  if (typeof value !== 'string' || value.length < 8 || value.length > 200 || !/^[\x21-\x7e]+$/.test(value)) {
    throw Errors.invalid('创建操作必须提供有效的 Idempotency-Key 请求头');
  }
  return value;
}

export function validateLimit(value: unknown, fallback: number, max = 100): number {
  if (value === undefined) return fallback;
  if (typeof value !== 'string' || !/^[1-9][0-9]*$/.test(value)) {
    throw Errors.invalid('limit 必须是正整数');
  }
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed > max) throw Errors.invalid(`limit 不能超过 ${max}`);
  return parsed;
}

export function integerPathId(value: unknown, label: string): number {
  if (typeof value !== 'string' || !/^(0|[1-9][0-9]{0,8})$/.test(value)) {
    throw Errors.chunkRejected(`${label}格式不正确`);
  }
  const n = Number(value);
  if (!Number.isSafeInteger(n) || n < 0) throw Errors.chunkRejected(`${label}格式不正确`);
  return n;
}

export function plainJsonObject(value: unknown, what: string): Record<string, unknown> {
  return plainObject(value, what);
}
