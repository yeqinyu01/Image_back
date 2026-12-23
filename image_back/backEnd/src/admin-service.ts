import { closeSync, mkdirSync, openSync, unlinkSync, writeSync } from 'node:fs';
import { realpath } from 'node:fs/promises';
import { join, resolve } from 'node:path';
import type { DatabaseSync } from 'node:sqlite';
import { setTimeout as delay } from 'node:timers/promises';
import type { BackupService, TargetRow } from './backup-service.js';
import type { Clock } from './clock.js';
import type { Diagnostic } from './diagnostics.js';
import { Errors } from './errors.js';
import {
  constantTimeHexEqual,
  constantTimeStringEqual,
  generateSetupCode,
  hashClientToken,
  hashPassword,
  randomId,
  randomToken,
  validateAdminPassword,
  verifyPassword,
  type PasswordRecord,
} from './security.js';
import {
  readRuntimeSettings,
  saveRuntimeSettings,
  settingsRequireRestart,
  validateRuntimeSettingsPatch,
  type RuntimeSettings,
} from './settings.js';
import { getSetting, setSetting, sqlAll, sqlGet, sqlRun } from './sql.js';
import {
  canonicalizeExistingDirectory,
  comparablePath,
  pathsOverlap,
  probeTarget,
} from './target-fs.js';
import type {
  AdminTargetDto,
  BackfillDto,
  TargetHealth,
} from './types.js';

const ADMIN_SESSION_MS = 12 * 60 * 60 * 1000;
const ADMIN_PASSWORD_KEY = 'admin_password';
const CLIENT_TOKEN_KEY = 'client_token_sha256';

export interface AdminSessionInfo {
  tokenHash: string;
  csrfToken: string;
  createdAt: number;
  expiresAt: number;
}

export interface AdminLoginSuccess {
  token: string;
  csrfToken: string;
  expiresAt: number;
  configuredNow: boolean;
}

/**
 * Independent administrator and single-client-token authentication. Passwords
 * and tokens are stored only as one-way hashes; raw secrets are returned once
 * on creation/rotation and never written to diagnostics or API overviews.
 */
export class AuthService {
  private setupCode: string | null;
  private readonly failures = new Map<string, { count: number; blockedUntil: number }>();

  constructor(
    private readonly db: DatabaseSync,
    private readonly clock: Clock,
    setupCode: string | undefined,
    private readonly diag: Diagnostic,
  ) {
    this.setupCode = setupCode ?? generateSetupCode();
  }

  /** Only shown once on the console when no admin password exists. */
  getSetupCodeForConsole(): string | null {
    return this.adminConfigured() ? null : this.setupCode;
  }

  adminConfigured(): boolean {
    return !!getSetting<PasswordRecord>(this.db, ADMIN_PASSWORD_KEY);
  }

  clientTokenConfigured(): boolean {
    return typeof getSetting<string>(this.db, CLIENT_TOKEN_KEY) === 'string';
  }

  private sessionFromRow(row: {
    token_hash: string;
    csrf_token: string;
    created_at: number;
    expires_at: number;
  }): AdminSessionInfo {
    return {
      tokenHash: row.token_hash,
      csrfToken: row.csrf_token,
      createdAt: row.created_at,
      expiresAt: row.expires_at,
    };
  }

  private createSession(now: number): { token: string; csrfToken: string; expiresAt: number } {
    const token = randomToken(32);
    const csrfToken = randomToken(24);
    const expiresAt = now + ADMIN_SESSION_MS;
    const tokenHash = hashClientToken(token);
    // Expired sessions are only auth data, never user logs. Cleaning them is
    // unrelated to the permanent backup_logs table.
    sqlRun(this.db, 'DELETE FROM admin_sessions WHERE expires_at <= ?', now);
    sqlRun(
      this.db,
      'INSERT INTO admin_sessions(token_hash, csrf_token, created_at, expires_at) VALUES (?, ?, ?, ?)',
      tokenHash,
      csrfToken,
      now,
      expiresAt,
    );
    return { token, csrfToken, expiresAt };
  }

  getSession(token: string | undefined, now = this.clock.now()): AdminSessionInfo | null {
    if (!token || token.length > 200) return null;
    const tokenHash = hashClientToken(token);
    const row = sqlGet<{
      token_hash: string;
      csrf_token: string;
      created_at: number;
      expires_at: number;
    }>(this.db, 'SELECT * FROM admin_sessions WHERE token_hash = ?', tokenHash);
    if (!row) return null;
    if (row.expires_at <= now) {
      sqlRun(this.db, 'DELETE FROM admin_sessions WHERE token_hash = ?', tokenHash);
      return null;
    }
    return this.sessionFromRow(row);
  }

  logout(token: string | undefined): void {
    if (!token || token.length > 200) return;
    sqlRun(this.db, 'DELETE FROM admin_sessions WHERE token_hash = ?', hashClientToken(token));
  }

  verifyCsrf(session: AdminSessionInfo, provided: string | undefined): boolean {
    return typeof provided === 'string' && constantTimeStringEqual(session.csrfToken, provided);
  }

  private checkRateLimit(ip: string, now: number): void {
    const entry = this.failures.get(ip);
    if (entry && entry.blockedUntil > now) {
      const seconds = Math.max(1, Math.ceil((entry.blockedUntil - now) / 1000));
      throw Errors.rateLimited(`管理员认证尝试次数过多，请 ${seconds} 秒后再试`);
    }
  }

  private recordFailure(ip: string, now: number): void {
    const previous = this.failures.get(ip);
    const count = (previous?.count ?? 0) + 1;
    if (count >= 5) this.failures.set(ip, { count: 0, blockedUntil: now + 30_000 });
    else this.failures.set(ip, { count, blockedUntil: 0 });
  }

  async login(ip: string, rawBody: unknown): Promise<AdminLoginSuccess> {
    const now = this.clock.now();
    this.checkRateLimit(ip, now);
    if (typeof rawBody !== 'object' || rawBody === null || Array.isArray(rawBody)) {
      throw Errors.invalid('登录请求必须是 JSON 对象');
    }
    const body = rawBody as Record<string, unknown>;
    const record = getSetting<PasswordRecord>(this.db, ADMIN_PASSWORD_KEY);
    if (!record) {
      const suppliedCode = typeof body.setupCode === 'string' ? body.setupCode.trim().toUpperCase() : '';
      if (!this.setupCode || !constantTimeStringEqual(this.setupCode.trim().toUpperCase(), suppliedCode)) {
        this.recordFailure(ip, now);
        await delay(250);
        throw Errors.adminUnauthenticated('一次性设置码不正确或已经失效');
      }
      if (!validateAdminPassword(body.password)) {
        throw Errors.invalid('管理员口令长度需为 10 到 128 个字符，不含首尾空白或控制字符');
      }
      const passwordRecord = hashPassword(body.password);
      setSetting(this.db, ADMIN_PASSWORD_KEY, passwordRecord, now);
      this.setupCode = null;
      this.failures.delete(ip);
      const session = this.createSession(now);
      this.diag.info('admin.initialized', {});
      return { ...session, configuredNow: true };
    }
    const password = body.password;
    if (typeof password !== 'string' || password.length === 0 || password.length > 128 || !verifyPassword(password, record)) {
      this.recordFailure(ip, now);
      await delay(250);
      throw Errors.adminUnauthenticated('管理员口令不正确');
    }
    this.failures.delete(ip);
    const session = this.createSession(now);
    this.diag.info('admin.login', {});
    return { ...session, configuredNow: false };
  }

  changePassword(session: AdminSessionInfo, rawBody: unknown, now = this.clock.now()): void {
    if (typeof rawBody !== 'object' || rawBody === null || Array.isArray(rawBody)) {
      throw Errors.invalid('修改口令请求必须是 JSON 对象');
    }
    const body = rawBody as Record<string, unknown>;
    const record = getSetting<PasswordRecord>(this.db, ADMIN_PASSWORD_KEY);
    if (!record || typeof body.currentPassword !== 'string' || !verifyPassword(body.currentPassword, record)) {
      throw Errors.adminUnauthenticated('当前管理员口令不正确');
    }
    if (!validateAdminPassword(body.newPassword)) {
      throw Errors.invalid('新管理员口令长度需为 10 到 128 个字符，不含首尾空白或控制字符');
    }
    setSetting(this.db, ADMIN_PASSWORD_KEY, hashPassword(body.newPassword), now);
    sqlRun(this.db, 'DELETE FROM admin_sessions WHERE token_hash <> ?', session.tokenHash);
    this.diag.info('admin.password_changed', { keptCurrentSession: true });
  }

  rotateClientToken(now = this.clock.now()): { token: string; rotatedAt: number } {
    const token = randomToken(32);
    setSetting(this.db, CLIENT_TOKEN_KEY, hashClientToken(token), now);
    this.diag.info('client_token.rotated', {});
    return { token, rotatedAt: now };
  }

  verifyClientAuthorization(header: string | undefined): boolean {
    if (typeof header !== 'string') return false;
    const match = /^Bearer[ \t]+([^\s]+)[ \t]*$/i.exec(header);
    if (!match) return false;
    const stored = getSetting<string>(this.db, CLIENT_TOKEN_KEY);
    if (typeof stored !== 'string') return false;
    return constantTimeHexEqual(hashClientToken(match[1]!), stored);
  }
}

export interface ActiveServerInfo {
  host: string;
  port: number;
  diagnosticsDir: string;
}

function targetRowToDto(row: TargetRow): AdminTargetDto {
  const health: TargetHealth | null =
    row.last_checked_at === null
      ? null
      : {
          ok: row.last_health_ok === 1,
          message: row.last_health_message,
          checkedAt: row.last_checked_at,
          freeBytes: row.last_free_bytes,
        };
  return {
    id: row.id,
    displayName: row.display_name,
    path: row.path,
    enabled: row.enabled === 1,
    removedAt: row.removed_at,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
    health,
  };
}

function simpleTargetInput(raw: unknown): Record<string, unknown> {
  if (typeof raw !== 'object' || raw === null || Array.isArray(raw)) {
    throw Errors.invalid('请求必须是 JSON 对象');
  }
  return raw as Record<string, unknown>;
}

function checkedDisplayName(value: unknown): string {
  if (typeof value !== 'string') throw Errors.invalid('目录显示名必须是字符串');
  const trimmed = value.trim();
  if (trimmed.length === 0 || trimmed.length > 80 || /[\u0000-\u001f\u007f]/.test(trimmed)) {
    throw Errors.invalid('目录显示名需为 1 到 80 个可显示字符');
  }
  return trimmed;
}

export class AdminService {
  constructor(
    private readonly db: DatabaseSync,
    private readonly clock: Clock,
    private readonly dataDir: string,
    private readonly auth: AuthService,
    private readonly backup: BackupService,
    private readonly diag: Diagnostic,
    readonly activeServer: ActiveServerInfo,
  ) {}

  getSessionStatus(token: string | undefined): {
    authenticated: boolean;
    setupRequired: boolean;
    csrfToken?: string;
    expiresAt?: number;
  } {
    const session = this.auth.getSession(token, this.clock.now());
    return {
      authenticated: !!session,
      setupRequired: !this.auth.adminConfigured(),
      ...(session ? { csrfToken: session.csrfToken, expiresAt: session.expiresAt } : {}),
    };
  }

  async login(ip: string, rawBody: unknown): Promise<AdminLoginSuccess> {
    return this.auth.login(ip, rawBody);
  }

  logout(token: string | undefined): void {
    this.auth.logout(token);
  }

  private settingsInfo(saved: RuntimeSettings): {
    settings: RuntimeSettings;
    restartRequired: boolean;
    active: ActiveServerInfo;
  } {
    return {
      settings: saved,
      restartRequired: settingsRequireRestart(
        { ...saved, ...this.activeServer },
        saved,
      ),
      active: { ...this.activeServer },
    };
  }

  getSettingsInfo(): {
    settings: RuntimeSettings;
    restartRequired: boolean;
    active: ActiveServerInfo;
  } {
    return this.settingsInfo(readRuntimeSettings(this.db, this.dataDir));
  }

  updateSettings(rawBody: unknown): {
    settings: RuntimeSettings;
    restartRequired: boolean;
    active: ActiveServerInfo;
  } {
    const now = this.clock.now();
    const current = readRuntimeSettings(this.db, this.dataDir);
    const next = validateRuntimeSettingsPatch(current, rawBody);
    if (next.diagnosticsDir !== current.diagnosticsDir) {
      this.ensureWritableDiagnosticsDirectory(next.diagnosticsDir);
    }
    saveRuntimeSettings(this.db, current, next, now);
    this.diag.info('admin.settings_saved', {
      hostChanged: current.host !== next.host,
      portChanged: current.port !== next.port,
      diagnosticsDirChanged: current.diagnosticsDir !== next.diagnosticsDir,
      chunkSizeBytes: next.chunkSizeBytes,
      globalCopyConcurrency: next.globalCopyConcurrency,
      maxFileSizeBytes: next.maxFileSizeBytes,
    });
    this.backup.wake();
    return this.settingsInfo(next);
  }

  /** Validate only the directory that will receive developer diagnostics. */
  private ensureWritableDiagnosticsDirectory(directory: string): void {
    let probe = '';
    let fd: number | null = null;
    try {
      mkdirSync(directory, { recursive: true });
      probe = join(directory, `.imageback-write-probe-${process.pid}-${Date.now()}`);
      fd = openSync(probe, 'wx', 0o600);
      writeSync(fd, 'image-back diagnostics write probe\n');
      closeSync(fd);
      fd = null;
      unlinkSync(probe);
      probe = '';
    } catch {
      if (fd !== null) {
        try {
          closeSync(fd);
        } catch {
          // ignore cleanup error
        }
      }
      if (probe) {
        try {
          unlinkSync(probe);
        } catch {
          // ignore cleanup error
        }
      }
      throw Errors.invalid('技术诊断日志目录不可创建或不可写，请检查路径与权限');
    }
  }

  private async probeAndStore(row: TargetRow): Promise<AdminTargetDto> {
    const result = await probeTarget(row.canonical_path);
    const checkedAt = this.clock.now();
    sqlRun(
      this.db,
      `UPDATE backup_targets SET last_checked_at = ?, last_health_ok = ?, last_health_message = ?,
         last_free_bytes = ? WHERE id = ?`,
      checkedAt,
      result.ok ? 1 : 0,
      result.message,
      result.freeBytes,
      row.id,
    );
    const fresh = this.backup.targetById(row.id) ?? row;
    return targetRowToDto(fresh);
  }

  async listTargets(options: { includeRemoved?: boolean; probe?: boolean } = {}): Promise<AdminTargetDto[]> {
    const rows = sqlAll<TargetRow>(
      this.db,
      options.includeRemoved
        ? 'SELECT * FROM backup_targets ORDER BY created_at ASC, rowid ASC'
        : 'SELECT * FROM backup_targets WHERE removed_at IS NULL ORDER BY created_at ASC, rowid ASC',
    );
    if (options.probe === false) return rows.map(targetRowToDto);
    return Promise.all(rows.map((row) => (row.removed_at === null ? this.probeAndStore(row) : Promise.resolve(targetRowToDto(row)))));
  }

  private async dataRealPath(): Promise<string> {
    try {
      return await realpath(this.dataDir);
    } catch {
      return resolve(this.dataDir);
    }
  }

  private checkPathConflicts(canonical: string, dataReal: string, ignoreId?: string): void {
    if (pathsOverlap(canonical, dataReal)) {
      throw Errors.invalid('备份根目录不能与后端数据目录相同、包含或被包含');
    }
    const live = sqlAll<TargetRow>(
      this.db,
      'SELECT * FROM backup_targets WHERE removed_at IS NULL',
    );
    for (const row of live) {
      if (ignoreId && row.id === ignoreId) continue;
      if (pathsOverlap(canonical, row.canonical_path)) {
        throw Errors.invalid(`备份根目录不能与其他目录重复、包含或被包含（与「${row.display_name}」重叠）`);
      }
    }
  }

  async addTarget(rawBody: unknown): Promise<AdminTargetDto> {
    const body = simpleTargetInput(rawBody);
    for (const key of Object.keys(body)) {
      if (!['displayName', 'path', 'enabled'].includes(key)) throw Errors.invalid(`未知的目录设置项：${key}`);
    }
    const displayName = checkedDisplayName(body.displayName);
    if (typeof body.path !== 'string') throw Errors.invalid('备份根目录路径必须是字符串');
    const enabled = body.enabled === undefined ? true : body.enabled;
    if (typeof enabled !== 'boolean') throw Errors.invalid('enabled 必须是布尔值');
    const canonical = await canonicalizeExistingDirectory(body.path).catch((error: unknown) => {
      throw Errors.invalid(error instanceof Error ? error.message : '备份根目录无效');
    });
    const dataReal = await this.dataRealPath();
    this.checkPathConflicts(canonical, dataReal);
    const probe = await probeTarget(canonical);
    if (!probe.ok) throw Errors.invalid(`备份根目录未通过校验：${probe.message ?? '不可写或文件系统不支持原子提交'}`);
    const now = this.clock.now();
    const id = randomId();
    const inserted = this.backup.tx.run(() => {
      // Re-check inside the short write transaction against the latest rows.
      this.checkPathConflicts(canonical, dataReal);
      sqlRun(
        this.db,
        `INSERT INTO backup_targets(id, display_name, path, path_key, canonical_path, enabled, removed_at,
           created_at, updated_at, last_checked_at, last_health_ok, last_health_message, last_free_bytes)
         VALUES (?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, 1, NULL, ?)`,
        id,
        displayName,
        canonical,
        comparablePath(canonical),
        canonical,
        enabled ? 1 : 0,
        now,
        now,
        now,
        probe.freeBytes,
      );
      return this.backup.targetById(id)!;
    });
    this.diag.info('target.added', { targetId: id, enabled });
    this.backup.tickBackfill(now);
    this.backup.refreshActiveNormalOperations(now);
    this.backup.wake();
    return targetRowToDto(inserted);
  }

  async updateTarget(id: string, rawBody: unknown): Promise<AdminTargetDto> {
    const body = simpleTargetInput(rawBody);
    for (const key of Object.keys(body)) {
      if (!['displayName', 'enabled'].includes(key)) throw Errors.invalid(`未知的目录设置项：${key}`);
    }
    if (!('displayName' in body) && !('enabled' in body)) throw Errors.invalid('没有可修改的目录设置');
    let displayName: string | undefined;
    if ('displayName' in body) displayName = checkedDisplayName(body.displayName);
    if ('enabled' in body && typeof body.enabled !== 'boolean') throw Errors.invalid('enabled 必须是布尔值');
    const current = this.backup.targetById(id);
    if (!current || current.removed_at !== null) throw Errors.notFound('备份目录不存在');
    const now = this.clock.now();
    const enabling = body.enabled === true && current.enabled === 0;
    if (enabling) {
      const probe = await probeTarget(current.canonical_path);
      if (!probe.ok) throw Errors.invalid(`无法启用该目录：${probe.message ?? '目录不可用'}`);
    }
    this.backup.tx.run(() => {
      const fresh = this.backup.targetById(id);
      if (!fresh || fresh.removed_at !== null) throw Errors.notFound('备份目录不存在');
      if (displayName !== undefined) {
        sqlRun(this.db, 'UPDATE backup_targets SET display_name = ?, updated_at = ? WHERE id = ?', displayName, now, id);
      }
      if ('enabled' in body && body.enabled !== (fresh.enabled === 1)) {
        const enable = body.enabled === true;
        sqlRun(this.db, 'UPDATE backup_targets SET enabled = ?, updated_at = ? WHERE id = ?', enable ? 1 : 0, now, id);
        if (enable) this.backup.onTargetEnabledInTx(id, now);
      }
    });
    this.diag.info('target.updated', {
      targetId: id,
      enabled: body.enabled ?? undefined,
      renamed: displayName !== undefined,
      recheckScheduled: enabling,
    });
    this.backup.tickBackfill(now);
    this.backup.refreshActiveNormalOperations(now);
    this.backup.wake();
    const fresh = this.backup.targetById(id)!;
    return targetRowToDto(fresh);
  }

  removeTarget(id: string): AdminTargetDto {
    const current = this.backup.targetById(id);
    if (!current || current.removed_at !== null) throw Errors.notFound('备份目录不存在');
    const now = this.clock.now();
    this.backup.tx.run(() => {
      sqlRun(
        this.db,
        'UPDATE backup_targets SET enabled = 0, removed_at = ?, updated_at = ? WHERE id = ?',
        now,
        now,
        id,
      );
    });
    this.diag.info('target.removed_config_only', { targetId: id });
    this.backup.tickBackfill(now);
    this.backup.refreshActiveNormalOperations(now);
    this.backup.wake();
    return targetRowToDto(this.backup.targetById(id)!);
  }

  async restoreTarget(id: string): Promise<AdminTargetDto> {
    const current = this.backup.targetById(id);
    if (!current) throw Errors.notFound('备份目录记录不存在');
    if (current.removed_at === null) throw Errors.invalid('该备份目录当前未被移除');
    let canonical: string;
    try {
      canonical = await canonicalizeExistingDirectory(current.canonical_path);
    } catch {
      // The configured absolute path may still point at an existing directory
      // even if the original symlink target changed; only allow exact path.
      canonical = await canonicalizeExistingDirectory(current.path).catch((error: unknown) => {
        throw Errors.invalid(error instanceof Error ? error.message : '备份根目录不存在');
      });
    }
    if (comparablePath(canonical) !== comparablePath(current.canonical_path)) {
      throw Errors.invalid('备份根目录的真实路径已变化，不能静默恢复；请新增正确目录');
    }
    this.checkPathConflicts(canonical, await this.dataRealPath(), id);
    const probe = await probeTarget(canonical);
    if (!probe.ok) throw Errors.invalid(`无法恢复该目录：${probe.message ?? '目录不可用'}`);
    const now = this.clock.now();
    this.backup.tx.run(() => {
      sqlRun(
        this.db,
        'UPDATE backup_targets SET removed_at = NULL, enabled = 0, updated_at = ? WHERE id = ?',
        now,
        id,
      );
    });
    this.diag.info('target.restored_disabled', { targetId: id });
    return targetRowToDto(this.backup.targetById(id)!);
  }

  async probeTargetById(id: string): Promise<AdminTargetDto> {
    const row = this.backup.targetById(id);
    if (!row || row.removed_at !== null) throw Errors.notFound('备份目录不存在');
    return this.probeAndStore(row);
  }

  rotateClientToken(): { token: string; rotatedAt: number } {
    return this.auth.rotateClientToken(this.clock.now());
  }

  changePassword(session: AdminSessionInfo, rawBody: unknown): void {
    this.auth.changePassword(session, rawBody, this.clock.now());
  }

  cancelBackfill(): BackfillDto {
    return this.backup.cancelBackfillByAdmin();
  }

  dismissBackfillDoubtful(mediaId: string): BackfillDto {
    return this.backup.dismissBackfillDoubtful(mediaId);
  }

  getBackfill(): BackfillDto {
    this.backup.tickBackfill(this.clock.now());
    return this.backup.getBackfill();
  }

  async overview(): Promise<Record<string, unknown>> {
    const now = this.clock.now();
    this.backup.tickBackfill(now);
    const targets = await this.listTargets({ includeRemoved: false, probe: true });
    const replicaCounts = sqlAll<{ state: string; n: number }>(
      this.db,
      'SELECT state, COUNT(*) AS n FROM replicas GROUP BY state',
    );
    const replicas: Record<string, number> = { PENDING: 0, COPYING: 0, VERIFIED: 0, FAILED: 0 };
    for (const row of replicaCounts) replicas[row.state] = row.n;
    const operations = sqlAll<{ state: string; n: number }>(
      this.db,
      'SELECT state, COUNT(*) AS n FROM operations GROUP BY state',
    );
    const operationCounts: Record<string, number> = { OPEN: 0, RUNNING: 0, COMPLETED: 0, PARTIAL: 0, FAILED: 0, CANCELLED: 0 };
    for (const row of operations) operationCounts[row.state] = row.n;
    const count = (sql: string): number => sqlGet<{ n: number }>(this.db, sql)?.n ?? 0;
    return {
      version: '1.0.0',
      apiVersion: 1,
      ready: true,
      now,
      clientTokenConfigured: this.auth.clientTokenConfigured(),
      adminConfigured: this.auth.adminConfigured(),
      server: {
        ...this.activeServer,
        saved: (() => {
          const saved = readRuntimeSettings(this.db, this.dataDir);
          return { host: saved.host, port: saved.port, diagnosticsDir: saved.diagnosticsDir };
        })(),
        restartRequired: settingsRequireRestart(
          { ...readRuntimeSettings(this.db, this.dataDir), ...this.activeServer },
          readRuntimeSettings(this.db, this.dataDir),
        ),
      },
      counts: {
        targetsTotal: count('SELECT COUNT(*) AS n FROM backup_targets WHERE removed_at IS NULL'),
        targetsEnabled: count('SELECT COUNT(*) AS n FROM backup_targets WHERE removed_at IS NULL AND enabled = 1'),
        replicas,
        operations: operationCounts,
        activeOperations: (operationCounts.OPEN ?? 0) + (operationCounts.RUNNING ?? 0),
        logs: count('SELECT COUNT(*) AS n FROM backup_logs'),
        activeUploads: count("SELECT COUNT(*) AS n FROM upload_sessions WHERE state IN ('OPEN','UPLOADING')"),
        queuedVerifications: count("SELECT COUNT(*) AS n FROM verification_jobs WHERE state IN ('QUEUED','RUNNING')"),
      },
      targets,
      backfill: this.backup.getBackfill(),
      diagnostics: {
        directory: this.activeServer.diagnosticsDir,
        note: '技术诊断与用户备份日志分开保存；删除用户日志不影响诊断，也不影响任何备份。',
      },
    };
  }
}
