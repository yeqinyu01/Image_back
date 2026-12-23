import { createHash } from 'node:crypto';
import {
  closeSync,
  existsSync,
  fstatSync,
  fsyncSync,
  mkdirSync,
  openSync,
  readSync,
  rmSync,
  statSync,
  truncateSync,
  writeSync,
} from 'node:fs';
import { rm } from 'node:fs/promises';
import { join } from 'node:path';
import type { DatabaseSync } from 'node:sqlite';
import { albumIdentityKey } from './album-name.js';
import type { Clock } from './clock.js';
import type { Diagnostic } from './diagnostics.js';
import { AppError, Errors } from './errors.js';
import { KeyedMutex } from './mutex.js';
import { randomId, sha256Hex } from './security.js';
import {
  readRuntimeSettings,
  type RuntimeSettings,
} from './settings.js';
import { sqlAll, sqlGet, sqlRun, TransactionRunner, type DbParam } from './sql.js';
import { targetErrorMessage } from './target-fs.js';
import type {
  BackfillDoubtfulDto,
  BackfillDto,
  BackfillPlanDto,
  BatchDeleteResultDto,
  CreateOperationInput,
  DoubtfulDto,
  LogDto,
  LogPageDto,
  MediaStatusDto,
  OperationDto,
  OperationItemDto,
  StatusQueryItem,
  StatusResponse,
  TargetProgressDto,
  UploadSessionDto,
  VerificationDto,
} from './types.js';
import {
  MAX_LOG_BATCH,
  integerPathId,
  validateAlbumName,
  validateCreateOperation,
  validateId,
  validateMediaMetadata,
  validateOriginalName,
  validateStatusRequest,
} from './validation.js';

export type MediaKind = 'image' | 'video';
export type OperationState = 'OPEN' | 'RUNNING' | 'COMPLETED' | 'PARTIAL' | 'FAILED' | 'CANCELLED';
export type ItemState = 'WAITING_UPLOAD' | 'REPLICATING' | 'DONE' | 'DOUBTFUL' | 'NOOP';
export type ItemAction = 'upload' | 'reuse' | 'conflict' | 'noop';
export type ReplicaState = 'PENDING' | 'COPYING' | 'VERIFIED' | 'FAILED';

export interface TargetRow {
  id: string;
  display_name: string;
  path: string;
  path_key: string;
  canonical_path: string;
  enabled: number;
  removed_at: number | null;
  created_at: number;
  updated_at: number;
  last_checked_at: number | null;
  last_health_ok: number | null;
  last_health_message: string | null;
  last_free_bytes: number | null;
}

export interface OperationRow {
  id: string;
  client_request_id: string | null;
  kind: string;
  mode: string;
  album_name: string;
  requested_count: number | null;
  state: OperationState;
  created_at: number;
  updated_at: number;
  finalized_at: number | null;
  log_generated_at: number | null;
  hint: string | null;
}

export interface OperationItemRow {
  id: number;
  operation_id: string;
  ordinal: number;
  album_name: string;
  original_name: string;
  media_kind: MediaKind;
  mime_type: string;
  size_bytes: number;
  sha256: string;
  date_added: number | null;
  date_modified: number | null;
  media_id: string | null;
  action: ItemAction;
  state: ItemState;
  hint: string | null;
  error_code: string | null;
  created_at: number;
  updated_at: number;
}

export interface MediaRow {
  id: string;
  album_name: string;
  original_name: string;
  media_kind: MediaKind;
  mime_type: string;
  size_bytes: number;
  sha256: string;
  source_upload_id: string | null;
  created_at: number;
  updated_at: number;
}

export interface AlbumRow {
  album_key: string;
  display_name: string;
  created_at: number;
  updated_at: number;
}

export interface UploadRow {
  id: string;
  operation_id: string;
  operation_item_id: number;
  album_name: string;
  original_name: string;
  media_kind: MediaKind;
  mime_type: string;
  size_bytes: number;
  expected_sha256: string;
  chunk_size: number;
  received_bytes: number;
  next_chunk: number;
  state: 'OPEN' | 'UPLOADING' | 'COMPLETED' | 'FAILED';
  staging_name: string;
  last_error_code: string | null;
  last_error_message: string | null;
  created_at: number;
  updated_at: number;
  completed_at: number | null;
}

export interface UploadChunkRow {
  upload_id: string;
  seq: number;
  length: number;
  sha256: string;
  received_at: number;
}

export interface ReplicaRow {
  media_id: string;
  target_id: string;
  state: ReplicaState;
  attempts: number;
  next_attempt_at: number | null;
  lease_owner: string | null;
  lease_until: number | null;
  last_error_code: string | null;
  last_error_message: string | null;
  verified_size: number | null;
  verified_sha256: string | null;
  verified_at: number | null;
  verified_by_operation_id: string | null;
  intent_operation_id: string | null;
  recheck_required: number;
  created_at: number;
  updated_at: number;
}

export interface LogRow {
  id: string;
  kind: string;
  operation_id: string | null;
  created_at: number;
  finalized_at: number | null;
  success_count: number;
  doubtful_json: string;
  notes_json: string;
}

export interface BackfillControlRow {
  id: number;
  enabled: number;
  start_at: number | null;
  invalidated_start_at: number | null;
  updated_at: number;
}

export interface BackfillPlanRow {
  id: string;
  operation_id: string | null;
  start_at: number;
  state: 'SCHEDULED' | 'RUNNING' | 'COMPLETED' | 'CANCELLED';
  started_at: number | null;
  finished_at: number | null;
  attention_message: string | null;
  log_generated_at: number | null;
  created_at: number;
  updated_at: number;
}

export interface VerificationRow {
  id: string;
  media_id: string;
  state: 'QUEUED' | 'RUNNING' | 'COMPLETED';
  requested_at: number;
  started_at: number | null;
  finished_at: number | null;
  findings_json: string;
  log_generated_at: number | null;
}

export interface ClaimedReplica {
  media_id: string;
  target_id: string;
  /** Rechecks and active user operations run ahead of library backfill. */
  work_class: 'foreground' | 'backfill';
  attempts: number;
  recheck_required: number;
  intent_operation_id: string | null;
  lease_owner: string;
  // joined, immutable input for the copy
  album_name: string;
  original_name: string;
  media_kind: MediaKind;
  mime_type: string;
  size_bytes: number;
  sha256: string;
  source_upload_id: string | null;
  target_display_name: string;
  target_canonical_path: string;
}

export interface CreateOperationResult {
  operation: OperationDto;
  created: boolean;
}

export interface BackfillUpdateInput {
  enabled: boolean;
  startAt: number | null;
}

export type VerificationCheckClass =
  | 'OK'
  | 'MISSING'
  | 'MISMATCH'
  | 'UNREADABLE'
  | 'NOT_VERIFIED';

export interface VerificationCheck {
  targetId: string;
  displayName: string;
  classification: VerificationCheckClass;
  finding: string | null;
}

type ReplicaMap = Map<string, ReplicaRow[]>;

const TERMINAL_STATES = new Set<OperationState>(['COMPLETED', 'PARTIAL', 'FAILED', 'CANCELLED']);
const STICKY_UPLOAD_FAILURES = new Set(['HASH_MISMATCH', 'NAME_CONTENT_CONFLICT', 'UPLOAD_RECOVERY_FAILED']);

function parseJsonArray<T>(text: string | null | undefined): T[] {
  if (!text) return [];
  try {
    const parsed: unknown = JSON.parse(text);
    return Array.isArray(parsed) ? (parsed as T[]) : [];
  } catch {
    return [];
  }
}

/**
 * Transactional authority for operations, upload ledgers, replicas, backfill
 * and permanent user logs. All SQL here is synchronous and short; file I/O is
 * done asynchronously by workers outside the database transaction.
 */
export class BackupService {
  readonly tx: TransactionRunner;
  readonly stagingDir: string;
  readonly uploadMutex = new KeyedMutex();
  readonly fileMutex = new KeyedMutex();
  onWork: (() => void) | undefined;
  /**
   * The active backfill's item states are maintained incrementally when a
   * replica changes. This in-memory key is only an invalidation hint: after a
   * restart (or a target enable/disable) one full reconciliation rebuilds the
   * persisted item states from the durable replica table.
   */
  private backfillStateKey: string | null = null;
  /** A replica progressed or failed: refresh completion/attention from persisted state. */
  private backfillCheckPending = true;
  /** New media or a lost/revoked replica needs set-based row reconciliation. */
  private backfillReconcilePending = true;
  /** Failure details are expensive to aggregate; refresh only when that set changes. */
  private backfillAttentionDirty = true;

  constructor(
    readonly db: DatabaseSync,
    readonly clock: Clock,
    readonly dataDir: string,
    readonly diag: Diagnostic,
  ) {
    this.tx = new TransactionRunner(db);
    this.stagingDir = join(dataDir, 'staging');
    mkdirSync(this.stagingDir, { recursive: true });
  }

  settings(): RuntimeSettings {
    return readRuntimeSettings(this.db, this.dataDir);
  }

  private now(): number {
    return this.clock.now();
  }

  enabledTargets(): TargetRow[] {
    return sqlAll<TargetRow>(
      this.db,
      'SELECT * FROM backup_targets WHERE enabled = 1 AND removed_at IS NULL ORDER BY created_at ASC, rowid ASC',
    );
  }

  private allLiveTargets(): TargetRow[] {
    return sqlAll<TargetRow>(
      this.db,
      'SELECT * FROM backup_targets WHERE removed_at IS NULL ORDER BY created_at ASC, rowid ASC',
    );
  }

  targetById(id: string): TargetRow | undefined {
    return sqlGet<TargetRow>(this.db, 'SELECT * FROM backup_targets WHERE id = ?', id);
  }

  mediaById(id: string): MediaRow | undefined {
    return sqlGet<MediaRow>(this.db, 'SELECT * FROM media WHERE id = ?', id);
  }

  private albumByKey(key: string): AlbumRow | undefined {
    return sqlGet<AlbumRow>(this.db, 'SELECT * FROM albums WHERE album_key = ?', key);
  }

  /**
   * Returns the one stored spelling for an album identity. Read paths never
   * create an album; only createOperation registers a new identity.
   */
  private canonicalAlbumName(albumName: string): string {
    return this.albumByKey(albumIdentityKey(albumName))?.display_name ?? albumName;
  }

  private resolveAlbumForWrite(albumName: string, now: number): string {
    const key = albumIdentityKey(albumName);
    const existing = this.albumByKey(key);
    if (existing) return existing.display_name;
    sqlRun(
      this.db,
      'INSERT INTO albums(album_key, display_name, created_at, updated_at) VALUES (?, ?, ?, ?)',
      key,
      albumName,
      now,
      now,
    );
    return albumName;
  }

  private mediaByObject(albumName: string, originalName: string): MediaRow | undefined {
    const canonicalAlbumName = this.canonicalAlbumName(albumName);
    return sqlGet<MediaRow>(
      this.db,
      'SELECT * FROM media WHERE album_name = ? AND original_name = ?',
      canonicalAlbumName,
      originalName,
    );
  }

  private operationRow(id: string): OperationRow | undefined {
    return sqlGet<OperationRow>(this.db, 'SELECT * FROM operations WHERE id = ?', id);
  }

  private itemRows(operationId: string): OperationItemRow[] {
    return sqlAll<OperationItemRow>(
      this.db,
      'SELECT * FROM operation_items WHERE operation_id = ? ORDER BY ordinal ASC',
      operationId,
    );
  }

  replica(mediaId: string, targetId: string): ReplicaRow | undefined {
    return sqlGet<ReplicaRow>(
      this.db,
      'SELECT * FROM replicas WHERE media_id = ? AND target_id = ?',
      mediaId,
      targetId,
    );
  }

  private replicasByMedia(mediaIds: string[]): ReplicaMap {
    const result: ReplicaMap = new Map();
    for (let start = 0; start < mediaIds.length; start += 400) {
      const batch = mediaIds.slice(start, start + 400);
      if (batch.length === 0) continue;
      const placeholders = batch.map(() => '?').join(',');
      const rows = sqlAll<ReplicaRow>(
        this.db,
        `SELECT * FROM replicas WHERE media_id IN (${placeholders})`,
        ...batch,
      );
      for (const row of rows) {
        const list = result.get(row.media_id);
        if (list) list.push(row);
        else result.set(row.media_id, [row]);
      }
    }
    return result;
  }

  private uploadRow(id: string): UploadRow | undefined {
    return sqlGet<UploadRow>(this.db, 'SELECT * FROM upload_sessions WHERE id = ?', id);
  }

  private latestUploadForItem(itemId: number): UploadRow | undefined {
    return sqlGet<UploadRow>(
      this.db,
      'SELECT * FROM upload_sessions WHERE operation_item_id = ? ORDER BY created_at DESC, id DESC LIMIT 1',
      itemId,
    );
  }

  stagingPath(upload: Pick<UploadRow, 'staging_name'>): string {
    // staging_name is generated from a server UUID, never client metadata.
    return join(this.stagingDir, upload.staging_name);
  }

  private stagingExistsFor(media: MediaRow | undefined): boolean {
    if (!media?.source_upload_id) return false;
    const upload = this.uploadRow(media.source_upload_id);
    if (!upload || upload.state !== 'COMPLETED') return false;
    try {
      const info = statSync(this.stagingPath(upload));
      return info.isFile() && info.size === media.size_bytes;
    } catch {
      return false;
    }
  }

  // ---------------------------------------------------------------------
  // Status
  // ---------------------------------------------------------------------

  status(rawBody: unknown): StatusResponse {
    const queries = validateStatusRequest(rawBody);
    const enabled = this.enabledTargets();
    const n = enabled.length;
    const now = this.now();
    const result = queries.map((query): MediaStatusDto => {
      const media = this.mediaByObject(query.albumName, query.originalName);
      if (!media) {
        return {
          albumName: query.albumName,
          originalName: query.originalName,
          sizeBytes: query.sizeBytes,
          sha256: query.sha256,
          state: n > 0 ? 'blue' : 'unavailable',
          verifiedCount: 0,
          enabledCount: n,
          lastConfirmedAt: now,
          conflict: false,
          mediaId: null,
          targets: enabled.map((t) => ({
            targetId: t.id,
            displayName: t.display_name,
            state: 'PENDING' as const,
            reason: null,
          })),
        };
      }
      if (media.size_bytes !== query.sizeBytes || media.sha256 !== query.sha256) {
        return {
          albumName: query.albumName,
          originalName: query.originalName,
          sizeBytes: query.sizeBytes,
          sha256: query.sha256,
          state: n > 0 ? 'blue' : 'unavailable',
          verifiedCount: 0,
          enabledCount: n,
          lastConfirmedAt: now,
          conflict: true,
          mediaId: null,
          targets: enabled.map((t) => ({
            targetId: t.id,
            displayName: t.display_name,
            state: 'FAILED' as const,
            reason: '同名文件内容不同，服务器未覆盖；需要管理员处理。',
          })),
        };
      }
      const replicas = this.replicasByMedia([media.id]).get(media.id) ?? [];
      const byTarget = new Map(replicas.map((r) => [r.target_id, r]));
      const enabledReplicas = enabled.map((t) => byTarget.get(t.id)).filter((r): r is ReplicaRow => !!r);
      const verifiedCount = enabledReplicas.filter((r) => r.state === 'VERIFIED').length;
      let lastConfirmedAt: number | null = null;
      if (n > 0) {
        for (const target of enabled) {
          const r = byTarget.get(target.id);
          if (!r) continue;
          const at = r.state === 'VERIFIED' ? (r.verified_at ?? r.updated_at) : r.updated_at;
          if (lastConfirmedAt === null || at > lastConfirmedAt) lastConfirmedAt = at;
        }
        if (lastConfirmedAt === null) lastConfirmedAt = media.updated_at;
      } else {
        lastConfirmedAt = media.updated_at;
      }
      return {
        albumName: query.albumName,
        originalName: query.originalName,
        sizeBytes: query.sizeBytes,
        sha256: query.sha256,
        state: n === 0 ? 'unavailable' : verifiedCount === n ? 'green' : 'blue',
        verifiedCount: n === 0 ? 0 : verifiedCount,
        enabledCount: n,
        lastConfirmedAt,
        conflict: false,
        mediaId: media.id,
        targets: enabled.map((t) => {
          const r = byTarget.get(t.id);
          return {
            targetId: t.id,
            displayName: t.display_name,
            state: r?.state ?? ('PENDING' as const),
            reason: r?.state === 'FAILED' ? (r.last_error_message ?? '该目录尚未写入成功。') : null,
          };
        }),
      };
    });
    return { items: result };
  }

  // ---------------------------------------------------------------------
  // Operation creation and snapshots
  // ---------------------------------------------------------------------

  createOperation(idempotencyKey: string, rawBody: unknown): CreateOperationResult {
    const settings = this.settings();
    const input = validateCreateOperation(rawBody, settings.maxFileSizeBytes, settings.maxOperationItems);
    const result = this.tx.run(() => {
      const existing = sqlGet<OperationRow>(
        this.db,
        'SELECT * FROM operations WHERE client_request_id = ?',
        idempotencyKey,
      );
      if (existing) return { operation: this.buildOperationDto(existing.id), created: false };

      const enabled = this.enabledTargets();
      if (enabled.length === 0) throw Errors.noTargets();
      const now = this.now();
      const albumName = this.resolveAlbumForWrite(input.albumName, now);
      const opId = randomId();
      sqlRun(
        this.db,
        `INSERT INTO operations(id, client_request_id, kind, mode, album_name, requested_count, state,
           created_at, updated_at, finalized_at, log_generated_at, hint)
         VALUES (?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, NULL, NULL, NULL)`,
        opId,
        idempotencyKey,
        input.mode,
        input.mode,
        albumName,
        input.requestedCount,
        now,
        now,
      );
      for (const item of input.items) {
        this.createOperationItem(opId, { ...item, albumName }, enabled, now, settings);
      }
      const op = this.refreshOperationInTx(opId, now);
      this.diag.info('operation.created', {
        operationId: opId,
        kind: op.kind,
        items: input.items.length,
        state: op.state,
      });
      return { operation: this.buildOperationDto(opId), created: true };
    });
    if (result.created) this.queueStagingCleanup([result.operation.id]);
    return result;
  }

  private createOperationItem(
    opId: string,
    input: CreateOperationInput['items'][number],
    enabled: TargetRow[],
    now: number,
    settings: RuntimeSettings,
  ): void {
    const existing = this.mediaByObject(input.albumName, input.originalName);
    let mediaId: string | null = existing?.id ?? null;
    let action: ItemAction = 'upload';
    let state: ItemState = 'WAITING_UPLOAD';
    let hint: string | null = null;
    let errorCode: string | null = null;
    let ensureExistingReplicas = false;

    if (existing) {
      if (existing.size_bytes !== input.sizeBytes || existing.sha256 !== input.sha256) {
        action = 'conflict';
        state = 'DOUBTFUL';
        hint = '同一图集中已有同名但内容不同的文件，服务器未覆盖，需要管理员处理。';
        errorCode = 'NAME_CONTENT_CONFLICT';
      } else {
        const rows = this.replicasByMedia([existing.id]).get(existing.id) ?? [];
        const byTarget = new Map(rows.map((r) => [r.target_id, r]));
        const allVerified = enabled.length > 0 && enabled.every((t) => byTarget.get(t.id)?.state === 'VERIFIED');
        if (allVerified) {
          action = 'noop';
          state = 'NOOP';
        } else if (enabled.some((t) => byTarget.get(t.id)?.state === 'VERIFIED') || this.stagingExistsFor(existing)) {
          action = 'reuse';
          state = 'REPLICATING';
          ensureExistingReplicas = true;
        } else {
          // The media record exists but all verified copies and its staging
          // copy are gone. Let App upload the bytes again; completion will
          // reconcile with the existing object rather than create a duplicate.
          action = 'upload';
          state = 'WAITING_UPLOAD';
        }
      }
    }

    // An explicit normal backup/retry is the user's signal to make this
    // media eligible for old-file backfill again. A fresh upload is cleared
    // only after completeUpload has verified its bytes, not when it starts.
    if (existing && (action === 'reuse' || action === 'noop')) {
      this.clearBackfillExclusion(existing.id);
    }

    const inserted = sqlRun(
      this.db,
      `INSERT INTO operation_items(operation_id, ordinal, album_name, original_name, media_kind, mime_type,
         size_bytes, sha256, date_added, date_modified, media_id, action, state, hint, error_code,
         created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      opId,
      input.ordinal,
      input.albumName,
      input.originalName,
      input.mediaKind,
      input.mimeType,
      input.sizeBytes,
      input.sha256,
      input.dateAdded,
      input.dateModified,
      mediaId,
      action,
      state,
      hint,
      errorCode,
      now,
      now,
    );
    if (existing && ensureExistingReplicas) {
      this.ensureReplicasForOperation(existing, opId, enabled, now);
    }
    if (action === 'upload') {
      const itemId = inserted.lastInsertRowid;
      const uploadId = randomId();
      sqlRun(
        this.db,
        `INSERT INTO upload_sessions(id, operation_id, operation_item_id, album_name, original_name,
           media_kind, mime_type, size_bytes, expected_sha256, chunk_size, received_bytes, next_chunk,
           state, staging_name, created_at, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, 'OPEN', ?, ?, ?)`,
        uploadId,
        opId,
        itemId,
        input.albumName,
        input.originalName,
        input.mediaKind,
        input.mimeType,
        input.sizeBytes,
        input.sha256,
        settings.chunkSizeBytes,
        `${uploadId}.part`,
        now,
        now,
      );
    }
  }

  private operationIsActive(operationId: string | null): boolean {
    if (!operationId) return false;
    const op = this.operationRow(operationId);
    return !!op && (op.state === 'OPEN' || op.state === 'RUNNING');
  }

  /**
   * Ensures rows exist for enabled targets missing a replica, and resets a
   * terminal failure only when no other active operation/backfill owns it.
   */
  private ensureReplicasForOperation(media: MediaRow, opId: string, enabled: TargetRow[], now: number): void {
    for (const target of enabled) {
      const r = this.replica(media.id, target.id);
      if (!r) {
        sqlRun(
          this.db,
          `INSERT INTO replicas(media_id, target_id, state, attempts, next_attempt_at, intent_operation_id,
             recheck_required, created_at, updated_at)
           VALUES (?, ?, 'PENDING', 0, ?, ?, 0, ?, ?)`,
          media.id,
          target.id,
          now,
          opId,
          now,
          now,
        );
        continue;
      }
      if (r.state === 'VERIFIED') continue;
      if (r.state === 'COPYING') {
        if (!this.operationIsActive(r.intent_operation_id)) {
          sqlRun(
            this.db,
            'UPDATE replicas SET intent_operation_id = ?, updated_at = ? WHERE media_id = ? AND target_id = ?',
            opId,
            now,
            media.id,
            target.id,
          );
        }
        continue;
      }
      // PENDING/FAILED rows need a new owner only when the old intent is gone.
      // An active backfill keeps its long retry schedule and attribution.
      if (!this.operationIsActive(r.intent_operation_id)) {
        sqlRun(
          this.db,
          `UPDATE replicas SET state = 'PENDING', attempts = 0, next_attempt_at = ?, lease_owner = NULL,
             lease_until = NULL, last_error_code = NULL, last_error_message = NULL, verified_size = NULL,
             verified_sha256 = NULL, verified_at = NULL, verified_by_operation_id = NULL,
             intent_operation_id = ?, recheck_required = 0, updated_at = ?
           WHERE media_id = ? AND target_id = ?`,
          now,
          opId,
          now,
          media.id,
          target.id,
        );
      }
    }
  }

  getOperation(id: string): OperationDto {
    if (!this.operationRow(id)) throw Errors.notFound('操作不存在');
    return this.buildOperationDto(id);
  }

  private buildOperationDto(opId: string): OperationDto {
    const op = this.operationRow(opId);
    if (!op) throw Errors.notFound('操作不存在');
    const enabled = this.enabledTargets();
    const n = enabled.length;
    const items = this.itemRows(opId);
    const mediaIds = [...new Set(items.map((i) => i.media_id).filter((id): id is string => !!id))];
    const replicasByMedia = this.replicasByMedia(mediaIds);
    const log = sqlGet<{ id: string }>(this.db, 'SELECT id FROM backup_logs WHERE operation_id = ?', opId);
    const itemDtos: OperationItemDto[] = items.map((item) => {
      const linkedMedia = item.media_id ? this.mediaById(item.media_id) : undefined;
      const upload = item.action === 'upload' ? this.latestUploadForItem(item.id) : undefined;
      if (item.action === 'conflict') {
        return {
          ordinal: item.ordinal,
          mediaId: item.media_id,
          action: item.action,
          state: item.state,
          uploadSessionId: null,
          verifiedCount: 0,
          enabledCount: n,
          hint: item.hint,
          errorCode: item.error_code,
          targets: enabled.map((t) => ({
            targetId: t.id,
            displayName: t.display_name,
            state: 'FAILED' as const,
            reason: item.hint,
          })),
        };
      }
      if (item.action === 'upload' && item.state === 'WAITING_UPLOAD') {
        return {
          ordinal: item.ordinal,
          mediaId: item.media_id,
          action: item.action,
          state: item.state,
          uploadSessionId: upload?.id ?? null,
          verifiedCount: 0,
          enabledCount: n,
          hint: item.hint,
          errorCode: item.error_code,
          targets: [],
        };
      }
      if (!linkedMedia) {
        return {
          ordinal: item.ordinal,
          mediaId: item.media_id,
          action: item.action,
          state: item.state,
          uploadSessionId: upload?.id ?? null,
          verifiedCount: 0,
          enabledCount: n,
          hint: item.hint,
          errorCode: item.error_code,
          targets: [],
        };
      }
      const byTarget = new Map((replicasByMedia.get(linkedMedia.id) ?? []).map((r) => [r.target_id, r]));
      const verifiedCount = enabled.filter((t) => byTarget.get(t.id)?.state === 'VERIFIED').length;
      const targets: TargetProgressDto[] = enabled.map((t) => {
        const r = byTarget.get(t.id);
        return {
          targetId: t.id,
          displayName: t.display_name,
          state: r?.state ?? ('PENDING' as const),
          reason: r?.state === 'FAILED' ? (r.last_error_message ?? '该目录尚未写入成功。') : null,
        };
      });
      return {
        ordinal: item.ordinal,
        mediaId: item.media_id,
        action: item.action,
        state: item.state,
        uploadSessionId: item.action === 'upload' ? (upload?.id ?? null) : null,
        verifiedCount: item.state === 'DONE' ? verifiedCount : verifiedCount,
        enabledCount: n,
        hint: item.hint,
        errorCode: item.error_code,
        targets,
      };
    });
    return {
      id: op.id,
      kind: op.kind,
      mode: op.mode,
      albumName: op.album_name,
      state: op.state,
      createdAt: op.created_at,
      updatedAt: op.updated_at,
      finalizedAt: op.finalized_at,
      logId: log?.id ?? null,
      hint: op.hint,
      items: itemDtos,
    };
  }

  // ---------------------------------------------------------------------
  // Operation state recalculation and terminal log
  // ---------------------------------------------------------------------

  refreshOperation(opId: string, now = this.now()): OperationRow {
    const result = this.tx.run(() => this.refreshOperationInTx(opId, now));
    this.queueStagingCleanup([opId]);
    return result;
  }

  /**
   * Recomputes one operation item from the durable replica states. Worker
   * completions call this for the affected media only, instead of reloading a
   * whole 10,000-item operation for every finished file.
   */
  private refreshOperationItemInTx(
    item: OperationItemRow,
    enabled: readonly TargetRow[],
    replicas: readonly ReplicaRow[],
    now: number,
  ): { waiting: boolean; replicating: boolean } {
    const n = enabled.length;
    let newState: ItemState = item.state;
    let hint = item.hint;
    let errorCode = item.error_code;
    if (item.action === 'conflict') {
      newState = 'DOUBTFUL';
      hint = item.hint ?? '同一图集中已有同名但内容不同的文件，服务器未覆盖。';
      errorCode = 'NAME_CONTENT_CONFLICT';
    } else if (item.action === 'noop') {
      newState = 'NOOP';
      hint = null;
      errorCode = null;
    } else if (item.action === 'upload' && item.state === 'WAITING_UPLOAD') {
      return { waiting: true, replicating: false };
    } else if (
      item.action === 'upload' &&
      item.state === 'DOUBTFUL' &&
      item.error_code !== null &&
      STICKY_UPLOAD_FAILURES.has(item.error_code)
    ) {
      // A hash mismatch/conflict/upload-recovery failure is terminal for
      // this new-object upload. Retrying is a new operation/new session.
      return { waiting: false, replicating: false };
    } else if (item.media_id) {
      const byTarget = new Map(replicas.map((r) => [r.target_id, r]));
      const activeReps = enabled.map((t) => byTarget.get(t.id)).filter((r): r is ReplicaRow => !!r);
      const verifiedCount = activeReps.filter((r) => r.state === 'VERIFIED').length;
      if (n === 0) {
        newState = 'DOUBTFUL';
        hint = '当前没有启用的备份目录，无法完成备份；请管理员配置目录后重试。';
        errorCode = 'NO_ENABLED_TARGETS';
      } else if (verifiedCount === n) {
        newState = 'DONE';
        hint = null;
        errorCode = null;
      } else {
        const failedTerminal = activeReps.filter((r) => r.state === 'FAILED' && r.next_attempt_at === null);
        if (failedTerminal.length > 0) {
          newState = 'DOUBTFUL';
          errorCode = failedTerminal[0]?.last_error_code ?? 'TARGET_IO_ERROR';
          hint = `仅完成 ${verifiedCount}/${n} 个目录，${failedTerminal[0]?.last_error_message ?? '有目录未完成'}建议稍后重试。`;
        } else {
          newState = 'REPLICATING';
          errorCode = null;
          const retryingCount = activeReps.filter((r) => r.state === 'FAILED').length;
          hint = retryingCount > 0 ? `仅完成 ${verifiedCount}/${n} 个目录，有目录暂时未写入，正在自动重试。` : null;
        }
      }
    } else {
      newState = 'DOUBTFUL';
      hint = hint ?? '该项尚未建立可复制的媒体记录，请重试任务。';
      errorCode = errorCode ?? 'INTERNAL_ERROR';
    }
    if (newState !== item.state || hint !== item.hint || errorCode !== item.error_code) {
      sqlRun(
        this.db,
        'UPDATE operation_items SET state = ?, hint = ?, error_code = ?, updated_at = ? WHERE id = ?',
        newState,
        hint,
        errorCode,
        now,
        item.id,
      );
      item.state = newState;
      item.hint = hint;
      item.error_code = errorCode;
      item.updated_at = now;
    }
    return {
      waiting: false,
      replicating: newState === 'REPLICATING',
    };
  }

  private refreshOperationInTx(opId: string, now: number): OperationRow {
    let op = this.operationRow(opId);
    if (!op) throw Errors.notFound('操作不存在');
    if (TERMINAL_STATES.has(op.state)) return op;
    const backfill = op.kind === 'backfill';
    const enabled = this.enabledTargets();
    const n = enabled.length;
    const items = this.itemRows(opId);
    const mediaIds = [...new Set(items.map((i) => i.media_id).filter((id): id is string => !!id))];
    const replicasByMedia = this.replicasByMedia(mediaIds);
    let anyWaiting = false;
    let anyReplicating = false;
    for (const item of items) {
      const changed = this.refreshOperationItemInTx(
        item,
        enabled,
        replicasByMedia.get(item.media_id ?? '') ?? [],
        now,
      );
      if (changed.waiting) anyWaiting = true;
      if (changed.replicating) anyReplicating = true;
    }
    if (backfill) {
      if (op.state !== 'RUNNING') {
        sqlRun(this.db, "UPDATE operations SET state = 'RUNNING', updated_at = ? WHERE id = ?", now, opId);
        op = this.operationRow(opId)!;
      }
      return op;
    }
    if (anyWaiting || anyReplicating) {
      const desired: OperationState = anyWaiting ? 'OPEN' : 'RUNNING';
      if (op.state !== desired) {
        sqlRun(this.db, 'UPDATE operations SET state = ?, updated_at = ? WHERE id = ?', desired, now, opId);
        op = this.operationRow(opId)!;
      }
      return op;
    }
    return this.finalizeOperationInTx(op, now, { cancelled: false, extraNotes: [] });
  }

  private itemReplicaContext(opId: string, items: OperationItemRow[], enabled: TargetRow[]): {
    enabledIds: Set<string>;
    replicasByMedia: ReplicaMap;
  } {
    const mediaIds = [...new Set(items.map((i) => i.media_id).filter((id): id is string => !!id))];
    return {
      enabledIds: new Set(enabled.map((t) => t.id)),
      replicasByMedia: this.replicasByMedia(mediaIds),
    };
  }

  /**
   * Terminal transition and permanent log insertion happen in the caller's
   * transaction. `log_generated_at` is never cleared by log deletion, so this
   * method also refuses to create a second log for an operation.
   */
  private finalizeOperationInTx(
    op: OperationRow,
    now: number,
    options: {
      cancelled: boolean;
      extraNotes: string[];
      cancelledNote?: string;
      /** Backfill is settling after ordinary work finished: log failed replicas as exceptions. */
      finalizedWithExceptions?: boolean;
    },
  ): OperationRow {
    const enabled = this.enabledTargets();
    const targetNameById = new Map(enabled.map((target) => [target.id, target.display_name]));
    const items = this.itemRows(op.id);
    const { replicasByMedia, enabledIds } = this.itemReplicaContext(op.id, items, enabled);
    let successCount = 0;
    const doubtful: DoubtfulDto[] = [];
    const notes: string[] = [];
    let noopCount = 0;
    let conflictCount = 0;
    let nonNoopDone = 0;
    let partialCopies = 0;

    for (const item of items) {
      if (options.cancelled && item.state !== 'DONE' && item.state !== 'NOOP' && item.action !== 'conflict') {
        const cancelHint = options.cancelledNote ?? '旧文件补齐已关闭，该项尚未补齐。';
        sqlRun(
          this.db,
          "UPDATE operation_items SET state = 'DOUBTFUL', hint = ?, error_code = 'CANCELLED', updated_at = ? WHERE id = ?",
          cancelHint,
          now,
          item.id,
        );
        item.state = 'DOUBTFUL';
        item.hint = cancelHint;
        item.error_code = 'CANCELLED';
      }
      if (item.action === 'noop') {
        noopCount++;
        continue;
      }
      if (item.action === 'conflict') {
        conflictCount++;
        doubtful.push({
          name: item.original_name,
          reason: item.hint ?? '同一图集中已有同名但内容不同的文件，服务器未覆盖。',
        });
        continue;
      }
      const replicas = item.media_id ? (replicasByMedia.get(item.media_id) ?? []) : [];
      const verifiedEnabled = replicas.filter((r) => enabledIds.has(r.target_id) && r.state === 'VERIFIED');
      const complete = item.state === 'DONE' && enabled.length > 0 && verifiedEnabled.length === enabled.length;
      const attributed = verifiedEnabled.some((r) => r.verified_by_operation_id === op.id);
      if (complete && attributed) {
        successCount++;
        nonNoopDone++;
      } else if (complete) {
        nonNoopDone++;
      } else {
        if (verifiedEnabled.length > 0) partialCopies++;
        let reason = item.hint;
        const failedEnabled = replicas.filter(
          (replica) => enabledIds.has(replica.target_id) && replica.state === 'FAILED',
        );
        if (options.finalizedWithExceptions && failedEnabled.length > 0) {
          const details = failedEnabled.map((replica) => {
            const targetName = targetNameById.get(replica.target_id) ?? replica.target_id;
            const message = (replica.last_error_message ?? targetErrorMessage('TARGET_IO_ERROR')).replace(/。$/, '');
            return `${targetName}：${message}`;
          });
          reason =
            `图集「${item.album_name}」；已校验 ${verifiedEnabled.length}/${enabled.length} 个目录；` +
            `未完成目录：${details.join('；')}。`;
          const errorCode = failedEnabled[0]?.last_error_code ?? 'TARGET_IO_ERROR';
          sqlRun(
            this.db,
            "UPDATE operation_items SET state = 'DOUBTFUL', hint = ?, error_code = ?, updated_at = ? WHERE id = ?",
            reason,
            errorCode,
            now,
            item.id,
          );
          item.state = 'DOUBTFUL';
          item.hint = reason;
          item.error_code = errorCode;
          item.updated_at = now;
        } else if (!reason) {
          const k = verifiedEnabled.length;
          reason =
            enabled.length > 0
              ? `仅完成 ${k}/${enabled.length} 个目录，建议稍后重试。`
              : '当前没有启用的备份目录，无法完成备份。';
        }
        doubtful.push({ name: item.original_name, reason });
      }
    }

    if (op.mode === 'by_count') {
      notes.push(`按数量 ${op.requested_count ?? items.length} 发起，本次实际处理 ${items.length} 项。`);
    } else if (op.mode === 'retry') {
      notes.push(`手动重试：仅处理未完成项，共 ${items.length} 项。`);
    }
    if (noopCount > 0) notes.push(`${noopCount} 项已全部校验，无需重复写入。`);
    if (conflictCount > 0) notes.push('存在同名但内容不同的文件，服务器拒绝覆盖，未改动已有文件。');
    if (nonNoopDone > 0 && successCount === 0 && !options.cancelled) {
      notes.push('本次处理期间相关副本已由其他任务完成校验，本次未新增写入。');
    }
    if (!options.cancelled && doubtful.length > 0) {
      if (options.finalizedWithExceptions) {
        notes.push(`有 ${doubtful.length} 项补齐异常未完成，已列入“有疑惑”；本轮已结束，不会继续自动重试。`);
      } else {
        notes.push(`有 ${doubtful.length} 项未全部校验，可根据原因稍后重试。`);
      }
    }
    for (const note of options.extraNotes) notes.push(note);

    let finalState: OperationState;
    let hint: string | null;
    if (options.cancelled) {
      finalState = 'CANCELLED';
      hint = '旧文件补齐已停止，详见日志。';
    } else if (doubtful.length > 0) {
      finalState = successCount > 0 || partialCopies > 0 ? 'PARTIAL' : 'FAILED';
      hint = finalState === 'PARTIAL' ? '部分媒体未完成，详见日志。' : '本次没有媒体全部备份成功，详见日志。';
    } else {
      finalState = 'COMPLETED';
      hint = null;
    }
    if (op.log_generated_at === null) {
      const logId = randomId();
      sqlRun(
        this.db,
        `INSERT INTO backup_logs(id, kind, operation_id, created_at, finalized_at, success_count,
           doubtful_json, notes_json)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
        logId,
        op.kind,
        op.id,
        op.created_at,
        now,
        successCount,
        JSON.stringify(doubtful),
        JSON.stringify(notes),
      );
      sqlRun(this.db, 'UPDATE operations SET log_generated_at = ? WHERE id = ?', now, op.id);
    }
    sqlRun(
      this.db,
      'UPDATE operations SET state = ?, hint = ?, updated_at = ?, finalized_at = ? WHERE id = ?',
      finalState,
      hint,
      now,
      now,
      op.id,
    );
    const updated = this.operationRow(op.id)!;
    this.diag.info('operation.terminal', {
      operationId: op.id,
      kind: op.kind,
      state: finalState,
      successCount,
      doubtfulCount: doubtful.length,
    });
    // Worker-driven transitions can reach the terminal state without going
    // through the public refreshOperation() wrapper. Queue cleanup here,
    // inside the finalizing transaction: the microtask runs only after the
    // outer transaction commits, and re-checks terminal state/VERIFIED facts
    // before deleting any staging file.
    this.queueStagingCleanup([op.id]);
    return updated;
  }

  private queueStagingCleanup(opIds: string[]): void {
    for (const opId of opIds) {
      queueMicrotask(() => {
        void this.cleanupStagingForTerminalOperation(opId).catch(() => undefined);
      });
    }
  }

  async cleanupStagingForTerminalOperation(opId: string): Promise<void> {
    const op = this.operationRow(opId);
    if (!op || !TERMINAL_STATES.has(op.state)) return;
    const rows = sqlAll<{ media_id: string; source_upload_id: string; staging_name: string }>(
      this.db,
      `SELECT DISTINCT m.id AS media_id, m.source_upload_id, u.staging_name
       FROM operation_items oi
       JOIN media m ON m.id = oi.media_id
       JOIN upload_sessions u ON u.id = m.source_upload_id
       WHERE oi.operation_id = ? AND m.source_upload_id IS NOT NULL
         AND EXISTS (SELECT 1 FROM replicas r WHERE r.media_id = m.id AND r.state = 'VERIFIED')`,
      opId,
    );
    for (const row of rows) {
      try {
        await rm(join(this.stagingDir, row.staging_name), { force: true });
        sqlRun(
          this.db,
          'UPDATE media SET source_upload_id = NULL, updated_at = ? WHERE id = ? AND source_upload_id = ?',
          this.now(),
          row.media_id,
          row.source_upload_id,
        );
      } catch {
        // Staging cleanup is best effort; it is never a success condition.
      }
    }
  }

  // ---------------------------------------------------------------------
  // Resumable upload sessions
  // ---------------------------------------------------------------------

  wake(): void {
    try {
      this.onWork?.();
    } catch {
      // a worker wake-up is advisory; persisted work is picked up by polling
    }
  }

  /** Admin target/config changes alter enabled counts for active normal tasks. */
  refreshActiveNormalOperations(now = this.now()): void {
    let changed = false;
    this.tx.run(() => {
      const active = sqlAll<OperationRow>(
        this.db,
        "SELECT * FROM operations WHERE state IN ('OPEN','RUNNING') AND kind <> 'backfill' ORDER BY created_at ASC, id ASC",
      );
      for (const op of active) {
        const before = op.state;
        const after = this.refreshOperationInTx(op.id, now);
        if (after.state !== before) changed = true;
      }
    });
    this.backfillCheckPending = true;
    this.tickBackfill(now);
    if (changed) this.wake();
  }

  private uploadDto(row: UploadRow): UploadSessionDto {
    return {
      id: row.id,
      chunkSize: row.chunk_size,
      receivedBytes: row.received_bytes,
      nextChunk: row.next_chunk,
      state: row.state,
    };
  }

  getUpload(id: string): UploadSessionDto {
    const row = this.uploadRow(id);
    if (!row) throw Errors.notFound('上传会话不存在');
    return this.uploadDto(row);
  }

  private uploadTotalChunks(row: Pick<UploadRow, 'size_bytes' | 'chunk_size'>): number {
    return Math.max(1, Math.ceil(row.size_bytes / row.chunk_size));
  }

  private markUploadFailedInTx(
    uploadId: string,
    now: number,
    code: string,
    userMessage: string,
  ): void {
    const upload = this.uploadRow(uploadId);
    if (!upload || upload.state === 'COMPLETED') return;
    sqlRun(
      this.db,
      `UPDATE upload_sessions SET state = 'FAILED', last_error_code = ?, last_error_message = ?, updated_at = ?
       WHERE id = ?`,
      code,
      userMessage,
      now,
      uploadId,
    );
    const item = sqlGet<OperationItemRow>(
      this.db,
      'SELECT * FROM operation_items WHERE id = ?',
      upload.operation_item_id,
    );
    if (item && item.action === 'upload' && item.state === 'WAITING_UPLOAD') {
      sqlRun(
        this.db,
        "UPDATE operation_items SET state = 'DOUBTFUL', hint = ?, error_code = ?, updated_at = ? WHERE id = ?",
        userMessage,
        code,
        now,
        item.id,
      );
    }
    this.refreshOperationInTx(upload.operation_id, now);
  }

  /**
   * Appends one chunk under a per-upload mutex. Bytes are written+fsynced
   * before the ledger row and progress commit. A tail left by a failed commit
   * is truncated back to the committed offset before any later append.
   */
  async putChunk(
    uploadId: string,
    seq: number,
    declaredSha256: string | undefined,
    body: unknown,
  ): Promise<UploadSessionDto> {
    if (typeof declaredSha256 !== 'string' || !/^[0-9a-fA-F]{64}$/.test(declaredSha256)) {
      throw Errors.chunkRejected('X-Chunk-SHA256 必须是 64 位十六进制 SHA-256', 422);
    }
    const claimedHash = declaredSha256.toLowerCase();
    if (!Buffer.isBuffer(body)) {
      throw Errors.chunkRejected('分片请求体必须为 application/octet-stream 原始字节', 422);
    }
    const bytes = body;
    return this.uploadMutex.run(uploadId, async () => {
      const upload = this.uploadRow(uploadId);
      if (!upload) throw Errors.notFound('上传会话不存在');
      const now = this.now();
      if (upload.state === 'COMPLETED' || upload.state === 'FAILED') {
        const old = sqlGet<UploadChunkRow>(
          this.db,
          'SELECT * FROM upload_chunks WHERE upload_id = ? AND seq = ?',
          uploadId,
          seq,
        );
        if (
          upload.state === 'COMPLETED' &&
          old &&
          old.sha256 === claimedHash &&
          old.length === bytes.length &&
          sha256Hex(bytes) === claimedHash
        ) {
          return this.uploadDto(upload);
        }
        throw Errors.uploadStateInvalid(
          upload.state === 'COMPLETED'
            ? '上传会话已经完成，不能继续写入分片'
            : '上传会话已经失败，不能继续写入分片，请重试任务',
        );
      }
      const totalChunks = this.uploadTotalChunks(upload);
      if (!Number.isSafeInteger(seq) || seq < 0 || seq >= totalChunks) {
        throw Errors.chunkRejected('分片序号超出该上传会话的范围', 422);
      }
      const old = sqlGet<UploadChunkRow>(
        this.db,
        'SELECT * FROM upload_chunks WHERE upload_id = ? AND seq = ?',
        uploadId,
        seq,
      );
      if (old) {
        if (
          old.sha256 === claimedHash &&
          old.length === bytes.length &&
          sha256Hex(bytes) === claimedHash
        ) {
          return this.uploadDto(upload);
        }
        throw Errors.chunkRejected('同一分片序号已提交过不同内容，服务器未覆盖已确认分片', 409);
      }
      const expectedLength =
        seq < totalChunks - 1 ? upload.chunk_size : upload.size_bytes - seq * upload.chunk_size;
      if (bytes.length !== expectedLength) {
        throw Errors.chunkRejected(`分片长度不正确，应为 ${expectedLength} 字节`, 422);
      }
      if (sha256Hex(bytes) !== claimedHash) {
        throw Errors.chunkRejected('分片摘要与 X-Chunk-SHA256 不一致，未写入暂存文件', 422);
      }
      if (seq !== upload.next_chunk) {
        throw Errors.chunkRejected('分片序号不连续，请重新读取上传进度后继续', 409);
      }
      const path = this.stagingPath(upload);
      let fd: number | null = null;
      try {
        try {
          fd = openSync(path, 'r+');
        } catch (error) {
          if ((error as NodeJS.ErrnoException).code !== 'ENOENT') throw error;
          fd = openSync(path, 'w+');
        }
        let info = fstatSync(fd);
        if (info.size < upload.received_bytes) {
          closeSync(fd);
          fd = null;
          this.tx.run(() => {
            this.markUploadFailedInTx(
              upload.id,
              now,
              'UPLOAD_RECOVERY_FAILED',
              '服务器恢复时发现上传暂存不完整，本次上传未完成，请重试任务。',
            );
          });
          this.queueStagingCleanup([upload.operation_id]);
          this.wake();
          throw Errors.uploadStateInvalid('上传暂存数据不完整，会话已失效，请重试任务');
        }
        if (info.size > upload.received_bytes) {
          // Bytes from an interrupted append without a committed ledger row
          // are not trusted. Truncate exactly to the committed offset.
          truncateSync(path, upload.received_bytes);
          info = fstatSync(fd);
        }
        let written = 0;
        while (written < bytes.length) {
          const n = writeSync(fd, bytes, written, bytes.length - written, upload.received_bytes + written);
          if (n <= 0) throw new Error('short staging write');
          written += n;
        }
        fsyncSync(fd);
        closeSync(fd);
        fd = null;
      } catch (error) {
        if (fd !== null) {
          try {
            closeSync(fd);
          } catch {
            // ignore
          }
        }
        if (error instanceof AppError) throw error;
        this.diag.error('upload.chunk.io_failed', {
          uploadId,
          seq,
          errno: (error as NodeJS.ErrnoException).code ?? null,
        });
        // The session and ledger remain at their last committed checkpoint;
        // App will GET and retry. A tail, if any, is truncated next time.
        throw Errors.internal('服务器写入上传暂存失败，请稍后重试');
      }
      try {
        const dto = this.tx.run(() => {
          const fresh = this.uploadRow(uploadId);
          if (!fresh || fresh.state !== upload.state || fresh.received_bytes !== upload.received_bytes) {
            throw Errors.uploadStateInvalid('上传会话进度已变化，请重新读取当前进度');
          }
          sqlRun(
            this.db,
            'INSERT INTO upload_chunks(upload_id, seq, length, sha256, received_at) VALUES (?, ?, ?, ?, ?)',
            uploadId,
            seq,
            bytes.length,
            claimedHash,
            now,
          );
          sqlRun(
            this.db,
            `UPDATE upload_sessions SET received_bytes = received_bytes + ?, next_chunk = next_chunk + 1,
               state = 'UPLOADING', updated_at = ? WHERE id = ?`,
            bytes.length,
            now,
            uploadId,
          );
          return this.uploadDto(this.uploadRow(uploadId)!);
        });
        this.diag.info('upload.chunk.committed', {
          uploadId,
          seq,
          receivedBytes: dto.receivedBytes,
          nextChunk: dto.nextChunk,
        });
        return dto;
      } catch (error) {
        // Leave the file for the next request's truncate-to-committed check;
        // the committed ledger and received_bytes were not advanced.
        if (error instanceof AppError) throw error;
        throw Errors.internal('服务器提交分片进度失败，请稍后从当前进度重试');
      }
    });
  }

  private async hashStagingFile(path: string, expectedSize: number): Promise<string> {
    const { createReadStream } = await import('node:fs');
    const hash = createHash('sha256');
    let size = 0;
    const stream = createReadStream(path, { highWaterMark: 1024 * 1024 });
    for await (const chunk of stream) {
      const bytes = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
      hash.update(bytes);
      size += bytes.length;
    }
    if (size !== expectedSize) {
      const error = new Error('staging size mismatch') as NodeJS.ErrnoException;
      error.code = 'STAGING_SIZE_MISMATCH';
      throw error;
    }
    return hash.digest('hex');
  }

  /**
   * Verifies the entire staged object, then idempotently commits media,
   * session and replica intents in one transaction. A hash mismatch never
   * creates media/replicas. Repeated success returns 2xx without duplicating.
   */
  async completeUpload(uploadId: string): Promise<UploadSessionDto> {
    return this.uploadMutex.run(uploadId, async () => {
      let upload = this.uploadRow(uploadId);
      if (!upload) throw Errors.notFound('上传会话不存在');
      if (upload.state === 'COMPLETED') return this.uploadDto(upload);
      if (upload.state === 'FAILED') {
        if (upload.last_error_code === 'HASH_MISMATCH') throw Errors.hashMismatch();
        if (upload.last_error_code === 'NAME_CONTENT_CONFLICT') {
          throw Errors.conflict(upload.last_error_message ?? undefined);
        }
        throw Errors.uploadStateInvalid('上传会话已经失败，请重试任务');
      }
      const totalChunks = this.uploadTotalChunks(upload);
      if (upload.next_chunk !== totalChunks || upload.received_bytes !== upload.size_bytes) {
        throw Errors.uploadStateInvalid('上传尚未完成，请继续发送剩余分片后再提交');
      }
      const now = this.now();
      const path = this.stagingPath(upload);
      try {
        const info = statSync(path);
        if (!info.isFile() || info.size !== upload.size_bytes) throw Object.assign(new Error('bad staging'), { code: 'STAGING_SIZE_MISMATCH' });
        upload = { ...upload };
      } catch (error) {
        this.tx.run(() => {
          this.markUploadFailedInTx(
            uploadId,
            now,
            'UPLOAD_RECOVERY_FAILED',
            '服务器恢复时发现上传暂存不完整，本次上传未完成，请重试任务。',
          );
        });
        this.queueStagingCleanup([upload.operation_id]);
        this.wake();
        throw Errors.uploadStateInvalid('上传暂存数据不完整，请重试任务');
      }
      let digest: string;
      try {
        digest = await this.hashStagingFile(path, upload.size_bytes);
      } catch (error) {
        if ((error as NodeJS.ErrnoException).code === 'STAGING_SIZE_MISMATCH') {
          this.tx.run(() => {
            this.markUploadFailedInTx(
              uploadId,
              now,
              'UPLOAD_RECOVERY_FAILED',
              '服务器恢复时发现上传暂存不完整，本次上传未完成，请重试任务。',
            );
          });
          await rm(path, { force: true }).catch(() => undefined);
          this.queueStagingCleanup([upload.operation_id]);
          this.wake();
          throw Errors.uploadStateInvalid('上传暂存数据不完整，请重试任务');
        }
        this.diag.error('upload.complete.hash_io_failed', {
          uploadId,
          errno: (error as NodeJS.ErrnoException).code ?? null,
        });
        throw Errors.internal('服务器校验上传文件时读取失败，请稍后重试提交');
      }
      if (digest !== upload.expected_sha256) {
        this.tx.run(() => {
          this.markUploadFailedInTx(
            uploadId,
            now,
            'HASH_MISMATCH',
            '原文件与声明的大小或摘要不一致，本次未写入备份。',
          );
        });
        await rm(path, { force: true }).catch(() => undefined);
        this.queueStagingCleanup([upload.operation_id]);
        this.wake();
        this.diag.warn('upload.complete.hash_mismatch', { uploadId, operationId: upload.operation_id });
        throw Errors.hashMismatch();
      }

      let conflict = false;
      const committed = this.tx.run(() => {
        const fresh = this.uploadRow(uploadId);
        if (!fresh) throw Errors.notFound('上传会话不存在');
        if (fresh.state === 'COMPLETED') return this.uploadDto(fresh);
        if (fresh.state === 'FAILED') {
          if (fresh.last_error_code === 'HASH_MISMATCH') throw Errors.hashMismatch();
          throw Errors.uploadStateInvalid('上传会话状态已变化，请重新读取');
        }
        const enabled = this.enabledTargets();
        const item = sqlGet<OperationItemRow>(
          this.db,
          'SELECT * FROM operation_items WHERE id = ?',
          fresh.operation_item_id,
        )!;
        const existing = this.mediaByObject(fresh.album_name, fresh.original_name);
        if (existing && (existing.size_bytes !== fresh.size_bytes || existing.sha256 !== fresh.expected_sha256)) {
          const msg = '同一图集中已有同名但内容不同的文件，服务器未覆盖。';
          sqlRun(
            this.db,
            `UPDATE upload_sessions SET state = 'FAILED', last_error_code = 'NAME_CONTENT_CONFLICT',
               last_error_message = ?, updated_at = ? WHERE id = ?`,
            msg,
            now,
            uploadId,
          );
          sqlRun(
            this.db,
            `UPDATE operation_items SET media_id = ?, action = 'conflict', state = 'DOUBTFUL', hint = ?,
               error_code = 'NAME_CONTENT_CONFLICT', updated_at = ? WHERE id = ?`,
            existing.id,
            msg,
            now,
            item.id,
          );
          this.refreshOperationInTx(fresh.operation_id, now);
          conflict = true;
          return this.uploadDto(this.uploadRow(uploadId)!);
        }
        let media: MediaRow;
        if (existing) {
          sqlRun(
            this.db,
            'UPDATE media SET source_upload_id = ?, updated_at = ? WHERE id = ?',
            fresh.id,
            now,
            existing.id,
          );
          media = this.mediaById(existing.id)!;
        } else {
          const mediaId = randomId();
          sqlRun(
            this.db,
            `INSERT INTO media(id, album_name, original_name, media_kind, mime_type, size_bytes, sha256,
               source_upload_id, created_at, updated_at)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
            mediaId,
            fresh.album_name,
            fresh.original_name,
            fresh.media_kind,
            fresh.mime_type,
            fresh.size_bytes,
            fresh.expected_sha256,
            fresh.id,
            now,
            now,
          );
          media = this.mediaById(mediaId)!;
        }
        sqlRun(
          this.db,
          `UPDATE upload_sessions SET state = 'COMPLETED', received_bytes = size_bytes, next_chunk = ?,
             completed_at = ?, updated_at = ?, last_error_code = NULL, last_error_message = NULL WHERE id = ?`,
          totalChunks,
          now,
          now,
          uploadId,
        );
        this.clearBackfillExclusion(media.id);
        sqlRun(
          this.db,
          `UPDATE operation_items SET media_id = ?, state = 'REPLICATING', hint = NULL, error_code = NULL,
             updated_at = ? WHERE id = ?`,
          media.id,
          now,
          item.id,
        );
        this.ensureReplicasForOperation(media, fresh.operation_id, enabled, now);
        this.refreshOperationInTx(fresh.operation_id, now);
        this.diag.info('upload.complete.committed', {
          uploadId,
          operationId: fresh.operation_id,
          mediaId: media.id,
        });
        return this.uploadDto(this.uploadRow(uploadId)!);
      });
      if (conflict) {
        await rm(path, { force: true }).catch(() => undefined);
        this.queueStagingCleanup([upload.operation_id]);
        this.wake();
        throw Errors.conflict('同一图集中已有同名但内容不同的文件，服务器未覆盖。');
      }
      this.queueStagingCleanup([upload.operation_id]);
      this.wake();
      // A new media row may need a backfill item if its normal task does not
      // finish all targets. Reconcile once, on the next scheduler turn.
      this.backfillCheckPending = true;
      this.backfillReconcilePending = true;
      return committed;
    });
  }

  // ---------------------------------------------------------------------
  // Permanent user-visible logs
  // ---------------------------------------------------------------------

  private logDto(row: LogRow): LogDto {
    return {
      id: row.id,
      kind: row.kind,
      createdAt: row.created_at,
      finalizedAt: row.finalized_at,
      successCount: row.success_count,
      doubtful: parseJsonArray<DoubtfulDto>(row.doubtful_json),
      notes: parseJsonArray<string>(row.notes_json),
    };
  }

  private encodeCursor(row: LogRow): string {
    return Buffer.from(JSON.stringify({ v: 1, t: row.created_at, id: row.id }), 'utf8').toString('base64url');
  }

  private decodeCursor(cursor: string): { createdAt: number; id: string } {
    if (typeof cursor !== 'string' || cursor.length === 0 || cursor.length > 512 || !/^[A-Za-z0-9_-]+$/.test(cursor)) {
      throw Errors.invalid('分页游标无效');
    }
    try {
      const parsed = JSON.parse(Buffer.from(cursor, 'base64url').toString('utf8')) as {
        v?: number;
        t?: number;
        id?: string;
      };
      if (
        parsed.v !== 1 ||
        typeof parsed.t !== 'number' ||
        !Number.isSafeInteger(parsed.t) ||
        parsed.t < 0 ||
        typeof parsed.id !== 'string' ||
        !/^[A-Za-z0-9_-]{1,100}$/.test(parsed.id)
      ) {
        throw new Error('bad cursor');
      }
      return { createdAt: parsed.t, id: parsed.id };
    } catch {
      throw Errors.invalid('分页游标无效');
    }
  }

  /**
   * Keyset pagination `(created_at DESC, id DESC)`. The cursor references the
   * last row boundary rather than an offset, so deleting or inserting logs
   * cannot shift and skip older entries.
   */
  listLogs(limit: number, cursor?: string): LogPageDto {
    let rows: LogRow[];
    if (cursor && cursor.length > 0) {
      const boundary = this.decodeCursor(cursor);
      rows = sqlAll<LogRow>(
        this.db,
        `SELECT * FROM backup_logs
         WHERE created_at < ? OR (created_at = ? AND id < ?)
         ORDER BY created_at DESC, id DESC LIMIT ?`,
        boundary.createdAt,
        boundary.createdAt,
        boundary.id,
        limit + 1,
      );
    } else {
      rows = sqlAll<LogRow>(
        this.db,
        'SELECT * FROM backup_logs ORDER BY created_at DESC, id DESC LIMIT ?',
        limit + 1,
      );
    }
    const hasMore = rows.length > limit;
    const page = hasMore ? rows.slice(0, limit) : rows;
    const last = page[page.length - 1];
    return {
      logs: page.map((r) => this.logDto(r)),
      nextCursor: hasMore && last ? this.encodeCursor(last) : null,
    };
  }

  getLog(id: string): LogDto {
    const row = sqlGet<LogRow>(this.db, 'SELECT * FROM backup_logs WHERE id = ?', id);
    if (!row) throw Errors.notFound('日志不存在或已删除');
    return this.logDto(row);
  }

  /**
   * Deletes exactly one backup_logs row. Operations, log_generated_at,
   * replicas, media and files are intentionally untouched.
   */
  deleteLog(id: string): boolean {
    return this.tx.run(() => {
      const result = sqlRun(this.db, 'DELETE FROM backup_logs WHERE id = ?', id);
      return result.changes > 0;
    });
  }

  batchDeleteLogs(rawBody: unknown): BatchDeleteResultDto {
    if (!Array.isArray(rawBody)) throw Errors.invalid('批量删除请求体必须是日志 ID 数组');
    if (rawBody.length > MAX_LOG_BATCH) throw Errors.batchLimit();
    const uniqueIds: string[] = [];
    const seen = new Set<string>();
    for (const value of rawBody) {
      if (typeof value !== 'string' || !/^[A-Za-z0-9_-]{1,100}$/.test(value)) {
        throw Errors.invalid('批量删除数组包含无效的日志 ID');
      }
      if (!seen.has(value)) {
        seen.add(value);
        uniqueIds.push(value);
      }
    }
    return this.tx.run(() => {
      const deletedIds: string[] = [];
      const notFoundIds: string[] = [];
      for (const id of uniqueIds) {
        const result = sqlRun(this.db, 'DELETE FROM backup_logs WHERE id = ?', id);
        if (result.changes > 0) deletedIds.push(id);
        else notFoundIds.push(id);
      }
      return { deletedIds, notFoundIds };
    });
  }

  // ---------------------------------------------------------------------
  // Old-file backfill: persistent control, plans and scheduling
  // ---------------------------------------------------------------------

  private controlRow(): BackfillControlRow {
    let row = sqlGet<BackfillControlRow>(this.db, 'SELECT * FROM backfill_controls WHERE id = 1');
    if (!row) {
      sqlRun(
        this.db,
        'INSERT OR IGNORE INTO backfill_controls(id, enabled, start_at, invalidated_start_at, updated_at) VALUES (1, 0, NULL, NULL, ?)',
        this.now(),
      );
      row = sqlGet<BackfillControlRow>(this.db, 'SELECT * FROM backfill_controls WHERE id = 1')!;
    }
    return row;
  }

  private planDto(row: BackfillPlanRow): BackfillPlanDto {
    return {
      id: row.id,
      state: row.state,
      startAt: row.start_at,
      startedAt: row.started_at,
      finishedAt: row.finished_at,
      attentionMessage: row.attention_message,
    };
  }

  getBackfill(): BackfillDto {
    const control = this.controlRow();
    const plan = this.latestBackfillPlan();
    const lastLog = sqlGet<LogRow>(
      this.db,
      "SELECT * FROM backup_logs WHERE kind = 'backfill' ORDER BY created_at DESC, rowid DESC LIMIT 1",
    );
    return {
      enabled: control.enabled === 1,
      startAt: control.start_at,
      invalidatedStartAt: control.invalidated_start_at,
      updatedAt: control.updated_at,
      plan: plan ? this.planDto(plan) : null,
      lastResult: lastLog ? this.logDto(lastLog) : null,
      doubtful: this.currentBackfillDoubtful(plan),
    };
  }

  private latestBackfillPlan(): BackfillPlanRow | undefined {
    return sqlGet<BackfillPlanRow>(
      this.db,
      `SELECT * FROM backfill_plans
       ORDER BY CASE WHEN state IN ('SCHEDULED','RUNNING') THEN 0 ELSE 1 END, created_at DESC, rowid DESC LIMIT 1`,
    );
  }

  /**
   * Current unfinished items of the latest plan, not archived log copies.
   * Once the media is fully verified again (for example after re-upload), an
   * old plan's item is no longer a live doubt. Excluded media disappear as
   * soon as the user presses Delete.
   */
  private currentBackfillDoubtful(plan: BackfillPlanRow | undefined): BackfillDoubtfulDto[] {
    if (!plan?.operation_id) return [];
    return sqlAll<BackfillDoubtfulDto>(
      this.db,
      `SELECT oi.media_id AS mediaId, oi.album_name AS albumName, oi.original_name AS originalName,
              COALESCE(NULLIF(oi.hint, ''), '该项尚未补齐。') AS reason
       FROM operation_items oi
       WHERE oi.operation_id = ? AND oi.media_id IS NOT NULL
         AND oi.action = 'reuse' AND oi.state = 'DOUBTFUL'
         AND NOT EXISTS (
           SELECT 1 FROM backfill_exclusions x
           WHERE x.media_id = oi.media_id
             AND (x.active = 1 OR x.source_operation_id = oi.operation_id)
         )
         AND EXISTS (
           SELECT 1 FROM backup_targets t
           WHERE t.enabled = 1 AND t.removed_at IS NULL
             AND NOT EXISTS (
               SELECT 1 FROM replicas r
               WHERE r.media_id = oi.media_id AND r.target_id = t.id AND r.state = 'VERIFIED'
             )
         )
       ORDER BY oi.album_name COLLATE NOCASE ASC, oi.original_name COLLATE NOCASE ASC,
                oi.media_id ASC`,
      plan.operation_id,
    );
  }

  private backfillExcluded(mediaId: string): boolean {
    return !!sqlGet<{ x: number }>(
      this.db,
      'SELECT 1 AS x FROM backfill_exclusions WHERE media_id = ? AND active = 1',
      mediaId,
    );
  }

  private clearBackfillExclusion(mediaId: string): boolean {
    const changed = sqlRun(
      this.db,
      'UPDATE backfill_exclusions SET active = 0 WHERE media_id = ? AND active = 1',
      mediaId,
    ).changes > 0;
    if (changed) {
      this.backfillCheckPending = true;
      this.backfillReconcilePending = true;
    }
    return changed;
  }

  /**
   * Delete one actionable backfill doubt. This does not delete files, verified
   * replicas or historical logs: it records that subsequent old-file-backfill
   * plans must never try that media again. A later explicit phone backup /
   * retry deactivates the exclusion, while the old plan's acknowledgement is
   * retained so its historical doubt cannot reappear in the live list.
   */
  dismissBackfillDoubtful(mediaId: string): BackfillDto {
    const now = this.now();
    this.tx.run(() => {
      const alreadyExcluded = this.backfillExcluded(mediaId);
      if (!alreadyExcluded) {
        const plan = this.latestBackfillPlan();
        const media = this.mediaById(mediaId);
        const sourceOperationId = plan?.operation_id;
        const issue = this.currentBackfillDoubtful(plan).find((entry) => entry.mediaId === mediaId);
        if (!issue || !media || !sourceOperationId) {
          throw Errors.notFound('这条补齐疑惑不存在或已处理');
        }
        sqlRun(
          this.db,
          `INSERT INTO backfill_exclusions(media_id, album_name, original_name, excluded_at,
             active, source_operation_id)
           VALUES (?, ?, ?, ?, 1, ?)
           ON CONFLICT(media_id) DO UPDATE SET
             album_name = excluded.album_name,
             original_name = excluded.original_name,
             excluded_at = excluded.excluded_at,
             active = 1,
             source_operation_id = excluded.source_operation_id`,
          mediaId,
          media.album_name,
          media.original_name,
          now,
          sourceOperationId,
        );
        // A running plan must forget the item before its finalizer can turn
        // it into a fresh doubtful log entry. Terminal operations and all
        // historical logs stay untouched.
        for (const activePlan of this.activeBackfillPlans()) {
          if (!activePlan.operation_id) continue;
          const removed = sqlRun(
            this.db,
            `DELETE FROM operation_items
             WHERE operation_id = ? AND media_id = ? AND action = 'reuse'`,
            activePlan.operation_id,
            mediaId,
          ).changes;
          if (removed > 0) this.refreshOperationInTx(activePlan.operation_id, now);
        }
        this.diag.info('backfill.doubtful_dismissed', {
          mediaId,
          planId: plan?.id ?? null,
        });
      }
      this.backfillCheckPending = true;
      this.backfillReconcilePending = true;
      this.backfillAttentionDirty = true;
    });
    this.tickBackfill(now);
    this.wake();
    return this.getBackfill();
  }

  private activeBackfillPlans(): BackfillPlanRow[] {
    return sqlAll<BackfillPlanRow>(
      this.db,
      "SELECT * FROM backfill_plans WHERE state IN ('SCHEDULED','RUNNING') ORDER BY created_at ASC",
    );
  }

  updateBackfill(rawBody: unknown): BackfillDto {
    if (typeof rawBody !== 'object' || rawBody === null || Array.isArray(rawBody)) {
      throw Errors.invalid('补齐设置必须是 JSON 对象');
    }
    const body = rawBody as Record<string, unknown>;
    if (typeof body.enabled !== 'boolean') throw Errors.invalid('enabled 必须是布尔值');
    const enabled = body.enabled;
    let startAt: number | null = null;
    if (body.startAt !== undefined && body.startAt !== null) {
      if (typeof body.startAt !== 'number' || !Number.isSafeInteger(body.startAt) || body.startAt < 0) {
        throw Errors.invalid('startAt 必须是非负整数 UTC 毫秒时间');
      }
      startAt = body.startAt;
    }
    if (enabled && startAt === null) throw Errors.invalid('开启旧文件补齐时必须提供 startAt');
    const now = this.now();
    this.tx.run(() => {
      const control = this.controlRow();
      if (enabled) {
        if (startAt === control.invalidated_start_at) throw Errors.backfillTimeUnchanged();
        const active = this.activeBackfillPlans();
        if (
          control.enabled === 1 &&
          control.start_at === startAt &&
          active.length === 1 &&
          active[0]?.start_at === startAt
        ) {
          return;
        }
        for (const plan of active) {
          this.cancelBackfillPlanInTx(
            plan,
            now,
            '旧文件补齐时间已修改，上一轮未完成部分已停止。',
          );
        }
        const planId = randomId();
        sqlRun(
          this.db,
          `INSERT INTO backfill_plans(id, operation_id, start_at, state, started_at, finished_at,
             attention_message, log_generated_at, created_at, updated_at)
           VALUES (?, NULL, ?, 'SCHEDULED', NULL, NULL, NULL, NULL, ?, ?)`,
          planId,
          startAt!,
          now,
          now,
        );
        sqlRun(
          this.db,
          'UPDATE backfill_controls SET enabled = 1, start_at = ?, updated_at = ? WHERE id = 1',
          startAt,
          now,
        );
        this.diag.info('backfill.scheduled', { planId, startAt });
      } else {
        const active = this.activeBackfillPlans();
        for (const plan of active) {
          this.cancelBackfillPlanInTx(plan, now, '旧文件补齐已由用户关闭，未完成部分已停止。');
        }
        sqlRun(
          this.db,
          'UPDATE backfill_controls SET enabled = 0, start_at = COALESCE(?, start_at), updated_at = ? WHERE id = 1',
          startAt,
          now,
        );
        this.diag.info('backfill.disabled', { cancelledPlans: active.length });
      }
    });
    this.tickBackfill(now);
    return this.getBackfill();
  }

  cancelBackfillByAdmin(now = this.now()): BackfillDto {
    this.tx.run(() => {
      this.controlRow();
      for (const plan of this.activeBackfillPlans()) {
        this.cancelBackfillPlanInTx(plan, now, '旧文件补齐已由管理员取消，未完成部分已停止。');
      }
      sqlRun(this.db, 'UPDATE backfill_controls SET enabled = 0, updated_at = ? WHERE id = 1', now);
    });
    this.wake();
    return this.getBackfill();
  }

  private cancelBackfillPlanInTx(plan: BackfillPlanRow, now: number, note: string): void {
    if (plan.state === 'COMPLETED' || plan.state === 'CANCELLED') return;
    if (plan.state === 'SCHEDULED') {
      sqlRun(
        this.db,
        `UPDATE backfill_plans SET state = 'CANCELLED', finished_at = ?, attention_message = NULL,
           log_generated_at = COALESCE(log_generated_at, ?), updated_at = ? WHERE id = ?`,
        now,
        now,
        now,
        plan.id,
      );
      this.diag.info('backfill.cancelled', { planId: plan.id, stateBefore: 'SCHEDULED' });
      return;
    }
    if (plan.operation_id) {
      const op = this.operationRow(plan.operation_id);
      if (op && !TERMINAL_STATES.has(op.state)) {
        this.refreshOperationInTx(op.id, now);
        const refreshed = this.operationRow(op.id)!;
        if (!TERMINAL_STATES.has(refreshed.state)) {
          this.finalizeOperationInTx(refreshed, now, {
            cancelled: true,
            extraNotes: [note, '已完成的校验副本保留；如需继续补齐，请修改时间后重新开启。'],
            cancelledNote: '旧文件补齐已关闭，该项尚未补齐。',
          });
        }
        this.queueStagingCleanup([op.id]);
      }
    }
    sqlRun(
      this.db,
      `UPDATE backfill_plans SET state = 'CANCELLED', finished_at = ?, attention_message = NULL,
         log_generated_at = COALESCE(log_generated_at, ?), updated_at = ? WHERE id = ?`,
      now,
      now,
      now,
      plan.id,
    );
    this.diag.info('backfill.cancelled', { planId: plan.id, stateBefore: 'RUNNING', operationId: plan.operation_id });
  }

  /**
   * Split the missing (media, enabled target) pairs into replicas that have
   * already failed at least one attempt and replicas still waiting/in flight.
   * A plan may finish with the former as logged exceptions, but only after no
   * ordinary pending/copying work remains.
   */
  private countRemainingForBackfill(): { missing: number; failed: number } {
    const row = sqlGet<{ missing: number; failed: number }>(
      this.db,
      // Per-target counts walk only the covering (target,state) index. The
      // previous due-index plan materialised every VERIFIED row for each
      // completed file; this is ~1ms at the same 12k-replica scale.
      `SELECT (
         (SELECT COUNT(*) FROM media m
          WHERE NOT EXISTS (
            SELECT 1 FROM backfill_exclusions x WHERE x.media_id = m.id AND x.active = 1
          )) *
         (SELECT COUNT(*) FROM backup_targets WHERE enabled = 1 AND removed_at IS NULL)
       ) - COALESCE((
         SELECT SUM(n) FROM (
           SELECT COUNT(*) AS n FROM replicas r INDEXED BY replicas_target
           WHERE r.state = 'VERIFIED'
             AND NOT EXISTS (
               SELECT 1 FROM backfill_exclusions x WHERE x.media_id = r.media_id AND x.active = 1
             )
             AND r.target_id IN (
               SELECT id FROM backup_targets WHERE enabled = 1 AND removed_at IS NULL
             )
           GROUP BY r.target_id
         )
       ), 0) AS missing,
       (
         SELECT COUNT(*) FROM replicas r INDEXED BY replicas_target
         WHERE r.state = 'FAILED' AND r.attempts > 0
           AND NOT EXISTS (
             SELECT 1 FROM backfill_exclusions x WHERE x.media_id = r.media_id AND x.active = 1
           )
           AND r.target_id IN (
             SELECT id FROM backup_targets WHERE enabled = 1 AND removed_at IS NULL
           )
       ) AS failed`,
    );
    return { missing: row?.missing ?? 0, failed: row?.failed ?? 0 };
  }

  /**
   * The plan is ending with exceptions, so backoff only for the backfill is no
   * longer actionable. Leave failures owned by an active normal/retry task
   * alone; their own retry schedule must keep working.
   */
  private stopFailedBackfillRetriesInTx(opId: string, now: number): number {
    return sqlRun(
      this.db,
      `UPDATE replicas SET next_attempt_at = NULL, updated_at = ?
       WHERE state = 'FAILED' AND next_attempt_at IS NOT NULL
         AND EXISTS (
           SELECT 1 FROM operation_items oi
           WHERE oi.operation_id = ? AND oi.media_id = replicas.media_id AND oi.action = 'reuse'
         )
         AND EXISTS (
           SELECT 1 FROM backup_targets t
           WHERE t.id = replicas.target_id AND t.enabled = 1 AND t.removed_at IS NULL
         )
         AND NOT EXISTS (
           SELECT 1 FROM operation_items oi
           JOIN operations o ON o.id = oi.operation_id
           WHERE oi.media_id = replicas.media_id AND o.state IN ('OPEN','RUNNING')
             AND o.kind <> 'backfill' AND oi.action IN ('upload','reuse')
         )`,
      now,
      opId,
    ).changes;
  }

  private deriveBackfillAttention(plan: BackfillPlanRow, enabled: TargetRow[]): string | null {
    if (enabled.length === 0) return '当前没有启用的备份目录，补齐无法继续；请先启用目录或关闭补齐。';
    if (!plan.operation_id) return null;
    const ids = new Set(enabled.map((t) => t.id));
    const failed = sqlAll<
      ReplicaRow & { display_name: string; album_name: string; original_name: string }
    >(
      this.db,
      `SELECT r.*, t.display_name, m.album_name, m.original_name FROM replicas r
       JOIN operation_items oi ON oi.media_id = r.media_id AND oi.operation_id = ?
       JOIN media m ON m.id = r.media_id
       JOIN backup_targets t ON t.id = r.target_id
       WHERE r.state <> 'VERIFIED' AND r.attempts > 0 AND r.last_error_code IS NOT NULL
         AND NOT EXISTS (
           SELECT 1 FROM backfill_exclusions x WHERE x.media_id = r.media_id AND x.active = 1
         )
       ORDER BY m.album_name COLLATE NOCASE ASC, m.original_name COLLATE NOCASE ASC, m.id ASC,
                t.created_at ASC, t.id ASC`,
      plan.operation_id,
    ).filter((r) => ids.has(r.target_id));
    if (failed.length === 0) return null;
    // Operators need the actual file names, not only a failure count. Include
    // replicas currently retrying too (attempts > 0), so the list stays stable
    // while a failed row cycles through PENDING/COPYING instead of reporting
    // only whichever retry happened to be FAILED at that instant. Group
    // replica failures by media; targets sharing a reason stay on one line.
    // The cap keeps one offline directory with thousands of files from
    // producing a multi-megabyte attentionMessage/UI bubble.
    const MAX_LISTED_FILES = 8;
    const files = new Map<
      string,
      {
        label: string;
        reasons: Map<string, string[]>;
      }
    >();
    for (const r of failed) {
      const key = `${r.album_name}\u0000${r.original_name}\u0000${r.media_id}`;
      let entry = files.get(key);
      if (!entry) {
        entry = { label: `${r.album_name}/${r.original_name}`, reasons: new Map() };
        files.set(key, entry);
      }
      const reason = (r.last_error_message ?? targetErrorMessage('TARGET_IO_ERROR')).replace(/。$/, '');
      const targets = entry.reasons.get(reason);
      if (targets) targets.push(r.display_name);
      else entry.reasons.set(reason, [r.display_name]);
    }
    const listed = [...files.values()].slice(0, MAX_LISTED_FILES).map((entry) => {
      const details = [...entry.reasons.entries()]
        .map(([reason, targets]) => `${targets.join('、')}：${reason}`)
        .join('；');
      return `• 「${entry.label}」→ ${details}`;
    });
    const remaining = files.size - MAX_LISTED_FILES;
    if (remaining > 0) listed.push(`• 另有 ${remaining} 个文件未逐一列出`);
    return [
      `有 ${failed.length} 个目录副本暂未完成，涉及 ${files.size} 个文件：`,
      ...listed,
      '系统会继续重试，请管理员检查备份目录或重新上传缺失的原文件。',
    ].join('\n');
  }

  /**
   * Synchronous durable scheduler tick. Called at startup, on a timer, after
   * backfill settings change and after a replica result. Starting a future
   * plan is based solely on persisted UTC start_at and the injected clock.
   */
  tickBackfill(now = this.now()): void {
    let work = false;
    this.tx.run(() => {
      const control = this.controlRow();
      for (const plan of this.activeBackfillPlans()) {
        if (control.enabled !== 1 || control.start_at !== plan.start_at) {
          this.cancelBackfillPlanInTx(plan, now, '旧文件补齐设置已失效，未完成部分已停止。');
          continue;
        }
        let current = plan;
        if (current.state === 'SCHEDULED') {
          if (current.start_at > now) continue;
          const opId = randomId();
          sqlRun(
            this.db,
            `INSERT INTO operations(id, client_request_id, kind, mode, album_name, requested_count,
               state, created_at, updated_at, finalized_at, log_generated_at, hint)
             VALUES (?, NULL, 'backfill', 'backfill', '', NULL, 'RUNNING', ?, ?, NULL, NULL, NULL)`,
            opId,
            now,
            now,
          );
          sqlRun(
            this.db,
            `UPDATE backfill_plans SET state = 'RUNNING', operation_id = ?, started_at = ?, updated_at = ?
             WHERE id = ?`,
            opId,
            now,
            now,
            current.id,
          );
          current = sqlGet<BackfillPlanRow>(this.db, 'SELECT * FROM backfill_plans WHERE id = ?', current.id)!;
          this.diag.info('backfill.started', { planId: current.id, operationId: opId });
        }
        if (current.state !== 'RUNNING' || !current.operation_id) continue;
        const op = this.operationRow(current.operation_id);
        if (!op) {
          sqlRun(
            this.db,
            "UPDATE backfill_plans SET state = 'CANCELLED', finished_at = ?, attention_message = ?, updated_at = ? WHERE id = ?",
            now,
            '补齐任务的内部记录缺失，计划已停止。',
            now,
            current.id,
          );
          continue;
        }
        if (TERMINAL_STATES.has(op.state)) {
          // This should only be reachable after manual repair; never
          // re-activate a terminal operation.
          sqlRun(
            this.db,
            `UPDATE backfill_plans SET state = CASE WHEN ? = 'COMPLETED' THEN 'COMPLETED' ELSE 'CANCELLED' END,
               finished_at = COALESCE(finished_at, ?), updated_at = ? WHERE id = ?`,
            op.state,
            now,
            now,
            current.id,
          );
          continue;
        }
        if (this.scanBackfillPlanInTx(current, now)) work = true;
      }
    });
    if (work) this.wake();
  }

  /**
   * Inserts missing operation items/replica rows with set-based SQL. Item
   * states are normally maintained by replica events; a full item scan is
   * only needed when the plan, its enabled-target set, or a replica's state
   * changed outside the worker callbacks (startup recovery, directory config).
   */
  private ensureBackfillReplicasForPlanInTx(opId: string, now: number): number {
    let changed = 0;
    // Missing rows: the expensive part of the old tick did one SELECT per
    // (item, target) and repeated it four times a second. These joins make
    // the steady state a handful of pure SQLite operations with no row
    // allocations in JavaScript and no writes when nothing is missing.
    changed += sqlRun(
      this.db,
      `INSERT INTO replicas(media_id, target_id, state, attempts, next_attempt_at,
         intent_operation_id, recheck_required, created_at, updated_at)
       SELECT oi.media_id, t.id, 'PENDING', 0, ?, ?, 0, ?, ?
       FROM operation_items oi
       JOIN backup_targets t ON t.enabled = 1 AND t.removed_at IS NULL
       WHERE oi.operation_id = ? AND oi.media_id IS NOT NULL AND oi.action = 'reuse'
         AND NOT EXISTS (
           SELECT 1 FROM backfill_exclusions x WHERE x.media_id = oi.media_id AND x.active = 1
         )
         AND NOT EXISTS (
           SELECT 1 FROM replicas r WHERE r.media_id = oi.media_id AND r.target_id = t.id
         )`,
      now,
      opId,
      now,
      now,
      opId,
    ).changes;
    const planItem = `EXISTS (
      SELECT 1 FROM operation_items oi
      WHERE oi.operation_id = ? AND oi.media_id = replicas.media_id AND oi.action = 'reuse'
    )`;
    const enabledTarget = `EXISTS (
      SELECT 1 FROM backup_targets t
      WHERE t.id = replicas.target_id AND t.enabled = 1 AND t.removed_at IS NULL
    )`;
    // A worker lease left by a non-active operation can be adopted by this
    // active backfill, matching the previous per-row ensure semantics.
    changed += sqlRun(
      this.db,
      `UPDATE replicas SET intent_operation_id = ?, updated_at = ?
       WHERE state = 'COPYING' AND ${planItem} AND ${enabledTarget}
         AND NOT EXISTS (
           SELECT 1 FROM backfill_exclusions x WHERE x.media_id = replicas.media_id AND x.active = 1
         )
         AND NOT EXISTS (
           SELECT 1 FROM operations o
           WHERE o.id = replicas.intent_operation_id AND o.state IN ('OPEN','RUNNING')
         )`,
      opId,
      now,
      opId,
    ).changes;
    changed += sqlRun(
      this.db,
      `UPDATE replicas SET state = 'PENDING', attempts = 0, next_attempt_at = ?, lease_owner = NULL,
         lease_until = NULL, last_error_code = NULL, last_error_message = NULL, intent_operation_id = ?,
         recheck_required = 0, updated_at = ?
       WHERE state = 'PENDING' AND ${planItem} AND ${enabledTarget}
         AND NOT EXISTS (
           SELECT 1 FROM backfill_exclusions x WHERE x.media_id = replicas.media_id AND x.active = 1
         )
         AND (
           recheck_required = 1 OR NOT EXISTS (
             SELECT 1 FROM operations o
             WHERE o.id = replicas.intent_operation_id AND o.state IN ('OPEN','RUNNING')
           )
         )`,
      now,
      opId,
      now,
      opId,
    ).changes;
    changed += sqlRun(
      this.db,
      `UPDATE replicas SET state = 'PENDING', attempts = 0, next_attempt_at = ?, lease_owner = NULL,
         lease_until = NULL, last_error_code = NULL, last_error_message = NULL, verified_size = NULL,
         verified_sha256 = NULL, verified_at = NULL, verified_by_operation_id = NULL,
         intent_operation_id = ?, recheck_required = 0, updated_at = ?
       WHERE state = 'FAILED' AND ${planItem} AND ${enabledTarget}
         AND NOT EXISTS (
           SELECT 1 FROM backfill_exclusions x WHERE x.media_id = replicas.media_id AND x.active = 1
         )
         AND (
           next_attempt_at IS NULL OR recheck_required = 1 OR NOT EXISTS (
             SELECT 1 FROM operations o
             WHERE o.id = replicas.intent_operation_id AND o.state IN ('OPEN','RUNNING')
           )
         )`,
      now,
      opId,
      now,
      opId,
    ).changes;
    return changed;
  }

  /** Returns true only when state changed and a replication wake-up is useful. */
  private scanBackfillPlanInTx(plan: BackfillPlanRow, now: number): boolean {
    const opId = plan.operation_id!;
    const enabled = this.enabledTargets();
    const stateKey = `${opId}\u0000${enabled.map((t) => t.id).join('\u0000')}`;
    const configurationChanged = this.backfillStateKey !== stateKey;
    const reconcile = this.backfillReconcilePending || configurationChanged;
    if (!this.backfillCheckPending && !reconcile) return false;
    if (enabled.length === 0) {
      if (configurationChanged) {
        this.refreshOperationInTx(opId, now);
        this.backfillStateKey = stateKey;
      }
      const message = '当前没有启用的备份目录，补齐无法继续；请先启用目录或关闭补齐。';
      if (plan.attention_message !== message) {
        sqlRun(
          this.db,
          'UPDATE backfill_plans SET attention_message = ?, updated_at = ? WHERE id = ?',
          message,
          now,
          plan.id,
        );
      }
      this.backfillCheckPending = false;
      this.backfillReconcilePending = false;
      return false;
    }
    let unrepresented: MediaRow[] = [];
    let replicaRowsChanged = 0;
    if (reconcile) {
      // Reconciling can reset an earlier FAILED row to PENDING and clear its
      // error, so the operator-facing failure list must be rebuilt once here.
      this.backfillAttentionDirty = true;
      // Only startup, a new plan, new media, or changed directory/retry state
      // needs this full pass. Ordinary verified/failed events are incremental.
      unrepresented = sqlAll<MediaRow>(
        this.db,
        `SELECT m.* FROM media m
         WHERE EXISTS (
           SELECT 1 FROM backup_targets t
           WHERE t.enabled = 1 AND t.removed_at IS NULL
             AND NOT EXISTS (
               SELECT 1 FROM replicas r WHERE r.media_id = m.id AND r.target_id = t.id AND r.state = 'VERIFIED'
          )
         )
         AND NOT EXISTS (SELECT 1 FROM operation_items oi WHERE oi.operation_id = ? AND oi.media_id = m.id)
         AND NOT EXISTS (SELECT 1 FROM backfill_exclusions x WHERE x.media_id = m.id AND x.active = 1)
         ORDER BY m.created_at ASC, m.id ASC`,
        opId,
      );
      const maxOrdinal = sqlGet<{ max_ord: number | null }>(
        this.db,
        'SELECT MAX(ordinal) AS max_ord FROM operation_items WHERE operation_id = ?',
        opId,
      );
      let ordinal = (maxOrdinal?.max_ord ?? -1) + 1;
      for (const media of unrepresented) {
        sqlRun(
          this.db,
          `INSERT INTO operation_items(operation_id, ordinal, album_name, original_name, media_kind, mime_type,
             size_bytes, sha256, date_added, date_modified, media_id, action, state, hint, error_code,
             created_at, updated_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'reuse', 'REPLICATING', NULL, NULL, ?, ?)`,
          opId,
          ordinal++,
          media.album_name,
          media.original_name,
          media.media_kind,
          media.mime_type,
          media.size_bytes,
          media.sha256,
          media.created_at,
          media.updated_at,
          media.id,
          now,
          now,
        );
      }
      replicaRowsChanged = this.ensureBackfillReplicasForPlanInTx(opId, now);
      if (unrepresented.length > 0 || replicaRowsChanged > 0 || configurationChanged) {
        this.refreshOperationInTx(opId, now);
      }
      this.backfillStateKey = stateKey;
    }
    const remaining = this.countRemainingForBackfill();
    const onlyFailedRemain =
      remaining.missing > 0 && remaining.failed === remaining.missing;
    const refreshedPlan = sqlGet<BackfillPlanRow>(
      this.db,
      'SELECT * FROM backfill_plans WHERE id = ?',
      plan.id,
    )!;
    const operation = this.operationRow(opId)!;
    if ((remaining.missing === 0 || onlyFailedRemain) && !TERMINAL_STATES.has(operation.state)) {
      const hasItems = this.itemRows(opId).length > 0;
      if (onlyFailedRemain) this.stopFailedBackfillRetriesInTx(opId, now);
      this.finalizeOperationInTx(operation, now, {
        cancelled: false,
        finalizedWithExceptions: onlyFailedRemain,
        extraNotes: onlyFailedRemain
          ? [
              `有 ${remaining.failed} 个异常目录副本未能补齐，本轮已停止自动重试并记入日志；已校验副本保留。`,
              '补齐开关和本轮时间已失效；排查异常后可重新选择起点，再开启一轮补齐。',
            ]
          : [
              ...(hasItems ? [] : ['本轮没有需要补齐的旧文件。']),
              '旧文件补齐已完成，开关和时间已失效；已校验副本保留。',
            ],
      });
      sqlRun(
        this.db,
        `UPDATE backfill_plans SET state = 'COMPLETED', finished_at = ?, attention_message = NULL,
           log_generated_at = ?, updated_at = ? WHERE id = ?`,
        now,
        now,
        now,
        plan.id,
      );
      sqlRun(
        this.db,
        `UPDATE backfill_controls SET enabled = 0, invalidated_start_at = ?, updated_at = ? WHERE id = 1`,
        plan.start_at,
        now,
      );
      this.queueStagingCleanup([opId]);
      this.diag.info('backfill.completed', {
        planId: plan.id,
        operationId: opId,
        startAt: plan.start_at,
        withExceptions: onlyFailedRemain,
        failedReplicas: onlyFailedRemain ? remaining.failed : 0,
      });
      this.backfillCheckPending = false;
      this.backfillReconcilePending = false;
      return false;
    }
    if (this.backfillAttentionDirty) {
      const attention = this.deriveBackfillAttention(refreshedPlan, enabled);
      if (attention !== refreshedPlan.attention_message) {
        sqlRun(
          this.db,
          'UPDATE backfill_plans SET attention_message = ?, updated_at = ? WHERE id = ?',
          attention,
          now,
          plan.id,
        );
      }
      this.backfillAttentionDirty = false;
    }
    this.backfillCheckPending = false;
    this.backfillReconcilePending = false;
    return true;
  }

  // ---------------------------------------------------------------------
  // Verification jobs
  // ---------------------------------------------------------------------

  startVerification(mediaId: string): { verificationId: string } {
    if (!this.mediaById(mediaId)) throw Errors.notFound('媒体不存在');
    const id = randomId();
    const now = this.now();
    sqlRun(
      this.db,
      "INSERT INTO verification_jobs(id, media_id, state, requested_at, findings_json) VALUES (?, ?, 'QUEUED', ?, '[]')",
      id,
      mediaId,
      now,
    );
    this.diag.info('verification.queued', { verificationId: id, mediaId });
    this.wake();
    return { verificationId: id };
  }

  getVerification(id: string): VerificationDto {
    const row = sqlGet<VerificationRow>(this.db, 'SELECT * FROM verification_jobs WHERE id = ?', id);
    if (!row) throw Errors.notFound('复核任务不存在');
    return {
      id: row.id,
      mediaId: row.media_id,
      state: row.state,
      findings: parseJsonArray<string>(row.findings_json),
    };
  }

  claimNextVerification(now = this.now()): VerificationRow | null {
    return this.tx.run(() => {
      const row = sqlGet<VerificationRow>(
        this.db,
        "SELECT * FROM verification_jobs WHERE state = 'QUEUED' ORDER BY requested_at ASC, id ASC LIMIT 1",
      );
      if (!row) return null;
      sqlRun(
        this.db,
        "UPDATE verification_jobs SET state = 'RUNNING', started_at = ? WHERE id = ?",
        now,
        row.id,
      );
      return { ...row, state: 'RUNNING', started_at: now };
    });
  }

  /** Allows the verification worker to retry after an unexpected, non-state error. */
  resetVerificationQueued(jobId: string): boolean {
    return (
      sqlRun(
        this.db,
        "UPDATE verification_jobs SET state = 'QUEUED', started_at = NULL WHERE id = ? AND state = 'RUNNING'",
        jobId,
      ).changes > 0
    );
  }

  /** Refresh every nonterminal operation waiting on this media (incremental for a backfill). */
  private refreshActiveOperationsForMediaInTx(mediaId: string, now: number): void {
    const ops = sqlAll<{ operation_id: string }>(
      this.db,
      `SELECT DISTINCT o.id AS operation_id FROM operations o
       JOIN operation_items oi ON oi.operation_id = o.id
       WHERE oi.media_id = ? AND o.state IN ('OPEN','RUNNING') ORDER BY o.created_at ASC, o.id ASC`,
      mediaId,
    );
    for (const row of ops) {
      const op = this.operationRow(row.operation_id);
      if (!op || TERMINAL_STATES.has(op.state)) continue;
      if (op.kind !== 'backfill') {
        this.refreshOperationInTx(op.id, now);
        continue;
      }
      // A backfill can contain the whole library. Update only the item for
      // the media that just changed; a full refresh here was O(library size)
      // for every copied file and could monopolise the event loop.
      const item = sqlGet<OperationItemRow>(
        this.db,
        "SELECT * FROM operation_items WHERE operation_id = ? AND media_id = ? AND action = 'reuse' LIMIT 1",
        op.id,
        mediaId,
      );
      if (!item) continue;
      const replicas = sqlAll<ReplicaRow>(
        this.db,
        'SELECT * FROM replicas WHERE media_id = ?',
        mediaId,
      );
      this.refreshOperationItemInTx(item, this.enabledTargets(), replicas, now);
    }
  }

  /**
   * Applies verification findings and the optional verify log in one commit.
   * Only a replica currently VERIFIED can be revoked; PENDING/COPYING/FAILED
   * replicas remain unverified and do not contribute to green.
   */
  finishVerification(
    jobId: string,
    checks: VerificationCheck[],
    now = this.now(),
  ): VerificationDto {
    const result = this.tx.run(() => {
      const job = sqlGet<VerificationRow>(this.db, 'SELECT * FROM verification_jobs WHERE id = ?', jobId);
      if (!job) throw Errors.notFound('复核任务不存在');
      if (job.state === 'COMPLETED') return { dto: this.getVerification(jobId), mediaId: job.media_id };
      if (job.state !== 'RUNNING') throw Errors.invalid('复核任务状态不允许完成');
      const media = this.mediaById(job.media_id);
      if (!media) throw Errors.notFound('媒体不存在');
      const enabled = new Map(this.enabledTargets().map((t) => [t.id, t]));
      const findings: string[] = [];
      let revoked = 0;
      let failedExisting = 0;
      let checkedOk = 0;
      for (const check of checks) {
        if (!enabled.has(check.targetId)) continue;
        const r = this.replica(media.id, check.targetId);
        if (check.finding) findings.push(check.finding);
        if (check.classification === 'OK') {
          if (r && r.state === 'VERIFIED') {
            checkedOk++;
            sqlRun(
              this.db,
              `UPDATE replicas SET verified_at = ?, verified_size = ?, verified_sha256 = ?,
                 last_error_code = NULL, last_error_message = NULL, updated_at = ?
               WHERE media_id = ? AND target_id = ?`,
              now,
              media.size_bytes,
              media.sha256,
              now,
              media.id,
              check.targetId,
            );
          }
        } else if (check.classification === 'MISSING' || check.classification === 'MISMATCH' || check.classification === 'UNREADABLE') {
          if (!r || r.state !== 'VERIFIED') {
            failedExisting++;
            continue;
          }
          revoked++;
          const code =
            check.classification === 'MISSING'
              ? 'VERIFY_MISSING'
              : check.classification === 'MISMATCH'
                ? 'VERIFY_MISMATCH'
                : 'VERIFY_UNREADABLE';
          const msg =
            check.classification === 'MISSING'
              ? '复核发现正式文件缺失，已撤销该目录的校验。'
              : check.classification === 'MISMATCH'
                ? '复核发现正式文件内容已变化，已撤销该目录的校验。'
                : '复核时目录无法读取，已撤销该目录的校验。';
          sqlRun(
            this.db,
            `UPDATE replicas SET state = 'FAILED', attempts = 0, next_attempt_at = NULL, lease_owner = NULL,
               lease_until = NULL, last_error_code = ?, last_error_message = ?, verified_size = NULL,
               verified_sha256 = NULL, verified_at = NULL, verified_by_operation_id = NULL,
               intent_operation_id = NULL, recheck_required = 0, updated_at = ?
             WHERE media_id = ? AND target_id = ?`,
            code,
            msg,
            now,
            media.id,
            check.targetId,
          );
        } else {
          failedExisting++;
        }
      }
      let logGeneratedAt: number | null = job.log_generated_at;
      if (findings.length > 0) {
        const reason =
          revoked > 0
            ? `复核发现 ${revoked} 个目录的备份缺失或内容变化，已撤销相应校验。`
            : '复核时仍有目录未完成校验，该媒体目前未全部备齐。';
        const notes =
          revoked > 0
            ? [
                '已撤销未通过目录的已校验记录，其他通过复核的目录仍保留校验结果。',
                '该媒体在重新补齐并通过校验前不会计入成功；可稍后重试备份。',
              ]
            : ['本次未撤销任何已校验记录；未完成目录需等待写入完成、修复或重试。'];
        if (job.log_generated_at === null) {
          sqlRun(
            this.db,
            `INSERT INTO backup_logs(id, kind, operation_id, created_at, finalized_at, success_count,
               doubtful_json, notes_json)
             VALUES (?, 'verify', NULL, ?, ?, 0, ?, ?)`,
            randomId(),
            job.requested_at,
            now,
            JSON.stringify([{ name: media.original_name, reason }]),
            JSON.stringify(notes),
          );
          logGeneratedAt = now;
        }
      }
      sqlRun(
        this.db,
        `UPDATE verification_jobs SET state = 'COMPLETED', findings_json = ?, finished_at = ?,
           log_generated_at = ? WHERE id = ?`,
        JSON.stringify(findings),
        now,
        logGeneratedAt,
        jobId,
      );
      if (revoked > 0) this.refreshActiveOperationsForMediaInTx(media.id, now);
      this.diag.info('verification.completed', {
        verificationId: jobId,
        mediaId: media.id,
        revoked,
        failedExisting,
        checkedOk,
        findings: findings.length,
      });
      return { dto: this.getVerification(jobId), mediaId: media.id };
    });
    if (result.dto.state === 'COMPLETED') {
      this.backfillCheckPending = true;
      this.backfillReconcilePending = true;
      this.tickBackfill(now);
      this.wake();
    }
    return result.dto;
  }

  // ---------------------------------------------------------------------
  // Replication worker protocol: claim, finish, abort, revoke sources
  // ---------------------------------------------------------------------

  claimNextReplica(
    blockedMediaIds: string[],
    leaseMs = 30 * 60 * 1000,
    now = this.now(),
    workClass: 'any' | 'foreground' | 'backfill' = 'any',
    foregroundAlreadyMissed = false,
  ): ClaimedReplica | null {
    return this.tx.run(() => {
      const blockedClause =
        blockedMediaIds.length > 0
          ? `AND r.media_id NOT IN (${blockedMediaIds.map(() => '?').join(',')})`
          : '';
      const normalDemand = `EXISTS (
        SELECT 1 FROM operation_items oi
        JOIN operations o ON o.id = oi.operation_id
        WHERE oi.media_id = r.media_id AND o.state IN ('OPEN','RUNNING')
          AND o.kind <> 'backfill' AND oi.action IN ('upload','reuse')
      )`;
      // The worker checks foreground first at the same instant. If that found
      // nothing, every due candidate left for this call belongs to backfill;
      // skipping the repeated correlated normal-demand checks and priority
      // CASE makes taking the next old file ~3x cheaper. The public direct
      // 'backfill' path keeps the strict exclusion because callers may not
      // have performed the foreground pass.
      const assumeNoForeground = workClass === 'backfill' && foregroundAlreadyMissed;
      const workClassClause = assumeNoForeground
        ? `AND r.recheck_required = 0
           AND NOT EXISTS (
             SELECT 1 FROM backfill_exclusions x WHERE x.media_id = r.media_id AND x.active = 1
           )
           AND EXISTS (
             SELECT 1 FROM operation_items oi
             JOIN operations o ON o.id = oi.operation_id
             WHERE oi.media_id = r.media_id AND o.state IN ('OPEN','RUNNING')
               AND o.kind = 'backfill' AND oi.action = 'reuse'
           )`
        : workClass === 'foreground'
          ? `AND (r.recheck_required = 1 OR ${normalDemand})`
          : workClass === 'backfill'
            ? `AND r.recheck_required = 0 AND NOT ${normalDemand}
               AND NOT EXISTS (
                 SELECT 1 FROM backfill_exclusions x WHERE x.media_id = r.media_id AND x.active = 1
               )
               AND EXISTS (
                 SELECT 1 FROM operation_items oi
                 JOIN operations o ON o.id = oi.operation_id
                 WHERE oi.media_id = r.media_id AND o.state IN ('OPEN','RUNNING')
                   AND o.kind = 'backfill' AND oi.action = 'reuse'
               )`
            : '';
      const row = sqlGet<Omit<ClaimedReplica, 'lease_owner' | 'attempts'> & { attempts: number }>(
        this.db,
        `SELECT r.media_id, r.target_id, r.attempts, r.recheck_required, r.intent_operation_id,
                ${assumeNoForeground
                  ? "'backfill' AS work_class"
                  : `CASE WHEN r.recheck_required = 1 OR ${normalDemand} THEN 'foreground' ELSE 'backfill' END AS work_class`},
                m.album_name, m.original_name, m.media_kind, m.mime_type, m.size_bytes, m.sha256,
                m.source_upload_id, t.display_name AS target_display_name,
                t.canonical_path AS target_canonical_path
         FROM replicas r
         JOIN media m ON m.id = r.media_id
         JOIN backup_targets t ON t.id = r.target_id
         WHERE t.enabled = 1 AND t.removed_at IS NULL
           AND (
             (r.state = 'PENDING' AND (r.next_attempt_at IS NULL OR r.next_attempt_at <= ?))
             OR (r.state = 'FAILED' AND r.next_attempt_at IS NOT NULL AND r.next_attempt_at <= ?)
           )
           ${blockedClause}
           ${workClassClause}
           AND (
             r.recheck_required = 1
             OR EXISTS (
               SELECT 1 FROM operation_items oi
               JOIN operations o ON o.id = oi.operation_id
               WHERE oi.media_id = r.media_id AND o.state IN ('OPEN','RUNNING')
                 AND oi.action IN ('upload','reuse')
             )
         )
         ORDER BY ${assumeNoForeground ? '' : "CASE WHEN work_class = 'foreground' THEN 0 ELSE 1 END,"}
                  COALESCE(r.next_attempt_at, 0) ASC, r.created_at ASC, r.media_id ASC, r.target_id ASC
         LIMIT 1`,
        now,
        now,
        ...blockedMediaIds,
      );
      if (!row) return null;
      const leaseOwner = randomId();
      const changed = sqlRun(
        this.db,
        `UPDATE replicas SET state = 'COPYING', attempts = attempts + 1, lease_owner = ?, lease_until = ?,
           updated_at = ? WHERE media_id = ? AND target_id = ? AND state IN ('PENDING','FAILED')`,
        leaseOwner,
        now + leaseMs,
        now,
        row.media_id,
        row.target_id,
      );
      if (changed.changes !== 1) return null;
      return { ...row, attempts: row.attempts + 1, lease_owner: leaseOwner };
    });
  }

  /** True while the target is usable and at least one active demand still wants this replica. */
  isReplicaStillWanted(claim: ClaimedReplica): boolean {
    const row = this.replica(claim.media_id, claim.target_id);
    if (!row || row.state !== 'COPYING' || row.lease_owner !== claim.lease_owner) return false;
    const target = this.targetById(claim.target_id);
    if (!target || target.enabled !== 1 || target.removed_at !== null) return false;
    if (row.recheck_required === 1) return true;
    if (
      claim.work_class === 'backfill' &&
      this.backfillExcluded(claim.media_id) &&
      !this.normalDemand(claim.media_id)
    ) {
      return false;
    }
    return !!sqlGet<{ x: number }>(
      this.db,
      `SELECT 1 AS x FROM operation_items oi JOIN operations o ON o.id = oi.operation_id
       WHERE oi.media_id = ? AND o.state IN ('OPEN','RUNNING') AND oi.action IN ('upload','reuse')
       LIMIT 1`,
      claim.media_id,
    );
  }

  private backfillDemand(mediaId: string): boolean {
    return !!sqlGet<{ x: number }>(
      this.db,
      `SELECT 1 AS x FROM operation_items oi
       JOIN operations o ON o.id = oi.operation_id AND o.state IN ('OPEN','RUNNING')
       JOIN backfill_plans p ON p.operation_id = o.id AND p.state = 'RUNNING'
       WHERE oi.media_id = ? AND oi.action = 'reuse' LIMIT 1`,
      mediaId,
    );
  }

  private normalDemand(mediaId: string): boolean {
    return !!sqlGet<{ x: number }>(
      this.db,
      `SELECT 1 AS x FROM operation_items oi JOIN operations o ON o.id = oi.operation_id
       WHERE oi.media_id = ? AND o.state IN ('OPEN','RUNNING') AND o.kind <> 'backfill'
         AND oi.action IN ('upload','reuse') LIMIT 1`,
      mediaId,
    );
  }

  private retryDelayMs(attempts: number, maxMs: number, now: number): number {
    const settings = this.settings();
    const base = Math.min(maxMs, settings.retryBaseMs * 2 ** Math.min(Math.max(attempts - 1, 0), 20));
    // Bounded jitter avoids a thundering herd without changing retry count.
    return Math.max(1, Math.floor(base + Math.random() * Math.max(1, Math.floor(base * 0.25))));
  }

  finishReplicaVerified(claim: ClaimedReplica, now = this.now()): boolean {
    const mediaId = claim.media_id;
    const updated = this.tx.run(() => {
      const r = this.replica(claim.media_id, claim.target_id);
      const media = this.mediaById(claim.media_id);
      if (!r || !media || r.state !== 'COPYING' || r.lease_owner !== claim.lease_owner) return false;
      const target = this.targetById(claim.target_id);
      if (!target || target.enabled !== 1 || target.removed_at !== null) return false;
      const attributed =
        r.recheck_required === 1
          ? r.verified_by_operation_id
          : this.operationIsActive(r.intent_operation_id)
            ? r.intent_operation_id
            : r.verified_by_operation_id;
      sqlRun(
        this.db,
        `UPDATE replicas SET state = 'VERIFIED', next_attempt_at = NULL, lease_owner = NULL, lease_until = NULL,
           last_error_code = NULL, last_error_message = NULL, verified_size = ?, verified_sha256 = ?,
           verified_at = ?, verified_by_operation_id = ?, recheck_required = 0, updated_at = ?
         WHERE media_id = ? AND target_id = ?`,
        media.size_bytes,
        media.sha256,
        now,
        attributed,
        now,
        claim.media_id,
        claim.target_id,
      );
      this.refreshActiveOperationsForMediaInTx(claim.media_id, now);
      return true;
    });
    if (updated) {
      this.backfillCheckPending = true;
      // A first-attempt success never appeared in the failure list. A retry
      // that succeeds must remove its earlier failure message.
      if (claim.attempts > 1) this.backfillAttentionDirty = true;
      this.diag.info('replica.verified', {
        mediaId: claim.media_id,
        targetId: claim.target_id,
        attempts: claim.attempts,
        recheck: claim.recheck_required === 1,
      });
      this.tickBackfill(now);
      this.wake();
    }
    return updated;
  }

  finishReplicaFailure(
    claim: ClaimedReplica,
    failure: { code: string; message: string; retryable: boolean },
    now = this.now(),
  ): boolean {
    const settings = this.settings();
    const updated = this.tx.run(() => {
      const r = this.replica(claim.media_id, claim.target_id);
      if (!r || r.state !== 'COPYING' || r.lease_owner !== claim.lease_owner) return false;
      const target = this.targetById(claim.target_id);
      let nextAttemptAt: number | null = null;
      if (target && target.enabled === 1 && target.removed_at === null) {
        if (this.backfillDemand(claim.media_id)) {
          nextAttemptAt = now + this.retryDelayMs(r.attempts, settings.backfillRetryMaxMs, now);
        } else if (this.normalDemand(claim.media_id) && failure.retryable && r.attempts < settings.normalRetries) {
          nextAttemptAt = now + this.retryDelayMs(r.attempts, settings.retryMaxMs, now);
        }
      }
      sqlRun(
        this.db,
        `UPDATE replicas SET state = 'FAILED', next_attempt_at = ?, lease_owner = NULL, lease_until = NULL,
           last_error_code = ?, last_error_message = ?, verified_size = NULL, verified_sha256 = NULL,
           verified_at = NULL, verified_by_operation_id = NULL, recheck_required = 0, updated_at = ?
         WHERE media_id = ? AND target_id = ?`,
        nextAttemptAt,
        failure.code,
        failure.message,
        now,
        claim.media_id,
        claim.target_id,
      );
      this.refreshActiveOperationsForMediaInTx(claim.media_id, now);
      return true;
    });
    if (updated) {
      this.backfillCheckPending = true;
      this.backfillAttentionDirty = true;
      this.diag.warn('replica.failed', {
        mediaId: claim.media_id,
        targetId: claim.target_id,
        code: failure.code,
        attempts: claim.attempts,
        willRetry: this.replica(claim.media_id, claim.target_id)?.next_attempt_at !== null,
      });
      this.tickBackfill(now);
      this.wake();
    }
    return updated;
  }

  abandonClaim(claim: ClaimedReplica, now = this.now()): boolean {
    const updated = this.tx.run(() => {
      const r = this.replica(claim.media_id, claim.target_id);
      if (!r || r.state !== 'COPYING' || r.lease_owner !== claim.lease_owner) return false;
      sqlRun(
        this.db,
        `UPDATE replicas SET state = 'FAILED', next_attempt_at = NULL, lease_owner = NULL, lease_until = NULL,
           last_error_code = 'ABANDONED', last_error_message = '本次副本写入已中止，任务已停止或目录已停用。',
           verified_size = NULL, verified_sha256 = NULL, verified_at = NULL, verified_by_operation_id = NULL,
           recheck_required = 0, updated_at = ? WHERE media_id = ? AND target_id = ?`,
        now,
        claim.media_id,
        claim.target_id,
      );
      this.refreshActiveOperationsForMediaInTx(claim.media_id, now);
      return true;
    });
    if (updated) {
      this.backfillCheckPending = true;
      this.backfillReconcilePending = true;
      this.tickBackfill(now);
      this.wake();
    }
    return updated;
  }

  /**
   * A previously VERIFIED replica was used as a copy source but its bytes did
   * not match the media record. Revoke that source immediately; the caller's
   * destination attempt then retries from another source/staging copy.
   */
  revokeVerifiedSource(
    mediaId: string,
    targetId: string,
    code: string,
    message: string,
    now = this.now(),
  ): boolean {
    const revoked = this.tx.run(() => {
      const r = this.replica(mediaId, targetId);
      if (!r || r.state !== 'VERIFIED') return false;
      sqlRun(
        this.db,
        `UPDATE replicas SET state = 'FAILED', attempts = 0, next_attempt_at = NULL, lease_owner = NULL,
           lease_until = NULL, last_error_code = ?, last_error_message = ?, verified_size = NULL,
           verified_sha256 = NULL, verified_at = NULL, verified_by_operation_id = NULL,
           intent_operation_id = NULL, recheck_required = 0, updated_at = ?
         WHERE media_id = ? AND target_id = ?`,
        code,
        message,
        now,
        mediaId,
        targetId,
      );
      this.refreshActiveOperationsForMediaInTx(mediaId, now);
      return true;
    });
    if (revoked) {
      this.backfillCheckPending = true;
      this.backfillReconcilePending = true;
      this.diag.warn('replica.source_revoked', { mediaId, targetId, code });
      this.tickBackfill(now);
      this.wake();
    }
    return revoked;
  }

  /** Called by the worker when a read from staging did not match its declared digest. */
  async discardCorruptStaging(mediaId: string, uploadId: string, now = this.now()): Promise<void> {
    const upload = this.uploadRow(uploadId);
    if (!upload) return;
    const changed = sqlRun(
      this.db,
      'UPDATE media SET source_upload_id = NULL, updated_at = ? WHERE id = ? AND source_upload_id = ?',
      now,
      mediaId,
      uploadId,
    ).changes;
    if (changed > 0) {
      await rm(this.stagingPath(upload), { force: true }).catch(() => undefined);
      this.diag.warn('upload.staging_discarded', { mediaId, uploadId });
    }
  }

  /**
   * Called by the admin service in the same transaction after an existing
   * target transitions to enabled. Old VERIFIED facts are no longer trusted:
   * they become PENDING with a recheck flag, so they are not counted green
   * until the worker hashes the formal file again. Missing replicas are NOT
   * created here for old media; that is exclusively backfill's job.
   */
  onTargetEnabledInTx(targetId: string, now: number): void {
    sqlRun(
      this.db,
      `UPDATE replicas SET state = 'PENDING', attempts = 0, next_attempt_at = ?, lease_owner = NULL,
         lease_until = NULL, last_error_code = NULL, last_error_message = NULL, recheck_required = 1,
         updated_at = ? WHERE target_id = ? AND state = 'VERIFIED'`,
      now,
      now,
      targetId,
    );
    // A currently active manual/reuse task is a new task from the App's
    // perspective; it must include the newly enabled target for its items.
    // Old media outside active tasks are left blue for explicit backfill.
    const target = this.targetById(targetId);
    if (!target || target.enabled !== 1 || target.removed_at !== null) return;
    const items = sqlAll<OperationItemRow>(
      this.db,
      `SELECT oi.* FROM operation_items oi JOIN operations o ON o.id = oi.operation_id
       WHERE o.state IN ('OPEN','RUNNING') AND o.kind <> 'backfill' AND oi.media_id IS NOT NULL
         AND oi.action IN ('upload','reuse') AND oi.state NOT IN ('WAITING_UPLOAD','NOOP')`,
    );
    for (const item of items) {
      const r = this.replica(item.media_id!, targetId);
      if (!r) {
        sqlRun(
          this.db,
          `INSERT INTO replicas(media_id, target_id, state, attempts, next_attempt_at, intent_operation_id,
             recheck_required, created_at, updated_at)
           VALUES (?, ?, 'PENDING', 0, ?, ?, 0, ?, ?)`,
          item.media_id,
          targetId,
          now,
          item.operation_id,
          now,
          now,
        );
      } else if (r.state === 'FAILED' && r.next_attempt_at === null && !this.operationIsActive(r.intent_operation_id)) {
        sqlRun(
          this.db,
          `UPDATE replicas SET state = 'PENDING', attempts = 0, next_attempt_at = ?, intent_operation_id = ?,
             last_error_code = NULL, last_error_message = NULL, verified_at = NULL, verified_size = NULL,
             verified_sha256 = NULL, verified_by_operation_id = NULL, recheck_required = 0, updated_at = ?
           WHERE media_id = ? AND target_id = ?`,
          now,
          item.operation_id,
          now,
          item.media_id,
          targetId,
        );
      }
    }
  }

  /**
   * Sources for one replica attempt. Staging is preferred for a fresh upload;
   * otherwise any still-configured target with a VERIFIED fact is eligible,
   * enabled targets first. The worker hashes the actual bytes while copying,
   * so a verified fact is never trusted blindly.
   */
  sourceCandidates(claim: ClaimedReplica): {
    staging: { uploadId: string; path: string; size: number } | null;
    replicas: Array<{
      targetId: string;
      displayName: string;
      canonicalPath: string;
    }>;
    all: Array<{ targetId: string; displayName: string }>;
  } {
    const media = this.mediaById(claim.media_id);
    if (!media) return { staging: null, replicas: [], all: [] };
    let staging: { uploadId: string; path: string; size: number } | null = null;
    if (media.source_upload_id) {
      const upload = this.uploadRow(media.source_upload_id);
      if (upload && upload.state === 'COMPLETED') {
        const path = this.stagingPath(upload);
        try {
          const info = statSync(path);
          if (info.isFile()) staging = { uploadId: upload.id, path, size: info.size };
        } catch {
          staging = null;
        }
      }
    }
    const rows = sqlAll<ReplicaRow & { display_name: string; canonical_path: string; target_enabled: number }>(
      this.db,
      `SELECT r.*, t.display_name, t.canonical_path, t.enabled AS target_enabled
       FROM replicas r INDEXED BY replicas_source_media
       JOIN backup_targets t ON t.id = r.target_id
       WHERE r.media_id = ? AND r.target_id <> ? AND r.state = 'VERIFIED' AND t.removed_at IS NULL
       ORDER BY (t.enabled = 1) DESC, r.verified_at DESC, t.id ASC`,
      claim.media_id,
      claim.target_id,
    );
    return {
      staging,
      replicas: rows.map((r) => ({
        targetId: r.target_id,
        displayName: r.display_name,
        canonicalPath: r.canonical_path,
      })),
      all: rows.map((r) => ({ targetId: r.target_id, displayName: r.display_name })),
    };
  }

  // ---------------------------------------------------------------------
  // Startup recovery and log repair (idempotent; safe to run on every boot)
  // ---------------------------------------------------------------------

  /**
   * Reconciles durable state before workers start:
   *  - expired COPYING claims become retryable; final-file preflight avoids
   *    rewriting a file that was linked before a crash;
   *  - upload staging tails beyond the committed ledger are truncated;
   *  - uploads whose committed bytes are missing fail cleanly;
   *  - nonterminal operations are recalculated;
   *  - terminal operations lacking a log get one, but log_generated_at is
   *    never cleared, so deliberately deleted logs are never resurrected.
   */
  recoverSync(now = this.now()): {
    requeuedReplicas: number;
    recoveredUploads: number;
    failedUploads: number;
    refreshedOperations: number;
    repairedLogs: number;
    requeuedVerifications: number;
  } {
    const stats = {
      requeuedReplicas: 0,
      recoveredUploads: 0,
      failedUploads: 0,
      refreshedOperations: 0,
      repairedLogs: 0,
      requeuedVerifications: 0,
    };
    this.tx.run(() => {
      const stale = sqlAll<ReplicaRow>(
        this.db,
        "SELECT * FROM replicas WHERE state = 'COPYING'",
      );
      for (const r of stale) {
        const recheck = r.recheck_required === 1;
        sqlRun(
          this.db,
          `UPDATE replicas SET state = ?, next_attempt_at = ?, lease_owner = NULL, lease_until = NULL,
             last_error_code = 'INTERRUPTED', last_error_message = ?,
             updated_at = ? WHERE media_id = ? AND target_id = ?`,
          recheck ? 'PENDING' : 'FAILED',
          now,
          recheck
            ? '服务重启时目录复核被中断，将自动重新复核。'
            : '服务重启时副本写入被中断，将自动恢复或重试。',
          now,
          r.media_id,
          r.target_id,
        );
        stats.requeuedReplicas++;
      }

      const verifications = sqlRun(
        this.db,
        "UPDATE verification_jobs SET state = 'QUEUED', started_at = NULL WHERE state = 'RUNNING'",
      );
      stats.requeuedVerifications = verifications.changes;

      const activeUploads = sqlAll<UploadRow>(
        this.db,
        "SELECT * FROM upload_sessions WHERE state IN ('OPEN','UPLOADING') ORDER BY created_at ASC",
      );
      for (const upload of activeUploads) {
        const chunks = sqlAll<UploadChunkRow>(
          this.db,
          'SELECT * FROM upload_chunks WHERE upload_id = ? ORDER BY seq ASC',
          upload.id,
        );
        let contiguous = true;
        let sum = 0;
        for (let i = 0; i < chunks.length; i++) {
          if (chunks[i]!.seq !== i) contiguous = false;
          sum += chunks[i]!.length;
        }
        const path = this.stagingPath(upload);
        let size = 0;
        let exists = false;
        try {
          const info = statSync(path);
          exists = info.isFile();
          if (exists) size = info.size;
        } catch {
          exists = false;
        }
        if (!contiguous || sum > upload.size_bytes) {
          this.markUploadFailedInTx(
            upload.id,
            now,
            'UPLOAD_RECOVERY_FAILED',
            '服务器恢复时发现上传账本不一致，本次上传未完成，请重试任务。',
          );
          stats.failedUploads++;
          continue;
        }
        if (sum > 0 && (!exists || size < sum)) {
          this.markUploadFailedInTx(
            upload.id,
            now,
            'UPLOAD_RECOVERY_FAILED',
            '服务器恢复时发现上传暂存不完整，本次上传未完成，请重试任务。',
          );
          stats.failedUploads++;
          continue;
        }
        try {
          if (exists && size > sum) truncateSync(path, sum);
          if (!exists && sum === 0) {
            // No bytes have been committed; the file is created on first PUT.
          }
          sqlRun(
            this.db,
            `UPDATE upload_sessions SET received_bytes = ?, next_chunk = ?,
               state = CASE WHEN ? > 0 AND state = 'OPEN' THEN 'UPLOADING' ELSE state END,
               updated_at = CASE WHEN received_bytes <> ? OR next_chunk <> ? THEN ? ELSE updated_at END
             WHERE id = ?`,
            sum,
            chunks.length,
            sum,
            sum,
            chunks.length,
            now,
            upload.id,
          );
          stats.recoveredUploads++;
        } catch {
          this.markUploadFailedInTx(
            upload.id,
            now,
            'UPLOAD_RECOVERY_FAILED',
            '服务器恢复时无法修正上传暂存状态，本次上传未完成，请重试任务。',
          );
          stats.failedUploads++;
        }
      }

      const activeOps = sqlAll<OperationRow>(
        this.db,
        "SELECT * FROM operations WHERE state IN ('OPEN','RUNNING') ORDER BY created_at ASC, id ASC",
      );
      for (const op of activeOps) {
        if (op.kind === 'backfill') continue;
        const refreshed = this.refreshOperationInTx(op.id, now);
        if (refreshed.state !== op.state) stats.refreshedOperations++;
      }

      const missingLogs = sqlAll<OperationRow>(
        this.db,
        'SELECT * FROM operations WHERE finalized_at IS NOT NULL AND log_generated_at IS NULL ORDER BY finalized_at ASC',
      );
      for (const op of missingLogs) {
        if (this.insertRepairedLogInTx(op, now)) stats.repairedLogs++;
      }
    });
    this.queueStagingCleanup(
      sqlAll<OperationRow>(
        this.db,
        "SELECT * FROM operations WHERE state IN ('COMPLETED','PARTIAL','FAILED','CANCELLED')",
      ).map((o) => o.id),
    );
    return stats;
  }

  private insertRepairedLogInTx(op: OperationRow, now: number): boolean {
    if (op.log_generated_at !== null) return false;
    const enabled = this.enabledTargets();
    const items = this.itemRows(op.id);
    const { replicasByMedia, enabledIds } = this.itemReplicaContext(op.id, items, enabled);
    let successCount = 0;
    let noopCount = 0;
    let conflictCount = 0;
    let nonNoopDone = 0;
    const doubtful: DoubtfulDto[] = [];
    for (const item of items) {
      if (item.action === 'noop') {
        noopCount++;
        continue;
      }
      if (item.action === 'conflict') {
        conflictCount++;
      }
      const reps = item.media_id ? (replicasByMedia.get(item.media_id) ?? []) : [];
      const verified = reps.filter((r) => enabledIds.has(r.target_id) && r.state === 'VERIFIED');
      const complete = item.state === 'DONE' && enabled.length > 0 && verified.length === enabled.length;
      if (complete) {
        nonNoopDone++;
        if (verified.some((r) => r.verified_by_operation_id === op.id)) successCount++;
      } else {
        doubtful.push({
          name: item.original_name,
          reason: item.hint ?? '该项未完成，建议稍后重试。',
        });
      }
    }
    const notes: string[] = [];
    if (op.mode === 'by_count') notes.push(`按数量 ${op.requested_count ?? items.length} 发起，本次实际处理 ${items.length} 项。`);
    if (op.mode === 'retry') notes.push(`手动重试：仅处理未完成项，共 ${items.length} 项。`);
    if (noopCount > 0) notes.push(`${noopCount} 项已全部校验，无需重复写入。`);
    if (conflictCount > 0) notes.push('存在同名但内容不同的文件，服务器拒绝覆盖，未改动已有文件。');
    if (doubtful.length > 0) notes.push(`有 ${doubtful.length} 项未全部校验，可根据原因稍后重试。`);
    if (op.kind === 'backfill' && op.state === 'COMPLETED') {
      notes.push('旧文件补齐已完成，开关和时间已失效；已校验副本保留。');
    } else if (op.kind === 'backfill' && op.state === 'CANCELLED') {
      notes.push('旧文件补齐已关闭，未完成部分已停止；已校验副本保留。');
    }
    const finished = op.finalized_at ?? now;
    sqlRun(
      this.db,
      `INSERT INTO backup_logs(id, kind, operation_id, created_at, finalized_at, success_count,
         doubtful_json, notes_json) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
      randomId(),
      op.kind,
      op.id,
      op.created_at,
      finished,
      successCount,
      JSON.stringify(doubtful),
      JSON.stringify(notes),
    );
    sqlRun(this.db, 'UPDATE operations SET log_generated_at = ? WHERE id = ?', now, op.id);
    this.diag.info('log.repaired', { operationId: op.id, kind: op.kind });
    return true;
  }

  // __APPEND_SERVICE_METHODS__
}
