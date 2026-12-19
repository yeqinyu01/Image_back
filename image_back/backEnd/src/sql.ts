import type { DatabaseSync, SQLInputValue } from 'node:sqlite';

export type DbParam = SQLInputValue | undefined;

function clean(params: DbParam[]): SQLInputValue[] {
  return params.map((p) => (p === undefined ? null : p));
}

export function sqlGet<T>(db: DatabaseSync, sql: string, ...params: DbParam[]): T | undefined {
  return db.prepare(sql).get(...clean(params)) as unknown as T | undefined;
}

export function sqlAll<T>(db: DatabaseSync, sql: string, ...params: DbParam[]): T[] {
  return db.prepare(sql).all(...clean(params)) as unknown as T[];
}

export function sqlRun(
  db: DatabaseSync,
  sql: string,
  ...params: DbParam[]
): { changes: number; lastInsertRowid: number } {
  const result = db.prepare(sql).run(...clean(params));
  return { changes: Number(result.changes), lastInsertRowid: Number(result.lastInsertRowid) };
}

/** Synchronous, re-entrant (savepoint-free) transaction wrapper for one event loop. */
export class TransactionRunner {
  private depth = 0;

  constructor(private readonly db: DatabaseSync) {}

  run<T>(fn: () => T): T {
    if (this.depth > 0) return fn();
    this.db.exec('BEGIN IMMEDIATE');
    this.depth++;
    try {
      const result = fn();
      this.db.exec('COMMIT');
      return result;
    } catch (error) {
      try {
        this.db.exec('ROLLBACK');
      } catch {
        // preserve the original failure
      }
      throw error;
    } finally {
      this.depth--;
    }
  }
}

export function getSetting<T>(db: DatabaseSync, key: string): T | undefined {
  const row = sqlGet<{ value_json: string }>(db, 'SELECT value_json FROM settings WHERE key = ?', key);
  if (!row) return undefined;
  try {
    return JSON.parse(row.value_json) as T;
  } catch {
    return undefined;
  }
}

export function setSetting(db: DatabaseSync, key: string, value: unknown, now: number): void {
  sqlRun(
    db,
    `INSERT INTO settings(key, value_json, updated_at) VALUES (?, ?, ?)
     ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json, updated_at = excluded.updated_at`,
    key,
    JSON.stringify(value),
    now,
  );
}
