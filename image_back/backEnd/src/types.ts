export type MediaKind = 'image' | 'video';

export interface StatusQueryItem {
  albumName: string;
  originalName: string;
  mediaKind: MediaKind;
  mimeType: string;
  sizeBytes: number;
  sha256: string;
}

export interface OperationItemInput extends StatusQueryItem {
  ordinal: number;
  dateAdded: number | null;
  dateModified: number | null;
}

export interface CreateOperationInput {
  albumName: string;
  mode: 'manual' | 'by_count' | 'retry';
  requestedCount: number | null;
  items: OperationItemInput[];
}

export interface TargetProgressDto {
  targetId: string;
  displayName: string;
  state: 'PENDING' | 'COPYING' | 'VERIFIED' | 'FAILED';
  reason: string | null;
}

export interface MediaStatusDto {
  albumName: string;
  originalName: string;
  sizeBytes: number;
  sha256: string;
  state: 'green' | 'blue' | 'unavailable' | 'unknown';
  verifiedCount: number;
  enabledCount: number;
  lastConfirmedAt: number | null;
  conflict: boolean;
  mediaId: string | null;
  targets: TargetProgressDto[];
}

export interface StatusResponse {
  items: MediaStatusDto[];
}

export interface OperationItemDto {
  ordinal: number;
  mediaId: string | null;
  action: 'upload' | 'reuse' | 'conflict' | 'noop';
  state: 'WAITING_UPLOAD' | 'REPLICATING' | 'DONE' | 'DOUBTFUL' | 'NOOP';
  uploadSessionId: string | null;
  verifiedCount: number;
  enabledCount: number;
  hint: string | null;
  errorCode: string | null;
  targets: TargetProgressDto[];
}

export interface OperationDto {
  id: string;
  kind: string;
  mode: string | null;
  albumName: string;
  state: 'OPEN' | 'RUNNING' | 'COMPLETED' | 'PARTIAL' | 'FAILED' | 'CANCELLED';
  createdAt: number;
  updatedAt: number;
  finalizedAt: number | null;
  logId: string | null;
  hint: string | null;
  items: OperationItemDto[];
}

export interface UploadSessionDto {
  id: string;
  chunkSize: number;
  receivedBytes: number;
  nextChunk: number;
  state: 'OPEN' | 'UPLOADING' | 'COMPLETED' | 'FAILED';
}

export interface DoubtfulDto {
  name: string;
  reason: string;
}

export interface LogDto {
  id: string;
  kind: string;
  createdAt: number;
  finalizedAt: number | null;
  successCount: number;
  doubtful: DoubtfulDto[];
  notes: string[];
}

export interface LogPageDto {
  logs: LogDto[];
  nextCursor: string | null;
}

export interface BatchDeleteResultDto {
  deletedIds: string[];
  notFoundIds: string[];
}

export interface BackfillPlanDto {
  id: string;
  state: 'SCHEDULED' | 'RUNNING' | 'COMPLETED' | 'CANCELLED';
  startAt: number;
  startedAt: number | null;
  finishedAt: number | null;
  attentionMessage: string | null;
}

/**
 * A current unresolved old-file-backfill item. Unlike the immutable
 * `lastResult.doubtful` entries in the permanent log, this live list is tied
 * to a concrete media id and can be removed from future backfill work.
 */
export interface BackfillDoubtfulDto {
  mediaId: string;
  albumName: string;
  originalName: string;
  reason: string;
}

export interface BackfillDto {
  enabled: boolean;
  startAt: number | null;
  invalidatedStartAt: number | null;
  updatedAt: number;
  plan: BackfillPlanDto | null;
  lastResult: LogDto | null;
  /** Currently unresolved items from the latest backfill plan; never history. */
  doubtful: BackfillDoubtfulDto[];
}

export type VerificationState = 'QUEUED' | 'RUNNING' | 'COMPLETED';

export interface VerificationDto {
  id: string;
  mediaId: string;
  state: VerificationState;
  findings: string[];
}

/** Read-only online library DTOs (API contract section 10). */
export interface LibraryAlbumDto {
  albumId: string;
  name: string;
  availableCount: number;
  imageCount: number;
  videoCount: number;
  totalBytes: number;
  coverMediaId: string | null;
}

export interface LibraryAlbumPageDto {
  items: LibraryAlbumDto[];
  nextCursor: string | null;
}

export interface LibraryMediaDto {
  mediaId: string;
  originalName: string;
  mediaKind: MediaKind;
  mimeType: string;
  sizeBytes: number;
  sha256: string;
  dateAdded: number | null;
  durationMs: number | null;
}

export interface LibraryAlbumMediaPageDto {
  album: LibraryAlbumDto;
  items: LibraryMediaDto[];
  nextCursor: string | null;
}

export interface TargetHealth {
  ok: boolean;
  message: string | null;
  checkedAt: number;
  freeBytes: number | null;
}

export interface AdminTargetDto {
  id: string;
  displayName: string;
  path: string;
  enabled: boolean;
  removedAt: number | null;
  createdAt: number;
  updatedAt: number;
  health: TargetHealth | null;
}
