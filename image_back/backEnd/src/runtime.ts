import { mkdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import type { Logger } from 'pino';
import { AdminService, AuthService, type ActiveServerInfo } from './admin-service.js';
import { BackupService } from './backup-service.js';
import type { Clock } from './clock.js';
import { openDatabase } from './database.js';
import {
  createFileDiagnostic,
  type Diagnostic,
  type RotatingLogStream,
} from './diagnostics.js';
import { LibraryService } from './library-service.js';
import { LibraryThumbnailer } from './library-thumbnails.js';
import {
  readRuntimeSettings,
  SETTINGS_KEY,
  type RuntimeSettings,
} from './settings.js';
import { setSetting } from './sql.js';
import { cleanupTargetTemp } from './target-fs.js';
import { ReplicationWorker, VerificationWorker } from './workers.js';

export interface RuntimeOptions {
  dataDir: string;
  clock?: Clock;
  diag?: Diagnostic;
  /** Test/bootstrap only: overrides generated setup code until admin is configured. */
  setupCode?: string;
  hostOverride?: string;
  portOverride?: number;
  /** Trusted bootstrap/test overrides merged before runtime settings are read. */
  initialSettings?: Partial<RuntimeSettings>;
}

export const VERSION = '1.0.0';
export const API_VERSION = 1;

/**
 * Owns one SQLite database, the diagnostic sink, domain services and workers.
 * No global singletons: tests and the CLI each create an isolated instance.
 */
export class BackendRuntime {
  readonly service: BackupService;
  readonly library: LibraryService;
  readonly thumbnails: LibraryThumbnailer;
  readonly auth: AuthService;
  readonly admin: AdminService;
  readonly replication: ReplicationWorker;
  readonly verification: VerificationWorker;
  readonly activeServer: ActiveServerInfo;
  readonly logger: Logger | null;
  private readonly logStream: RotatingLogStream | null;
  private started = false;
  private closed = false;
  private timer: NodeJS.Timeout | null = null;

  constructor(
    readonly dataDir: string,
    readonly clock: Clock,
    readonly diag: Diagnostic,
    readonly db: ReturnType<typeof openDatabase>,
    logger: Logger | null,
    logStream: RotatingLogStream | null,
    setupCode: string | undefined,
    activeServer: ActiveServerInfo,
  ) {
    this.logger = logger;
    this.logStream = logStream;
    this.activeServer = activeServer;
    this.service = new BackupService(db, clock, dataDir, diag);
    this.library = new LibraryService(db, dataDir, diag);
    this.thumbnails = new LibraryThumbnailer(this.library, dataDir, diag);
    this.auth = new AuthService(db, clock, setupCode, diag);
    this.admin = new AdminService(db, clock, dataDir, this.auth, this.service, diag, activeServer);
    this.replication = new ReplicationWorker(this.service, diag);
    this.verification = new VerificationWorker(this.service, diag);
    this.service.onWork = () => {
      this.replication.wake();
      this.verification.wake();
    };
  }

  /**
   * Reconciles durable state and starts timers/workers. Calling it is explicit
   * so tests can sabotage a target or fill an upload before replication starts.
   */
  async startBackground(): Promise<void> {
    if (this.started) return;
    if (this.closed) throw new Error('runtime is closed');
    this.started = true;
    const now = this.clock.now();
    // Incomplete target temp names from a previous process are never counted
    // and are safe to remove before any worker starts. Orphan staging files
    // are intentionally left for explicit admin inspection (pause is durable).
    for (const target of this.service.enabledTargets()) {
      try {
        await cleanupTargetTemp(target.canonical_path);
      } catch {
        // health/worker will surface target availability issues
      }
    }
    try {
      await this.thumbnails.cleanupStaleWork();
    } catch {
      // Derived work files are best-effort cleanup; backup work must continue.
    }
    this.service.recoverSync(now);
    this.service.tickBackfill(now);
    this.replication.start();
    this.verification.start();
    this.timer = setInterval(() => {
      if (this.closed) return;
      try {
        this.service.tickBackfill(this.clock.now());
      } catch (error) {
        this.diag.error('scheduler.tick_failed', {
          error: error instanceof Error ? error.name : 'Error',
        });
      }
    }, Math.max(50, Math.min(250, this.service.settings().workerPollMs)));
    this.timer.unref?.();
    this.service.wake();
  }

  async close(): Promise<void> {
    if (this.closed) return;
    this.closed = true;
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
    this.service.onWork = undefined;
    await this.replication.stop();
    await this.verification.stop();
    // Let queued staging cleanup microtasks run while the DB is still open.
    await new Promise<void>((resolvePromise) => setImmediate(resolvePromise));
    try {
      this.logger?.flush();
      this.logStream?.end();
    } catch {
      // diagnostics must not prevent DB close
    }
    this.db.close();
  }
}

export function createRuntime(options: RuntimeOptions): BackendRuntime {
  const dataDir = resolve(options.dataDir);
  mkdirSync(dataDir, { recursive: true });
  mkdirSync(join(dataDir, 'staging'), { recursive: true });
  const db = openDatabase(join(dataDir, 'app.db'));
  const setupCode = options.setupCode ?? process.env.IMAGEBACK_SETUP_CODE;
  if (options.initialSettings) {
    const current = readRuntimeSettings(db, dataDir);
    const merged = { ...current, ...options.initialSettings };
    setSetting(db, SETTINGS_KEY, merged, options.clock?.now() ?? Date.now());
  }
  const saved = readRuntimeSettings(db, dataDir);
  let diag = options.diag;
  let logger: Logger | null = null;
  let logStream: RotatingLogStream | null = null;
  if (!diag) {
    const created = createFileDiagnostic(saved.diagnosticsDir);
    diag = created.diag;
    logger = created.logger;
    logStream = created.stream;
  }
  const clock = options.clock ?? { now: () => Date.now() };
  const activeServer: ActiveServerInfo = {
    host: options.hostOverride ?? saved.host,
    port: options.portOverride ?? saved.port,
    diagnosticsDir: saved.diagnosticsDir,
  };
  return new BackendRuntime(
    dataDir,
    clock,
    diag,
    db,
    logger,
    logStream,
    setupCode,
    activeServer,
  );
}
