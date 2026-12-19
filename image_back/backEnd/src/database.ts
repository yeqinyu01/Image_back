import { mkdirSync } from 'node:fs';
import { dirname } from 'node:path';
import { DatabaseSync } from 'node:sqlite';

interface Migration {
  version: number;
  name: string;
  sql: string;
}

const migrations: Migration[] = [
  {
    version: 1,
    name: 'initial-v1-schema',
    sql: `
      CREATE TABLE settings (
        key TEXT PRIMARY KEY,
        value_json TEXT NOT NULL,
        updated_at INTEGER NOT NULL
      ) STRICT;

      CREATE TABLE admin_sessions (
        token_hash TEXT PRIMARY KEY,
        csrf_token TEXT NOT NULL,
        created_at INTEGER NOT NULL,
        expires_at INTEGER NOT NULL
      ) STRICT;

      CREATE TABLE backup_targets (
        id TEXT PRIMARY KEY,
        display_name TEXT NOT NULL,
        path TEXT NOT NULL,
        path_key TEXT NOT NULL,
        canonical_path TEXT NOT NULL,
        enabled INTEGER NOT NULL DEFAULT 1 CHECK (enabled IN (0, 1)),
        removed_at INTEGER,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        last_checked_at INTEGER,
        last_health_ok INTEGER CHECK (last_health_ok IS NULL OR last_health_ok IN (0, 1)),
        last_health_message TEXT,
        last_free_bytes INTEGER
      ) STRICT;
      CREATE UNIQUE INDEX backup_targets_live_path
        ON backup_targets(path_key) WHERE removed_at IS NULL;
      CREATE INDEX backup_targets_enabled ON backup_targets(enabled, removed_at);

      CREATE TABLE media (
        id TEXT PRIMARY KEY,
        album_name TEXT NOT NULL,
        original_name TEXT NOT NULL,
        media_kind TEXT NOT NULL CHECK (media_kind IN ('image', 'video')),
        mime_type TEXT NOT NULL,
        size_bytes INTEGER NOT NULL CHECK (size_bytes > 0),
        sha256 TEXT NOT NULL CHECK (length(sha256) = 64),
        source_upload_id TEXT,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        UNIQUE (album_name, original_name)
      ) STRICT;

      CREATE TABLE operations (
        id TEXT PRIMARY KEY,
        client_request_id TEXT UNIQUE,
        kind TEXT NOT NULL,
        mode TEXT NOT NULL,
        album_name TEXT NOT NULL,
        requested_count INTEGER,
        state TEXT NOT NULL CHECK (state IN ('OPEN', 'RUNNING', 'COMPLETED', 'PARTIAL', 'FAILED', 'CANCELLED')),
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        finalized_at INTEGER,
        log_generated_at INTEGER,
        hint TEXT
      ) STRICT;
      CREATE INDEX operations_state ON operations(state, updated_at);

      CREATE TABLE operation_items (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        operation_id TEXT NOT NULL REFERENCES operations(id) ON DELETE RESTRICT,
        ordinal INTEGER NOT NULL CHECK (ordinal >= 0),
        album_name TEXT NOT NULL,
        original_name TEXT NOT NULL,
        media_kind TEXT NOT NULL CHECK (media_kind IN ('image', 'video')),
        mime_type TEXT NOT NULL,
        size_bytes INTEGER NOT NULL CHECK (size_bytes > 0),
        sha256 TEXT NOT NULL CHECK (length(sha256) = 64),
        date_added INTEGER,
        date_modified INTEGER,
        media_id TEXT REFERENCES media(id),
        action TEXT NOT NULL CHECK (action IN ('upload', 'reuse', 'conflict', 'noop')),
        state TEXT NOT NULL CHECK (state IN ('WAITING_UPLOAD', 'REPLICATING', 'DONE', 'DOUBTFUL', 'NOOP')),
        hint TEXT,
        error_code TEXT,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        UNIQUE (operation_id, ordinal),
        UNIQUE (operation_id, media_id)
      ) STRICT;
      CREATE INDEX operation_items_operation ON operation_items(operation_id, ordinal);
      CREATE INDEX operation_items_media ON operation_items(media_id);
      CREATE INDEX operation_items_state ON operation_items(state);

      CREATE TABLE upload_sessions (
        id TEXT PRIMARY KEY,
        operation_id TEXT NOT NULL REFERENCES operations(id) ON DELETE RESTRICT,
        operation_item_id INTEGER NOT NULL REFERENCES operation_items(id) ON DELETE RESTRICT,
        album_name TEXT NOT NULL,
        original_name TEXT NOT NULL,
        media_kind TEXT NOT NULL CHECK (media_kind IN ('image', 'video')),
        mime_type TEXT NOT NULL,
        size_bytes INTEGER NOT NULL CHECK (size_bytes > 0),
        expected_sha256 TEXT NOT NULL CHECK (length(expected_sha256) = 64),
        chunk_size INTEGER NOT NULL CHECK (chunk_size > 0),
        received_bytes INTEGER NOT NULL DEFAULT 0 CHECK (received_bytes >= 0),
        next_chunk INTEGER NOT NULL DEFAULT 0 CHECK (next_chunk >= 0),
        state TEXT NOT NULL DEFAULT 'OPEN' CHECK (state IN ('OPEN', 'UPLOADING', 'COMPLETED', 'FAILED')),
        staging_name TEXT NOT NULL UNIQUE,
        last_error_code TEXT,
        last_error_message TEXT,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        completed_at INTEGER
      ) STRICT;
      CREATE INDEX upload_sessions_state ON upload_sessions(state, updated_at);
      CREATE INDEX upload_sessions_item ON upload_sessions(operation_item_id);

      CREATE TABLE upload_chunks (
        upload_id TEXT NOT NULL REFERENCES upload_sessions(id) ON DELETE RESTRICT,
        seq INTEGER NOT NULL CHECK (seq >= 0),
        length INTEGER NOT NULL CHECK (length > 0),
        sha256 TEXT NOT NULL CHECK (length(sha256) = 64),
        received_at INTEGER NOT NULL,
        PRIMARY KEY (upload_id, seq)
      ) STRICT;

      CREATE TABLE replicas (
        media_id TEXT NOT NULL REFERENCES media(id) ON DELETE RESTRICT,
        target_id TEXT NOT NULL REFERENCES backup_targets(id) ON DELETE RESTRICT,
        state TEXT NOT NULL CHECK (state IN ('PENDING', 'COPYING', 'VERIFIED', 'FAILED')),
        attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
        next_attempt_at INTEGER,
        lease_owner TEXT,
        lease_until INTEGER,
        last_error_code TEXT,
        last_error_message TEXT,
        verified_size INTEGER,
        verified_sha256 TEXT,
        verified_at INTEGER,
        verified_by_operation_id TEXT REFERENCES operations(id),
        intent_operation_id TEXT REFERENCES operations(id),
        recheck_required INTEGER NOT NULL DEFAULT 0 CHECK (recheck_required IN (0, 1)),
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        PRIMARY KEY (media_id, target_id)
      ) STRICT;
      CREATE INDEX replicas_due ON replicas(state, next_attempt_at, updated_at);
      CREATE INDEX replicas_target ON replicas(target_id, state);
      CREATE INDEX replicas_verified_by ON replicas(verified_by_operation_id);

      CREATE TABLE backfill_controls (
        id INTEGER PRIMARY KEY CHECK (id = 1),
        enabled INTEGER NOT NULL DEFAULT 0 CHECK (enabled IN (0, 1)),
        start_at INTEGER,
        invalidated_start_at INTEGER,
        updated_at INTEGER NOT NULL
      ) STRICT;

      CREATE TABLE backfill_plans (
        id TEXT PRIMARY KEY,
        operation_id TEXT UNIQUE REFERENCES operations(id) ON DELETE RESTRICT,
        start_at INTEGER NOT NULL,
        state TEXT NOT NULL CHECK (state IN ('SCHEDULED', 'RUNNING', 'COMPLETED', 'CANCELLED')),
        started_at INTEGER,
        finished_at INTEGER,
        attention_message TEXT,
        log_generated_at INTEGER,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL
      ) STRICT;
      CREATE UNIQUE INDEX backfill_plans_one_active
        ON backfill_plans((1)) WHERE state IN ('SCHEDULED', 'RUNNING');
      CREATE INDEX backfill_plans_due ON backfill_plans(state, start_at);

      CREATE TABLE backup_logs (
        id TEXT PRIMARY KEY,
        kind TEXT NOT NULL,
        operation_id TEXT UNIQUE REFERENCES operations(id) ON DELETE RESTRICT,
        created_at INTEGER NOT NULL,
        finalized_at INTEGER,
        success_count INTEGER NOT NULL DEFAULT 0 CHECK (success_count >= 0),
        doubtful_json TEXT NOT NULL DEFAULT '[]',
        notes_json TEXT NOT NULL DEFAULT '[]'
      ) STRICT;
      CREATE INDEX backup_logs_page ON backup_logs(created_at DESC, id DESC);
      CREATE INDEX backup_logs_kind ON backup_logs(kind, created_at DESC);

      CREATE TABLE verification_jobs (
        id TEXT PRIMARY KEY,
        media_id TEXT NOT NULL REFERENCES media(id) ON DELETE RESTRICT,
        state TEXT NOT NULL CHECK (state IN ('QUEUED', 'RUNNING', 'COMPLETED')),
        requested_at INTEGER NOT NULL,
        started_at INTEGER,
        finished_at INTEGER,
        findings_json TEXT NOT NULL DEFAULT '[]',
        log_generated_at INTEGER
      ) STRICT;
      CREATE INDEX verification_jobs_queue ON verification_jobs(state, requested_at);
      CREATE INDEX verification_jobs_media ON verification_jobs(media_id);
    `,
  },
];

export function openDatabase(dbPath: string): DatabaseSync {
  if (dbPath !== ':memory:') mkdirSync(dirname(dbPath), { recursive: true });
  const db = new DatabaseSync(dbPath);
  db.exec('PRAGMA foreign_keys = ON');
  db.exec('PRAGMA busy_timeout = 5000');
  if (dbPath !== ':memory:') db.exec('PRAGMA journal_mode = WAL');
  db.exec('PRAGMA synchronous = FULL');
  migrate(db);
  return db;
}

function migrate(db: DatabaseSync): void {
  db.exec(`CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    name TEXT NOT NULL,
    applied_at INTEGER NOT NULL
  ) STRICT`);
  const appliedRows = db.prepare('SELECT version FROM schema_migrations').all() as Array<{ version: number }>;
  const applied = new Set(appliedRows.map((r) => r.version));
  for (const migration of migrations) {
    if (applied.has(migration.version)) continue;
    db.exec('BEGIN IMMEDIATE');
    try {
      db.exec(migration.sql);
      db.prepare('INSERT INTO schema_migrations(version, name, applied_at) VALUES (?, ?, ?)').run(
        migration.version,
        migration.name,
        Date.now(),
      );
      db.exec('COMMIT');
    } catch (error) {
      try {
        db.exec('ROLLBACK');
      } catch {
        // ignore rollback error
      }
      throw error;
    }
  }
}
