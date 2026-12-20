import { createHash } from 'node:crypto';
import { mkdir, mkdtemp, readFile, rm, stat, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance, LightMyRequestResponse } from 'fastify';
import type { Clock } from '../src/clock.js';
import { MemoryDiagnostic } from '../src/diagnostics.js';
import { buildApp } from '../src/http.js';
import { createRuntime, type BackendRuntime } from '../src/runtime.js';
import type { RuntimeSettings } from '../src/settings.js';

export const TEST_SETUP_CODE = 'TEST-SETUP-CODE-2026';
export const TEST_ADMIN_PASSWORD = 'correct-horse-battery-staple';

export function sha256(data: Buffer | string): string {
  return createHash('sha256').update(data).digest('hex');
}

export function json(res: LightMyRequestResponse): any {
  try {
    return res.json();
  } catch {
    throw new Error(`response is not JSON (${res.statusCode}): ${res.body.slice(0, 500)}`);
  }
}

export function expectStatus(res: LightMyRequestResponse, status: number): any {
  if (res.statusCode !== status) {
    throw new Error(`expected HTTP ${status}, got ${res.statusCode}: ${res.body.slice(0, 1000)}`);
  }
  return res.body ? json(res) : null;
}

export function errorOf(res: LightMyRequestResponse): { code: string; message: string; retryable: boolean } {
  return json(res).error;
}

export interface TestEnvOptions {
  start?: boolean;
  clock?: Clock;
  initialSettings?: Partial<RuntimeSettings>;
  setupCode?: string;
  adminPassword?: string;
}

/** Full HTTP stack over Fastify inject with real SQLite and real temp directories. */
export class TestEnv {
  readonly diag = new MemoryDiagnostic();
  runtime: BackendRuntime;
  app: FastifyInstance;
  readonly dataDir: string;
  readonly targetsRoot: string;
  readonly cookie: string;
  readonly csrf: string;
  readonly token: string;
  readonly adminPassword: string;
  readonly initialDir: string;
  private readonly clockOption: Clock | undefined;

  private constructor(
    dir: string,
    diag: MemoryDiagnostic,
    runtime: BackendRuntime,
    app: FastifyInstance,
    cookie: string,
    csrf: string,
    token: string,
    adminPassword: string,
    clockOption?: Clock,
  ) {
    this.initialDir = dir;
    this.dataDir = join(dir, 'data');
    this.targetsRoot = join(dir, 'targets');
    this.diag = diag;
    this.runtime = runtime;
    this.app = app;
    this.cookie = cookie;
    this.csrf = csrf;
    this.token = token;
    this.adminPassword = adminPassword;
    this.clockOption = clockOption;
  }

  static async create(options: TestEnvOptions = {}): Promise<TestEnv> {
    const dir = await mkdtemp(join(tmpdir(), 'imageback-test-'));
    await mkdir(join(dir, 'targets'), { recursive: true });
    const diag = new MemoryDiagnostic();
    const runtime = createRuntime({
      dataDir: join(dir, 'data'),
      clock: options.clock,
      diag,
      setupCode: options.setupCode ?? TEST_SETUP_CODE,
      initialSettings: {
        retryBaseMs: 10,
        retryMaxMs: 35,
        backfillRetryMaxMs: 80,
        workerPollMs: 50,
        verificationConcurrency: 1,
        ...options.initialSettings,
      },
    });
    const app = buildApp(runtime);
    await app.ready();
    const password = options.adminPassword ?? TEST_ADMIN_PASSWORD;
    const login = await app.inject({
      method: 'POST',
      url: '/api/v1/admin/session',
      payload: { setupCode: options.setupCode ?? TEST_SETUP_CODE, password },
      headers: { 'content-type': 'application/json' },
    });
    if (login.statusCode !== 200) {
      await app.close();
      await runtime.close();
      throw new Error(`test admin setup failed: ${login.statusCode} ${login.body}`);
    }
    const setCookie = login.headers['set-cookie'];
    const cookieRaw = Array.isArray(setCookie) ? setCookie[0]! : String(setCookie ?? '');
    const cookie = cookieRaw.split(';')[0]!;
    const csrf = json(login).csrfToken as string;
    const rotate = await app.inject({
      method: 'POST',
      url: '/api/v1/admin/client-token/rotate',
      headers: { cookie, 'x-csrf-token': csrf },
    });
    if (rotate.statusCode !== 200) {
      await app.close();
      await runtime.close();
      throw new Error(`test token rotation failed: ${rotate.statusCode} ${rotate.body}`);
    }
    const env = new TestEnv(dir, diag, runtime, app, cookie, csrf, json(rotate).token as string, password, options.clock);
    if (options.start) await env.start();
    return env;
  }

  async start(): Promise<void> {
    await this.runtime.startBackground();
  }

  /** Close both layers without deleting data, then reopen the same SQLite/files. */
  async restart(options: { start?: boolean } = {}): Promise<void> {
    await this.app.close();
    await this.runtime.close();
    const reopened = createRuntime({
      dataDir: this.dataDir,
      clock: this.clockOption,
      diag: this.diag,
      setupCode: 'unused-after-admin-configured',
    });
    const app = buildApp(reopened);
    await app.ready();
    this.runtime = reopened;
    this.app = app;
    if (options.start !== false) await reopened.startBackground();
  }

  async dispose(): Promise<void> {
    try {
      await this.app.close();
    } catch {
      // ignore
    }
    try {
      await this.runtime.close();
    } catch {
      // ignore
    }
    await rm(this.initialDir, { recursive: true, force: true, maxRetries: 8, retryDelay: 30 }).catch(() => undefined);
  }

  async client(
    method: string,
    url: string,
    body?: unknown,
    headers: Record<string, string> = {},
    raw = false,
  ): Promise<LightMyRequestResponse> {
    const h: Record<string, string> = { ...headers };
    if (!Object.keys(h).some((key) => key.toLowerCase() === 'authorization')) {
      h.authorization = `Bearer ${this.token}`;
    }
    if (body !== undefined) {
      if (raw) h['content-type'] = 'application/octet-stream';
      else if (!h['content-type']) h['content-type'] = 'application/json';
    }
    return this.app.inject({ method: method as any, url, headers: h, payload: body as any });
  }

  async admin(
    method: string,
    url: string,
    body?: unknown,
    options: { csrf?: boolean } = {},
  ): Promise<LightMyRequestResponse> {
    const headers: Record<string, string> = { cookie: this.cookie };
    if ((options.csrf ?? method.toUpperCase() !== 'GET') && method.toUpperCase() !== 'GET') {
      headers['x-csrf-token'] = this.csrf;
    }
    if (body !== undefined) headers['content-type'] = 'application/json';
    return this.app.inject({ method: method as any, url, headers, payload: body as any });
  }

  async addTarget(name: string, options: { enabled?: boolean; folder?: string } = {}): Promise<any> {
    const folder = options.folder ?? name.toLowerCase();
    const path = join(this.targetsRoot, folder);
    await mkdir(path, { recursive: true });
    const response = await this.admin('POST', '/api/v1/admin/targets', {
      displayName: name,
      path,
      enabled: options.enabled ?? true,
    });
    return expectStatus(response, 201);
  }

  clientJson(method: string, url: string, body?: unknown): Promise<LightMyRequestResponse> {
    return this.client(method, url, body);
  }
}

export interface MediaInput {
  albumName?: string;
  originalName: string;
  mediaKind?: 'image' | 'video';
  mimeType?: string;
  data: Buffer;
  sha256?: string;
  ordinal?: number;
}

export function operationItem(input: MediaInput, ordinal = input.ordinal ?? 0): any {
  return {
    ordinal,
    albumName: input.albumName ?? 'Camera',
    originalName: input.originalName,
    mediaKind: input.mediaKind ?? 'image',
    mimeType: input.mimeType ?? 'image/jpeg',
    sizeBytes: input.data.length,
    sha256: input.sha256 ?? sha256(input.data),
    dateAdded: 1_797_681_915_000 + ordinal,
    dateModified: 1_797_681_915_000 + ordinal,
  };
}

export async function createOperation(
  env: TestEnv,
  items: MediaInput[],
  options: {
    mode?: 'manual' | 'by_count' | 'retry';
    requestedCount?: number | null;
    key?: string;
    albumName?: string;
  } = {},
): Promise<any> {
  const mode = options.mode ?? 'manual';
  const albumName = options.albumName ?? 'Camera';
  const response = await env.client('POST', '/api/v1/operations', {
    albumName,
    mode,
    requestedCount: mode === 'by_count' ? (options.requestedCount ?? items.length) : null,
    items: items.map((item, index) => operationItem({ ...item, albumName: item.albumName ?? albumName }, index)),
  }, { 'idempotency-key': options.key ?? crypto.randomUUID() });
  return expectStatus(response, 201);
}

export function chunkPlan(data: Buffer, chunkSize: number): Buffer[] {
  const chunks: Buffer[] = [];
  for (let offset = 0; offset < data.length; offset += chunkSize) {
    chunks.push(data.subarray(offset, Math.min(data.length, offset + chunkSize)));
  }
  return chunks;
}

export async function putChunk(
  env: TestEnv,
  uploadId: string,
  seq: number,
  chunk: Buffer,
  sha = sha256(chunk),
): Promise<LightMyRequestResponse> {
  return env.client('PUT', `/api/v1/uploads/${uploadId}/chunks/${seq}`, chunk, {
    'x-chunk-sha256': sha,
  }, true);
}

/** Uploads every chunk and calls complete; returns the final complete response. */
export async function uploadWhole(
  env: TestEnv,
  uploadId: string,
  data: Buffer,
): Promise<LightMyRequestResponse> {
  let nextChunk = 0;
  while (true) {
    const session = expectStatus(await env.client('GET', `/api/v1/uploads/${uploadId}`), 200);
    if (session.receivedBytes >= data.length) break;
    const chunkSize = session.chunkSize as number;
    const offset = session.receivedBytes as number;
    const chunk = data.subarray(offset, Math.min(data.length, offset + chunkSize));
    expectStatus(await putChunk(env, uploadId, session.nextChunk, chunk), 200);
    nextChunk++;
    if (nextChunk > 1000) throw new Error('upload loop did not converge');
  }
  return env.client('POST', `/api/v1/uploads/${uploadId}/complete`, {});
}

export async function waitFor<T>(
  check: () => Promise<T | undefined | null | false> | T | undefined | null | false,
  options: { timeoutMs?: number; intervalMs?: number; label?: string } = {},
): Promise<T> {
  const deadline = Date.now() + (options.timeoutMs ?? 12_000);
  let lastError: unknown;
  while (Date.now() < deadline) {
    try {
      const value = await check();
      if (value) return value;
    } catch (error) {
      lastError = error;
    }
    await new Promise((resolve) => setTimeout(resolve, options.intervalMs ?? 25));
  }
  throw new Error(`waitFor timeout${options.label ? ': ' + options.label : ''}${lastError ? ': ' + String(lastError) : ''}`);
}

export async function getOperation(env: TestEnv, id: string): Promise<any> {
  return expectStatus(await env.client('GET', `/api/v1/operations/${id}`), 200);
}

export async function waitOperation(env: TestEnv, id: string, timeoutMs = 12_000): Promise<any> {
  return waitFor(async () => {
    const op = await getOperation(env, id);
    return ['COMPLETED', 'PARTIAL', 'FAILED', 'CANCELLED'].includes(op.state) ? op : null;
  }, { timeoutMs, label: `operation ${id} terminal` });
}

export async function statusFor(env: TestEnv, input: MediaInput): Promise<any> {
  const item = operationItem(input, 0);
  delete item.ordinal;
  delete item.dateAdded;
  delete item.dateModified;
  return expectStatus(await env.client('POST', '/api/v1/media/status', { items: [item] }), 200).items[0];
}

export async function fileDigest(path: string): Promise<{ size: number; sha256: string }> {
  const data = await readFile(path);
  return { size: data.length, sha256: sha256(data) };
}

export async function fileStats(path: string): Promise<{ ino: number | bigint; mtimeMs: number; size: number }> {
  const s = await stat(path, { bigint: false });
  return { ino: s.ino, mtimeMs: s.mtimeMs, size: s.size };
}

export async function writeTargetFile(path: string, data: Buffer | string): Promise<void> {
  await writeFile(path, data);
}
