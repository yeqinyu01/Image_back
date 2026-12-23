import { rm } from 'node:fs/promises';
import type { Diagnostic } from './diagnostics.js';
import type {
  BackupService,
  ClaimedReplica,
  VerificationCheck,
} from './backup-service.js';
import {
  SourceContentMismatch,
  TargetFsError,
  checkTargetFreeSpace,
  copySourceToTemp,
  ensureAlbumDirectory,
  ensureInternalTmp,
  formalPathInAlbumDir,
  inspectFormal,
  linkNoClobber,
  statFormal,
  tempPartPath,
  ensureTargetRoot,
} from './target-fs.js';

export function replicaLockKey(mediaId: string, targetId: string): string {
  return `${mediaId}\u0000${targetId}`;
}

/** Leave at least one copy slot for interactive uploads/rechecks when possible. */
export function backfillCopyLimit(globalCopyConcurrency: number): number {
  return Math.max(1, globalCopyConcurrency - 1);
}

interface Failure {
  code: string;
  message: string;
  retryable: boolean;
}

function failureFrom(error: unknown): Failure {
  if (error instanceof TargetFsError) {
    return { code: error.code, message: error.message, retryable: error.retryable };
  }
  return { code: 'TARGET_IO_ERROR', message: '写入备份目录失败，请管理员检查磁盘或权限。', retryable: true };
}

/**
 * Bounded persistent replication worker. It owns at most `globalCopyConcurrency`
 * in-flight replicas and caps each media at `perMediaCopyConcurrency`; different
 * targets of one media proceed in parallel. It never holds a DB transaction
 * while files are being copied.
 */
export class ReplicationWorker {
  private running = false;
  private timer: NodeJS.Timeout | null = null;
  private readonly inflight = new Set<Promise<void>>();
  private readonly perMedia = new Map<string, number>();
  private backfillInflight = 0;
  private pumping = false;
  private wakeScheduled = false;
  private wakeWhilePumping = false;

  constructor(
    private readonly service: BackupService,
    private readonly diag: Diagnostic,
  ) {}

  start(): void {
    if (this.running) return;
    this.running = true;
    // Wakes from uploads and completed copies are immediate. This timer only
    // discovers time-based retries; polling it at the configured scheduler
    // cadence avoids running the priority query ten times a second while a
    // backfill is already at its reserved concurrency limit.
    const pollMs = Math.max(50, Math.min(5000, this.service.settings().workerPollMs));
    this.timer = setInterval(() => this.wake(), pollMs);
    this.timer.unref?.();
    this.wake();
  }

  async stop(): Promise<void> {
    this.running = false;
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
    await Promise.allSettled([...this.inflight]);
  }

  wake(): void {
    if (!this.running) return;
    if (this.pumping) {
      this.wakeWhilePumping = true;
      return;
    }
    if (this.wakeScheduled) return;
    this.wakeScheduled = true;
    setImmediate(() => {
      this.wakeScheduled = false;
      void this.pump();
    });
  }

  private async pump(): Promise<void> {
    if (!this.running || this.pumping) return;
    this.pumping = true;
    try {
      while (this.running) {
        const settings = this.service.settings();
        if (this.inflight.size >= settings.globalCopyConcurrency) break;
        const blocked: string[] = [];
        for (const [mediaId, count] of this.perMedia) {
          if (count >= settings.perMediaCopyConcurrency) blocked.push(mediaId);
        }
        const leaseMs = 30 * 60 * 1000;
        const now = this.service.clock.now();
        // Foreground work (new uploads, explicit reuse, checks the admin asked
        // for) always gets first pick. Only then may a backfill claim use a
        // slot, and it can never occupy the reserved interactive slot.
        let claim = this.service.claimNextReplica(blocked, leaseMs, now, 'foreground');
        if (!claim) {
          if (this.backfillInflight >= backfillCopyLimit(settings.globalCopyConcurrency)) break;
          claim = this.service.claimNextReplica(blocked, leaseMs, now, 'backfill', true);
        }
        if (!claim) break;
        this.track(claim);
        if (
          claim.work_class === 'backfill' &&
          this.backfillInflight >= backfillCopyLimit(settings.globalCopyConcurrency)
        ) {
          break;
        }
        // If all remaining candidates are for a blocked media, claim returns
        // none on the next iteration because the block list now contains it.
      }
    } catch (error) {
      this.diag.error('worker.claim_failed', { error: error instanceof Error ? error.name : 'Error' });
    } finally {
      this.pumping = false;
      if (this.wakeWhilePumping) {
        this.wakeWhilePumping = false;
        this.wake();
      }
    }
  }

  private track(claim: ClaimedReplica): void {
    this.perMedia.set(claim.media_id, (this.perMedia.get(claim.media_id) ?? 0) + 1);
    if (claim.work_class === 'backfill') this.backfillInflight++;
    let promise!: Promise<void>;
    promise = this.runClaim(claim)
      .catch((error: unknown) => {
        this.diag.error('worker.replica_unexpected', {
          mediaId: claim.media_id,
          targetId: claim.target_id,
          error: error instanceof Error ? error.name : 'Error',
        });
      })
      .finally(() => {
        this.inflight.delete(promise);
        const remaining = (this.perMedia.get(claim.media_id) ?? 1) - 1;
        if (remaining <= 0) this.perMedia.delete(claim.media_id);
        else this.perMedia.set(claim.media_id, remaining);
        if (claim.work_class === 'backfill') this.backfillInflight--;
        this.wake();
      });
    this.inflight.add(promise);
  }

  private async runClaim(claim: ClaimedReplica): Promise<void> {
    await this.service.fileMutex.run(replicaLockKey(claim.media_id, claim.target_id), async () => {
      try {
        if (!this.service.isReplicaStillWanted(claim)) {
          this.service.abandonClaim(claim, this.service.clock.now());
          return;
        }
        if (claim.recheck_required === 1) await this.recheckExisting(claim);
        else await this.copyClaim(claim);
      } catch (error) {
        this.diag.warn('worker.replica_exception', {
          mediaId: claim.media_id,
          targetId: claim.target_id,
          code: error instanceof TargetFsError ? error.code : (error as NodeJS.ErrnoException | undefined)?.code ?? null,
        });
        const f = failureFrom(error);
        this.service.finishReplicaFailure(claim, f, this.service.clock.now());
      }
    });
  }

  private async recheckExisting(claim: ClaimedReplica): Promise<void> {
    const now = this.service.clock.now();
    try {
      const existing = await inspectFormal(claim.target_canonical_path, claim.album_name, claim.original_name);
      if (
        existing.kind === 'file' &&
        existing.size === claim.size_bytes &&
        existing.sha256 === claim.sha256
      ) {
        this.service.finishReplicaVerified(claim, now);
        return;
      }
      this.service.finishReplicaFailure(
        claim,
        {
          code: 'RECHECK_FAILED',
          message: '重新启用目录后复核发现原副本缺失或已变化，需要重新补齐。',
          retryable: true,
        },
        now,
      );
    } catch (error) {
      this.service.finishReplicaFailure(claim, failureFrom(error), now);
    }
  }

  private async copyClaim(claim: ClaimedReplica): Promise<void> {
    const service = this.service;
    let tempPath: string | null = null;
    try {
      const existing = await inspectFormal(claim.target_canonical_path, claim.album_name, claim.original_name);
      if (existing.kind === 'file') {
        if (existing.size === claim.size_bytes && existing.sha256 === claim.sha256) {
          if (!service.isReplicaStillWanted(claim)) {
            service.abandonClaim(claim, service.clock.now());
            return;
          }
          service.finishReplicaVerified(claim, service.clock.now());
          return;
        }
        service.finishReplicaFailure(
          claim,
          {
            code: 'NAME_CONTENT_CONFLICT',
            message: '同一图集中已有同名但内容不同的文件，服务器未覆盖。',
            retryable: false,
          },
          service.clock.now(),
        );
        return;
      }
      if (existing.kind === 'not-regular') {
        service.finishReplicaFailure(
          claim,
          {
            code: 'NAME_CONTENT_CONFLICT',
            message: '正式路径已被非普通文件或符号链接占用，服务器未跟随、未覆盖。',
            retryable: false,
          },
          service.clock.now(),
        );
        return;
      }

      const albumDir = await ensureAlbumDirectory(claim.target_canonical_path, claim.album_name);
      const tmpDir = await ensureInternalTmp(claim.target_canonical_path);
      await checkTargetFreeSpace(claim.target_canonical_path, claim.size_bytes);
      tempPath = tempPartPath(tmpDir, claim.media_id, claim.target_id);
      let copied = false;
      // Each pass either copies a source to our private temp file or
      // invalidates one bad source candidate. Bounded by the number of
      // configured targets + one staging source.
      for (let pass = 0; pass < 64 && !copied; pass++) {
        if (!service.isReplicaStillWanted(claim)) {
          service.abandonClaim(claim, service.clock.now());
          return;
        }
        const sources = service.sourceCandidates(claim);
        if (sources.staging) {
          if (sources.staging.size !== claim.size_bytes) {
            await service.discardCorruptStaging(claim.media_id, sources.staging.uploadId, service.clock.now());
            continue;
          }
          try {
            await copySourceToTemp(
              sources.staging.path,
              tempPath,
              claim.size_bytes,
              claim.sha256,
            );
            copied = true;
            break;
          } catch (error) {
            if (error instanceof SourceContentMismatch) {
              await service.discardCorruptStaging(claim.media_id, sources.staging.uploadId, service.clock.now());
              continue;
            }
            throw error;
          }
        }
        let usedReplicaSource = false;
        for (const candidate of sources.replicas) {
          if (!service.isReplicaStillWanted(claim)) {
            service.abandonClaim(claim, service.clock.now());
            return;
          }
          let metadata: Awaited<ReturnType<typeof statFormal>>;
          try {
            metadata = await statFormal(candidate.canonicalPath, claim.album_name, claim.original_name);
          } catch (error) {
            if (error instanceof TargetFsError) {
              // A source directory being unavailable does not invalidate its
              // last verified fact; just try the next available source.
              this.diag.warn('worker.source_unavailable', {
                mediaId: claim.media_id,
                sourceTargetId: candidate.targetId,
                code: error.code,
              });
              continue;
            }
            throw error;
          }
          if (metadata.kind !== 'file' || metadata.size !== claim.size_bytes) {
            service.revokeVerifiedSource(
              claim.media_id,
              candidate.targetId,
              metadata.kind === 'file' ? 'SOURCE_SIZE_MISMATCH' : 'SOURCE_MISSING',
              '用作复制源的已校验副本缺失或大小变化，已撤销该目录的校验。',
              service.clock.now(),
            );
            continue;
          }
          try {
            await copySourceToTemp(
              metadata.path,
              tempPath,
              claim.size_bytes,
              claim.sha256,
            );
            copied = true;
            usedReplicaSource = true;
            break;
          } catch (error) {
            if (error instanceof SourceContentMismatch) {
              service.revokeVerifiedSource(
                claim.media_id,
                candidate.targetId,
                'SOURCE_CONTENT_MISMATCH',
                '用作复制源的已校验副本内容变化，已撤销该目录的校验。',
                service.clock.now(),
              );
              continue;
            }
            throw error;
          }
        }
        if (copied) break;
        // All candidates were consumed/invalidated. The next candidates call
        // yields none, which falls through to NO_SOURCE below.
        if (usedReplicaSource) continue;
        const refreshed = service.sourceCandidates(claim);
        if (!refreshed.staging && refreshed.replicas.length === 0) {
          service.finishReplicaFailure(
            claim,
            {
              code: 'NO_SOURCE',
              message: '没有可读取的已校验源副本，无法完成该目录的补齐。',
              retryable: true,
            },
            service.clock.now(),
          );
          return;
        }
      }
      if (!copied || !tempPath) {
        service.finishReplicaFailure(
          claim,
          {
            code: 'NO_SOURCE',
            message: '没有可读取的已校验源副本，无法完成该目录的补齐。',
            retryable: true,
          },
          service.clock.now(),
        );
        return;
      }
      if (!service.isReplicaStillWanted(claim)) {
        await rm(tempPath, { force: true }).catch(() => undefined);
        service.abandonClaim(claim, service.clock.now());
        return;
      }
      const finalPath = formalPathInAlbumDir(albumDir, claim.original_name);
      try {
        await linkNoClobber(tempPath, finalPath);
      } catch (error) {
        if (error instanceof TargetFsError && error.errno === 'EEXIST') {
          const raced = await inspectFormal(claim.target_canonical_path, claim.album_name, claim.original_name);
          if (
            raced.kind === 'file' &&
            raced.size === claim.size_bytes &&
            raced.sha256 === claim.sha256 &&
            service.isReplicaStillWanted(claim)
          ) {
            await rm(tempPath, { force: true }).catch(() => undefined);
            service.finishReplicaVerified(claim, service.clock.now());
            return;
          }
          service.finishReplicaFailure(
            claim,
            {
              code: 'NAME_CONTENT_CONFLICT',
              message: '同一图集中已有同名但内容不同的文件，服务器未覆盖。',
              retryable: false,
            },
            service.clock.now(),
          );
          return;
        }
        throw error;
      }
      // The formal name now exists atomically. If the task/directory was
      // cancelled while link() was in flight, remove this newly linked name
      // (there was no pre-existing final before the link). Otherwise record
      // the already fsynced+verified file as VERIFIED.
      if (!service.isReplicaStillWanted(claim)) {
        await rm(finalPath, { force: true }).catch(() => undefined);
        await rm(tempPath, { force: true }).catch(() => undefined);
        service.abandonClaim(claim, service.clock.now());
        return;
      }
      service.finishReplicaVerified(claim, service.clock.now());
      await rm(tempPath, { force: true }).catch(() => undefined);
      tempPath = null;
    } catch (error) {
      this.diag.warn('worker.copy_failed', {
        mediaId: claim.media_id,
        targetId: claim.target_id,
        code: error instanceof TargetFsError ? error.code : ((error as NodeJS.ErrnoException | undefined)?.code ?? null),
      });
      service.finishReplicaFailure(claim, failureFrom(error), service.clock.now());
    } finally {
      if (tempPath) await rm(tempPath, { force: true }).catch(() => undefined);
    }
  }
}

/**
 * Verifies actual formal files, not cached state. Per-(media,target) mutexes
 * are acquired in sorted target order so copy/recheck/publish cannot race the
 * hash check for that replica. Targets are hashed independently and in turn.
 */
export class VerificationWorker {
  private running = false;
  private timer: NodeJS.Timeout | null = null;
  private readonly inflight = new Set<Promise<void>>();
  private pumping = false;

  constructor(
    private readonly service: BackupService,
    private readonly diag: Diagnostic,
  ) {}

  start(): void {
    if (this.running) return;
    this.running = true;
    this.timer = setInterval(() => this.wake(), 80);
    this.timer.unref?.();
    this.wake();
  }

  async stop(): Promise<void> {
    this.running = false;
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
    await Promise.allSettled([...this.inflight]);
  }

  wake(): void {
    if (!this.running) return;
    setImmediate(() => {
      void this.pump();
    });
  }

  private async pump(): Promise<void> {
    if (!this.running || this.pumping) return;
    this.pumping = true;
    try {
      while (this.running && this.inflight.size < this.service.settings().verificationConcurrency) {
        const job = this.service.claimNextVerification(this.service.clock.now());
        if (!job) break;
        let promise!: Promise<void>;
        promise = this.runJob(job.id, job.media_id)
          .catch((error: unknown) => {
            this.diag.error('worker.verification_unexpected', {
              verificationId: job.id,
              error: error instanceof Error ? error.name : 'Error',
            });
          })
          .finally(() => {
            this.inflight.delete(promise);
            this.wake();
          });
        this.inflight.add(promise);
      }
    } catch (error) {
      this.diag.error('worker.verification_claim_failed', {
        error: error instanceof Error ? error.name : 'Error',
      });
    } finally {
      this.pumping = false;
    }
  }

  private async runJob(jobId: string, mediaId: string): Promise<void> {
    const service = this.service;
    try {
      const media = service.mediaById(mediaId);
      if (!media) {
        service.finishVerification(jobId, [], service.clock.now());
        return;
      }
      const targets = service.enabledTargets().slice().sort((a, b) => a.id.localeCompare(b.id));
      const keys = targets.map((t) => replicaLockKey(mediaId, t.id));
      await service.fileMutex.withMany(keys, async () => {
        const checks: VerificationCheck[] = [];
        for (const target of targets) {
          const replica = service.replica(mediaId, target.id);
          if (!replica || replica.state !== 'VERIFIED' || replica.recheck_required === 1) {
            checks.push({
              targetId: target.id,
              displayName: target.display_name,
              classification: 'NOT_VERIFIED',
              finding:
                replica?.state === 'COPYING' || replica?.state === 'PENDING'
                  ? `目录「${target.display_name}」尚未完成校验（等待写入或正在写入）。`
                  : `目录「${target.display_name}」当前未完成校验。`,
            });
            continue;
          }
          try {
            const actual = await inspectFormal(target.canonical_path, media.album_name, media.original_name);
            if (actual.kind === 'file' && actual.size === media.size_bytes && actual.sha256 === media.sha256) {
              checks.push({
                targetId: target.id,
                displayName: target.display_name,
                classification: 'OK',
                finding: null,
              });
            } else {
              const missing = actual.kind === 'missing';
              checks.push({
                targetId: target.id,
                displayName: target.display_name,
                classification: missing ? 'MISSING' : 'MISMATCH',
                finding: missing
                  ? `目录「${target.display_name}」中的正式文件不存在，已撤销该目录的校验。`
                  : `目录「${target.display_name}」中的文件内容与原件不一致，已撤销该目录的校验。`,
              });
            }
          } catch (error) {
            const code = error instanceof TargetFsError ? error.code : 'IO';
            this.diag.warn('verification.target_unreadable', {
              verificationId: jobId,
              mediaId,
              targetId: target.id,
              code,
            });
            checks.push({
              targetId: target.id,
              displayName: target.display_name,
              classification: 'UNREADABLE',
              finding: `目录「${target.display_name}」当前无法读取或不可用，已撤销该目录的校验。`,
            });
          }
        }
        service.finishVerification(jobId, checks, service.clock.now());
      });
    } catch (error) {
      this.diag.error('worker.verification_failed', {
        verificationId: jobId,
        error: error instanceof Error ? error.name : 'Error',
      });
      try {
        service.resetVerificationQueued(jobId);
      } catch {
        // leave for startup recovery
      }
    }
  }
}
