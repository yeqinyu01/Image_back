import { Writable } from 'node:stream';
import {
  appendFileSync,
  closeSync,
  existsSync,
  mkdirSync,
  openSync,
  renameSync,
  rmSync,
  statSync,
  writeSync,
} from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import pino, { type Logger } from 'pino';

/** Technical diagnostics only. User-facing logs live in `backup_logs`. */
export interface Diagnostic {
  info(event: string, fields?: Record<string, unknown>): void;
  warn(event: string, fields?: Record<string, unknown>): void;
  error(event: string, fields?: Record<string, unknown>): void;
}

export const nullDiagnostic: Diagnostic = {
  info: () => undefined,
  warn: () => undefined,
  error: () => undefined,
};

export function pinoDiagnostic(logger: Logger): Diagnostic {
  const emit = (level: 'info' | 'warn' | 'error', event: string, fields?: Record<string, unknown>) => {
    // Event names are fixed literals chosen by this codebase. Never pass raw
    // request headers, tokens, passwords, request bodies or file bytes here.
    logger[level]({ event, ...(fields ?? {}) }, event);
    // The rotating sink is a plain Writable and pino otherwise keeps recent
    // records buffered until shutdown. A diagnostic line should be available
    // to the administrator immediately after the event it describes.
    try {
      logger.flush();
    } catch {
      // diagnostics are best effort and must never affect backup work
    }
  };
  return {
    info: (event, fields) => emit('info', event, fields),
    warn: (event, fields) => emit('warn', event, fields),
    error: (event, fields) => emit('error', event, fields),
  };
}

/**
 * Small size-rotating JSON-lines sink for developer diagnostics. It is
 * intentionally independent from user logs: deleting a user log never
 * touches these files, and deleting/rotating these files never touches a log.
 */
export class RotatingLogStream extends Writable {
  private readonly file: string;
  private fd: number | null = null;
  private size = 0;

  constructor(
    file: string,
    private readonly maxBytes = 8 * 1024 * 1024,
    private readonly keep = 3,
  ) {
    super();
    this.file = resolve(file);
    mkdirSync(dirname(this.file), { recursive: true });
    if (existsSync(this.file)) this.size = statSync(this.file).size;
    this.fd = openSync(this.file, 'a');
  }

  private rotate(): void {
    if (this.fd !== null) {
      closeSync(this.fd);
      this.fd = null;
    }
    for (let i = this.keep; i >= 1; i--) {
      const from = i === 1 ? this.file : `${this.file}.${i - 1}`;
      const to = `${this.file}.${i}`;
      try {
        if (existsSync(from)) {
          if (i === this.keep) rmSync(to, { force: true });
          renameSync(from, to);
        }
      } catch {
        // A locked diagnostics file must never stop backup work.
      }
    }
    this.fd = openSync(this.file, 'a');
    this.size = 0;
  }

  override _write(chunk: Buffer | string, _encoding: BufferEncoding, callback: (error?: Error | null) => void): void {
    try {
      const bytes = Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk), 'utf8');
      if (this.size > 0 && this.size + bytes.length > this.maxBytes) this.rotate();
      if (this.fd === null) this.fd = openSync(this.file, 'a');
      writeSync(this.fd, bytes);
      this.size += bytes.length;
      callback();
    } catch {
      // Diagnostics being unavailable is not a reason to lose backups.
      callback();
    }
  }

  override _final(callback: (error?: Error | null) => void): void {
    if (this.fd !== null) {
      try {
        closeSync(this.fd);
      } catch {
        // ignore
      }
      this.fd = null;
    }
    callback();
  }
}

export function createFileDiagnostic(directory: string): {
  logger: Logger;
  diag: Diagnostic;
  file: string;
  stream: RotatingLogStream;
} {
  const dir = resolve(directory);
  mkdirSync(dir, { recursive: true });
  const file = join(dir, 'service.log');
  const stream = new RotatingLogStream(file);
  const logger = pino(
    {
      level: process.env.IMAGEBACK_DIAG_LEVEL || 'info',
      base: { service: 'image-back-backend' },
      timestamp: pino.stdTimeFunctions.isoTime,
    },
    stream,
  );
  return { logger, diag: pinoDiagnostic(logger), file, stream };
}

/** Test helper that records diagnostics in memory without persisting secrets. */
export class MemoryDiagnostic implements Diagnostic {
  readonly records: Array<{ level: string; event: string; fields: Record<string, unknown> }> = [];

  info(event: string, fields: Record<string, unknown> = {}): void {
    this.records.push({ level: 'info', event, fields });
  }

  warn(event: string, fields: Record<string, unknown> = {}): void {
    this.records.push({ level: 'warn', event, fields });
  }

  error(event: string, fields: Record<string, unknown> = {}): void {
    this.records.push({ level: 'error', event, fields });
  }
}
