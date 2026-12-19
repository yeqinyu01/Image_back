import { isIP } from 'node:net';
import { isAbsolute, resolve } from 'node:path';
import type { DatabaseSync } from 'node:sqlite';
import { Errors } from './errors.js';
import { getSetting, setSetting, sqlRun } from './sql.js';

export interface RuntimeSettings {
  host: string;
  port: number;
  /** Chunk size is fixed per upload session; changing it affects new sessions. */
  chunkSizeBytes: number;
  maxFileSizeBytes: number;
  maxOperationItems: number;
  globalCopyConcurrency: number;
  perMediaCopyConcurrency: number;
  normalRetries: number;
  retryBaseMs: number;
  retryMaxMs: number;
  backfillRetryMaxMs: number;
  verificationConcurrency: number;
  workerPollMs: number;
  diagnosticsDir: string;
}

export const SETTINGS_KEY = 'server_settings';
export const MIB = 1024 * 1024;
export const GIB = 1024 * MIB;

export function defaultRuntimeSettings(dataDir: string): RuntimeSettings {
  return {
    host: '127.0.0.1',
    port: 8787,
    chunkSizeBytes: 4 * MIB,
    maxFileSizeBytes: 20 * GIB,
    maxOperationItems: 10_000,
    globalCopyConcurrency: 4,
    perMediaCopyConcurrency: 2,
    normalRetries: 3,
    retryBaseMs: 2000,
    retryMaxMs: 30_000,
    backfillRetryMaxMs: 300_000,
    verificationConcurrency: 1,
    workerPollMs: 250,
    diagnosticsDir: resolve(dataDir, 'diagnostics'),
  };
}

export function readRuntimeSettings(db: DatabaseSync, dataDir: string): RuntimeSettings {
  const defaults = defaultRuntimeSettings(dataDir);
  const saved = getSetting<Partial<RuntimeSettings>>(db, SETTINGS_KEY);
  if (!saved || typeof saved !== 'object') return defaults;
  return { ...defaults, ...saved };
}

const ADMIN_SETTING_KEYS = new Set<keyof RuntimeSettings>([
  'host',
  'port',
  'chunkSizeBytes',
  'maxFileSizeBytes',
  'globalCopyConcurrency',
  'perMediaCopyConcurrency',
  'normalRetries',
  'retryBaseMs',
  'retryMaxMs',
  'backfillRetryMaxMs',
  'verificationConcurrency',
  'diagnosticsDir',
]);

function integer(
  value: unknown,
  name: string,
  min: number,
  max: number,
): number {
  if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < min || value > max) {
    throw Errors.invalid(`${name} 必须是 ${min} 到 ${max} 之间的整数`);
  }
  return value;
}

export function validateRuntimeSettingsPatch(
  current: RuntimeSettings,
  patch: unknown,
): RuntimeSettings {
  if (typeof patch !== 'object' || patch === null || Array.isArray(patch)) {
    throw Errors.invalid('设置必须是 JSON 对象');
  }
  const input = patch as Record<string, unknown>;
  for (const key of Object.keys(input)) {
    if (!ADMIN_SETTING_KEYS.has(key as keyof RuntimeSettings)) {
      throw Errors.invalid(`未知的设置项：${key}`);
    }
  }
  const next: RuntimeSettings = { ...current };
  if ('host' in input) {
    if (typeof input.host !== 'string' || !isIP(input.host.trim())) {
      throw Errors.invalid('监听地址必须是本机可绑定的 IPv4 或 IPv6 地址');
    }
    next.host = input.host.trim();
  }
  if ('port' in input) next.port = integer(input.port, '监听端口', 1, 65535);
  if ('chunkSizeBytes' in input) {
    const chunk = integer(input.chunkSizeBytes, '分片大小', 64 * 1024, 16 * MIB);
    if (chunk % 4096 !== 0) throw Errors.invalid('分片大小必须是 4096 字节的整数倍');
    next.chunkSizeBytes = chunk;
  }
  if ('maxFileSizeBytes' in input) {
    next.maxFileSizeBytes = integer(input.maxFileSizeBytes, '单文件大小上限', MIB, 1024 * GIB);
  }
  if ('globalCopyConcurrency' in input) {
    next.globalCopyConcurrency = integer(input.globalCopyConcurrency, '全局复制并发', 1, 32);
  }
  if ('perMediaCopyConcurrency' in input) {
    next.perMediaCopyConcurrency = integer(input.perMediaCopyConcurrency, '单媒体复制并发', 1, 16);
  }
  if (next.perMediaCopyConcurrency > next.globalCopyConcurrency) {
    throw Errors.invalid('单媒体复制并发不能大于全局复制并发');
  }
  if ('normalRetries' in input) {
    next.normalRetries = integer(input.normalRetries, '普通副本自动重试次数', 0, 20);
  }
  if ('retryBaseMs' in input) {
    next.retryBaseMs = integer(input.retryBaseMs, '重试基础退避毫秒数', 10, 60_000);
  }
  if ('retryMaxMs' in input) {
    next.retryMaxMs = integer(input.retryMaxMs, '普通重试最大退避毫秒数', 10, 600_000);
  }
  if (next.retryMaxMs < next.retryBaseMs) {
    throw Errors.invalid('普通重试最大退避不能小于基础退避');
  }
  if ('backfillRetryMaxMs' in input) {
    next.backfillRetryMaxMs = integer(input.backfillRetryMaxMs, '补齐重试最大退避毫秒数', 10, 3_600_000);
  }
  if (next.backfillRetryMaxMs < next.retryBaseMs) {
    throw Errors.invalid('补齐重试最大退避不能小于基础退避');
  }
  if ('verificationConcurrency' in input) {
    next.verificationConcurrency = integer(input.verificationConcurrency, '复核并发', 1, 8);
  }
  if ('diagnosticsDir' in input) {
    if (
      typeof input.diagnosticsDir !== 'string' ||
      input.diagnosticsDir.length === 0 ||
      input.diagnosticsDir.length > 1024 ||
      input.diagnosticsDir.includes('\u0000') ||
      !isAbsolute(input.diagnosticsDir)
    ) {
      throw Errors.invalid('技术诊断日志目录必须是绝对路径（最长 1024 字符）');
    }
    next.diagnosticsDir = resolve(input.diagnosticsDir);
  }
  return next;
}

export function saveRuntimeSettings(
  db: DatabaseSync,
  previous: RuntimeSettings,
  next: RuntimeSettings,
  now: number,
): void {
  setSetting(db, SETTINGS_KEY, next, now);
  // Only fields that require a process restart are returned to the admin UI.
  void previous;
}

export function settingsRequireRestart(previous: RuntimeSettings, next: RuntimeSettings): boolean {
  return (
    previous.host !== next.host ||
    previous.port !== next.port ||
    previous.diagnosticsDir !== next.diagnosticsDir
  );
}

export function ensureBackfillControl(db: DatabaseSync, now: number): void {
  sqlRun(
    db,
    'INSERT OR IGNORE INTO backfill_controls(id, enabled, start_at, invalidated_start_at, updated_at) VALUES (1, 0, NULL, NULL, ?)',
    now,
  );
}
