#!/usr/bin/env node
/**
 * Local recovery for a forgotten administrator password. Stop the backend,
 * run `npm run admin:reset -- --data-dir <dir>`, then start it again and use
 * the fresh one-time setup code printed on the server console.
 *
 * This removes ONLY: settings.admin_password and admin_sessions. It does not
 * touch client_token_sha256, targets, media, replicas, backfill, user logs,
 * the database schema, diagnostics or any backup file.
 */
import { existsSync } from 'node:fs';
import { resolve, join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';

const here = dirname(fileURLToPath(import.meta.url));
const projectRoot = resolve(here, '..');
let dataDir = process.env.IMAGEBACK_DATA_DIR
  ? resolve(process.env.IMAGEBACK_DATA_DIR)
  : resolve(projectRoot, 'data');
const args = process.argv.slice(2);
for (let i = 0; i < args.length; i++) {
  if (args[i] === '--data-dir') {
    const value = args[++i];
    if (!value) throw new Error('--data-dir requires a path');
    dataDir = resolve(value);
  } else if (args[i] === '--help' || args[i] === '-h') {
    console.log('Usage: npm run admin:reset -- [--data-dir <backend-data-dir>]');
    process.exit(0);
  } else {
    throw new Error(`Unknown argument: ${args[i]}`);
  }
}
const dbPath = join(dataDir, 'app.db');
if (!existsSync(dbPath)) {
  console.error(`Database not found at ${dbPath}. Start the backend once to create it.`);
  process.exit(1);
}
let db;
try {
  db = new DatabaseSync(dbPath);
  db.exec('PRAGMA busy_timeout = 3000');
  db.exec('BEGIN IMMEDIATE');
  try {
    const removedPassword = db.prepare("DELETE FROM settings WHERE key = 'admin_password'").run().changes;
    const removedSessions = db.prepare('DELETE FROM admin_sessions').run().changes;
    db.exec('COMMIT');
    console.log('Administrator credentials cleared (password rows: %d, sessions: %d).', Number(removedPassword), Number(removedSessions));
    console.log('Client token, targets, media, replicas, backfill plans, permanent user logs and all files were NOT changed.');
    console.log('Start the backend again; a new one-time setup code will be printed on its console.');
  } catch (error) {
    try { db.exec('ROLLBACK'); } catch { /* ignore */ }
    throw error;
  }
} catch (error) {
  console.error('Admin reset failed (is the backend still running or locking the database?):', error instanceof Error ? error.message : error);
  process.exitCode = 1;
} finally {
  try { db?.close(); } catch { /* ignore */ }
}
