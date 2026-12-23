import { createHash } from 'node:crypto';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { describe, expect, it } from 'vitest';
import { albumIdentityKey } from '../src/album-name.js';
import { MIGRATIONS, openDatabase } from '../src/database.js';

function digest(text: string): string {
  return createHash('sha256').update(text).digest('hex');
}

function seedV1(dbPath: string, conflictingSecondMedia = false): void {
  const db = new DatabaseSync(dbPath);
  try {
    db.exec(`CREATE TABLE schema_migrations (
      version INTEGER PRIMARY KEY,
      name TEXT NOT NULL,
      applied_at INTEGER NOT NULL
    ) STRICT`);
    db.exec(MIGRATIONS[0]!.sql);
    db.prepare('INSERT INTO schema_migrations(version, name, applied_at) VALUES (1, ?, ?)').run(
      MIGRATIONS[0]!.name,
      100,
    );
    const addMedia = db.prepare(
      `INSERT INTO media(id, album_name, original_name, media_kind, mime_type, size_bytes, sha256,
         source_upload_id, created_at, updated_at)
       VALUES (?, ?, ?, 'image', 'image/jpeg', ?, ?, NULL, ?, ?)`,
    );
    addMedia.run('media-lower', 'pictures', 'lower.jpg', 5, digest('lower'), 100, 100);
    addMedia.run(
      'media-upper',
      'Pictures',
      conflictingSecondMedia ? 'lower.jpg' : 'upper.jpg',
      conflictingSecondMedia ? 7 : 5,
      digest(conflictingSecondMedia ? 'different' : 'upper'),
      200,
      200,
    );

    const addOperation = db.prepare(
      `INSERT INTO operations(id, client_request_id, kind, mode, album_name, requested_count, state,
         created_at, updated_at, finalized_at, log_generated_at, hint)
       VALUES (?, NULL, 'manual', 'manual', ?, NULL, ?, ?, ?, NULL, NULL, NULL)`,
    );
    addOperation.run('op-lower', 'pictures', 'COMPLETED', 100, 100);
    addOperation.run('op-upper', 'Pictures', 'FAILED', 200, 200);
    const addItem = db.prepare(
      `INSERT INTO operation_items(operation_id, ordinal, album_name, original_name, media_kind, mime_type,
         size_bytes, sha256, date_added, date_modified, media_id, action, state, hint, error_code,
         created_at, updated_at)
       VALUES (?, 0, ?, ?, 'image', 'image/jpeg', ?, ?, NULL, NULL, ?, 'upload', 'REPLICATING', NULL, NULL, ?, ?)`,
    );
    const lowerItem = Number(addItem.run('op-lower', 'pictures', 'lower.jpg', 5, digest('lower'), 'media-lower', 100, 100).lastInsertRowid);
    const upperItem = Number(addItem.run('op-upper', 'Pictures', 'upper.jpg', 5, digest('upper'), 'media-upper', 200, 200).lastInsertRowid);
    const addUpload = db.prepare(
      `INSERT INTO upload_sessions(id, operation_id, operation_item_id, album_name, original_name,
         media_kind, mime_type, size_bytes, expected_sha256, chunk_size, received_bytes, next_chunk,
         state, staging_name, created_at, updated_at, completed_at)
       VALUES (?, ?, ?, ?, ?, 'image', 'image/jpeg', 5, ?, 4194304, 5, 1, 'COMPLETED', ?, ?, ?, ?)`,
    );
    addUpload.run('up-lower', 'op-lower', lowerItem, 'pictures', 'lower.jpg', digest('lower'), 'up-lower.part', 100, 100, 100);
    addUpload.run('up-upper', 'op-upper', upperItem, 'Pictures', 'upper.jpg', digest('upper'), 'up-upper.part', 200, 200, 200);
  } finally {
    db.close();
  }
}

describe('album identity and v1 alias migration', () => {
  it('folds case and canonical Unicode forms without changing ordinary names', () => {
    expect(albumIdentityKey('Pictures')).toBe(albumIdentityKey('pictures'));
    expect(albumIdentityKey('ÄRZTE')).toBe(albumIdentityKey('ärzte'));
    expect(albumIdentityKey('Straße')).toBe(albumIdentityKey('STRASSE'));
    expect(albumIdentityKey('Cafe\u0301')).toBe(albumIdentityKey('Caf\u00e9'));
    expect(albumIdentityKey('Camera')).not.toBe(albumIdentityKey('Camera 2'));
  });

  it('upgrades v1 alias rows atomically to the earliest spelling and is idempotent on reopen', async () => {
    const dir = await mkdtemp(join(tmpdir(), 'imageback-migration-'));
    const dbPath = join(dir, 'app.db');
    try {
      seedV1(dbPath);
      const db = openDatabase(dbPath);
      try {
        expect(db.prepare('SELECT version, name FROM schema_migrations ORDER BY version').all()).toEqual([
          { version: 1, name: 'initial-v1-schema' },
          { version: 2, name: 'album-aliases-merge' },
          { version: 3, name: 'claim-queue-covering-index' },
          { version: 4, name: 'replica-source-lookup-index' },
          { version: 5, name: 'backfill-doubtful-exclusions' },
        ]);
        expect(
          (db.prepare('PRAGMA index_info(operation_items_claim)').all() as Array<{ name: string }>).map(
            (column) => column.name,
          ),
        ).toEqual(['media_id', 'action', 'operation_id']);
        expect(db.prepare('SELECT album_key, display_name FROM albums').all()).toEqual([
          { album_key: 'pictures', display_name: 'pictures' },
        ]);
        expect(db.prepare('SELECT DISTINCT album_name FROM media').all()).toEqual([
          { album_name: 'pictures' },
        ]);
        expect(db.prepare('SELECT DISTINCT album_name FROM operations').all()).toEqual([
          { album_name: 'pictures' },
        ]);
        expect(db.prepare('SELECT DISTINCT album_name FROM operation_items').all()).toEqual([
          { album_name: 'pictures' },
        ]);
        expect(db.prepare('SELECT DISTINCT album_name FROM upload_sessions').all()).toEqual([
          { album_name: 'pictures' },
        ]);
        expect(db.prepare('PRAGMA foreign_key_check').all()).toEqual([]);
        expect(
          db.prepare("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'backfill_exclusions'").get(),
        ).toEqual({ name: 'backfill_exclusions' });
        expect(
          (db.prepare('PRAGMA index_info(operation_items_backfill_doubtful)').all() as Array<{ name: string }>).map(
            (column) => column.name,
          ),
        ).toEqual(['operation_id', 'state', 'media_id']);
      } finally {
        db.close();
      }
      const reopened = openDatabase(dbPath);
      try {
        expect(reopened.prepare('SELECT COUNT(*) AS n FROM schema_migrations').get()).toEqual({ n: 5 });
        expect(reopened.prepare('SELECT COUNT(*) AS n FROM albums').get()).toEqual({ n: 1 });
        expect(reopened.prepare('SELECT COUNT(*) AS n FROM media').get()).toEqual({ n: 2 });
      } finally {
        reopened.close();
      }
    } finally {
      await rm(dir, { recursive: true, force: true, maxRetries: 8, retryDelay: 30 });
    }
  });

  it('rolls back the upgrade if two aliases would collide on the same original filename', async () => {
    const dir = await mkdtemp(join(tmpdir(), 'imageback-migration-conflict-'));
    const dbPath = join(dir, 'app.db');
    try {
      seedV1(dbPath, true);
      expect(() => openDatabase(dbPath)).toThrow(/无法安全合并大小写近似的图集/);
      const raw = new DatabaseSync(dbPath, { readOnly: true });
      try {
        expect(raw.prepare('SELECT version FROM schema_migrations').all()).toEqual([{ version: 1 }]);
        expect(raw.prepare("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'albums'").all()).toEqual([]);
        expect(raw.prepare('SELECT DISTINCT album_name FROM media ORDER BY album_name').all()).toEqual([
          { album_name: 'Pictures' },
          { album_name: 'pictures' },
        ]);
      } finally {
        raw.close();
      }
    } finally {
      await rm(dir, { recursive: true, force: true, maxRetries: 8, retryDelay: 30 });
    }
  });
});
