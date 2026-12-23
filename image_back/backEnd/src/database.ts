import { mkdirSync } from 'node:fs';
import { dirname } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { albumIdentityKey } from './album-name.js';

interface Migration {
  version: number;
  name: string;
  sql: string;
  run?: (db: DatabaseSync) => void;
}

const ALBUM_NAME_TABLES = ['media', 'operations', 'operation_items', 'upload_sessions'] as const;

/**
 * v1 treated only the exact spelling as one album. Collapse all persisted
 * spellings using the same identity key as new operations. The first observed
 * spelling (by creation time) becomes the stable display name. We refuse to
 * guess when two alias records would become the same album/original-name pair:
 * silently overwriting one of them would violate the no-clobber guarantee.
 */
function migrateAlbumAliasesV2(db: DatabaseSync): void {
  const chosenByKey = new Map<string, { name: string; firstAt: number }>();
  const observedNames = new Set<string>();

  for (const table of ALBUM_NAME_TABLES) {
    const rows = db
      .prepare(`SELECT album_name, MIN(created_at) AS first_at FROM ${table} GROUP BY album_name`)
      .all() as unknown as Array<{ album_name: string; first_at: number }>;
    for (const row of rows) {
      observedNames.add(row.album_name);
      const key = albumIdentityKey(row.album_name);
      const current = chosenByKey.get(key);
      if (
        !current ||
        row.first_at < current.firstAt ||
        (row.first_at === current.firstAt && row.album_name < current.name)
      ) {
        chosenByKey.set(key, { name: row.album_name, firstAt: row.first_at });
      }
    }
  }

  const mediaRows = db
    .prepare('SELECT album_name, original_name FROM media')
    .all() as unknown as Array<{ album_name: string; original_name: string }>;
  const seenObjects = new Set<string>();
  for (const row of mediaRows) {
    const key = `${albumIdentityKey(row.album_name)}\u0000${row.original_name}`;
    if (seenObjects.has(key)) {
      throw new Error(
        '无法安全合并大小写近似的图集：合并后存在重名原始文件。数据库已保持升级前状态，请先备份数据并处理冲突。',
      );
    }
    seenObjects.add(key);
  }

  const now = Date.now();
  const insertAlbum = db.prepare(
    'INSERT INTO albums(album_key, display_name, created_at, updated_at) VALUES (?, ?, ?, ?)',
  );
  for (const [key, chosen] of [...chosenByKey.entries()].sort(([a], [b]) => a.localeCompare(b))) {
    insertAlbum.run(key, chosen.name, chosen.firstAt, now);
  }

  for (const alias of observedNames) {
    const canonical = chosenByKey.get(albumIdentityKey(alias))!.name;
    if (alias === canonical) continue;
    for (const table of ALBUM_NAME_TABLES) {
      db.prepare(`UPDATE ${table} SET album_name = ? WHERE album_name = ?`).run(canonical, alias);
    }
  }
}

export const MIGRATIONS: Migration[] = [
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
  {
    version: 2,
    name: 'album-aliases-merge',
    sql: `
      CREATE TABLE albums (
        album_key TEXT PRIMARY KEY,
        display_name TEXT NOT NULL,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL
      ) STRICT;
    `,
    run: migrateAlbumAliasesV2,
  },
  {
    version: 3,
    name: 'claim-queue-covering-index',
    sql: `
      -- The replication worker repeatedly resolves active work by media.
      -- Covering action/operation lets the correlated demand checks read only
      -- this index instead of probing the operation_items table for every
      -- pending replica. No backup state or user data changes.
      CREATE INDEX operation_items_claim
        ON operation_items(media_id, action, operation_id);
    `,
  },
  {
    version: 4,
    name: 'replica-source-lookup-index',
    sql: `
      -- Reading the few replicas of one media is a point lookup. Without a
      -- stable named index SQLite can prefer scanning every VERIFIED replica
      -- by state; this index keeps source/navigation lookups proportional to
      -- the at-most-three directories of that media.
      CREATE INDEX replicas_source_media
        ON replicas(media_id, target_id, state);
    `,
  },
  {
    version: 5,
    name: 'backfill-doubtful-exclusions',
    sql: `
      -- A user may have removed one photo from the backup targets on purpose.
      -- Remember that decision separately from immutable logs and replica
      -- facts so every later old-file-backfill plan skips that media.
      CREATE TABLE backfill_exclusions (
        media_id TEXT PRIMARY KEY REFERENCES media(id) ON DELETE RESTRICT,
        album_name TEXT NOT NULL,
        original_name TEXT NOT NULL,
        excluded_at INTEGER NOT NULL,
        active INTEGER NOT NULL DEFAULT 1 CHECK (active IN (0, 1)),
        source_operation_id TEXT NOT NULL REFERENCES operations(id) ON DELETE RESTRICT
      ) STRICT;
      CREATE INDEX operation_items_backfill_doubtful
        ON operation_items(operation_id, state, media_id);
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
  try {
    migrate(db);
  } catch (error) {
    db.close();
    throw error;
  }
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
  for (const migration of MIGRATIONS) {
    if (applied.has(migration.version)) continue;
    db.exec('BEGIN IMMEDIATE');
    try {
      db.exec(migration.sql);
      migration.run?.(db);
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
