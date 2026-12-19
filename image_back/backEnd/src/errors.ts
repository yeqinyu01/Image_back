/**
 * Stable errors that cross the App API boundary. `message` is deliberately
 * user-readable: the Android client displays it for several error codes.
 * Internal exception detail belongs in diagnostics, never in these messages.
 */
export type ErrorCode =
  | 'UNAUTHENTICATED'
  | 'NOT_FOUND'
  | 'NO_ENABLED_TARGETS'
  | 'NAME_CONTENT_CONFLICT'
  | 'INVALID_INPUT'
  | 'CHUNK_REJECTED'
  | 'HASH_MISMATCH'
  | 'UPLOAD_STATE_INVALID'
  | 'BACKFILL_TIME_UNCHANGED'
  | 'TARGET_UNAVAILABLE'
  | 'TARGET_NO_SPACE'
  | 'TARGET_IO_ERROR'
  | 'BATCH_LIMIT_EXCEEDED'
  | 'CSRF_FAILED'
  | 'RATE_LIMITED'
  | 'INTERNAL_ERROR';

export class AppError extends Error {
  readonly code: ErrorCode;
  readonly statusCode: number;
  readonly retryable: boolean;

  constructor(code: ErrorCode, statusCode: number, message: string, retryable: boolean) {
    super(message);
    this.name = 'AppError';
    this.code = code;
    this.statusCode = statusCode;
    this.retryable = retryable;
  }
}

export function errorBody(code: string, message: string, retryable: boolean): {
  error: { code: string; message: string; retryable: boolean };
} {
  return { error: { code, message, retryable } };
}

export const Errors = {
  unauthenticated(message = '访问令牌无效或已失效'): AppError {
    return new AppError('UNAUTHENTICATED', 401, message, false);
  },
  adminUnauthenticated(message = '管理员未登录或会话已过期'): AppError {
    return new AppError('UNAUTHENTICATED', 401, message, false);
  },
  notFound(message = '请求的对象不存在'): AppError {
    return new AppError('NOT_FOUND', 404, message, false);
  },
  noTargets(): AppError {
    return new AppError('NO_ENABLED_TARGETS', 409, '后端还没有启用的备份目录，请联系管理员先完成配置', false);
  },
  conflict(message = '同一图集中已有同名但内容不同的文件，服务器拒绝覆盖'): AppError {
    return new AppError('NAME_CONTENT_CONFLICT', 409, message, false);
  },
  invalid(message: string): AppError {
    return new AppError('INVALID_INPUT', 422, message, false);
  },
  chunkRejected(message: string, statusCode = 422): AppError {
    return new AppError('CHUNK_REJECTED', statusCode, message, false);
  },
  hashMismatch(message = '原文件内容或大小与声明不一致，本次未写入备份'): AppError {
    return new AppError('HASH_MISMATCH', 422, message, false);
  },
  uploadStateInvalid(message: string): AppError {
    return new AppError('UPLOAD_STATE_INVALID', 409, message, false);
  },
  backfillTimeUnchanged(): AppError {
    return new AppError(
      'BACKFILL_TIME_UNCHANGED',
      409,
      '上一次补齐的时间已经失效，请先修改日期和时间再开启',
      false,
    );
  },
  targetUnavailable(message = '备份目录当前不可用，请管理员检查目录或挂载状态'): AppError {
    return new AppError('TARGET_UNAVAILABLE', 503, message, true);
  },
  targetNoSpace(message = '备份目录空间不足，请管理员清理空间'): AppError {
    return new AppError('TARGET_NO_SPACE', 507, message, true);
  },
  targetIo(message = '写入备份目录失败，请管理员检查磁盘或权限'): AppError {
    return new AppError('TARGET_IO_ERROR', 500, message, true);
  },
  batchLimit(): AppError {
    return new AppError('BATCH_LIMIT_EXCEEDED', 422, '单次最多删除 500 条日志，请分批处理', false);
  },
  csrf(message = '管理员请求缺少有效的 CSRF 令牌'): AppError {
    return new AppError('CSRF_FAILED', 403, message, false);
  },
  rateLimited(message = '尝试次数过多，请稍后再试'): AppError {
    return new AppError('RATE_LIMITED', 429, message, true);
  },
  internal(message = '服务器内部错误，请稍后重试'): AppError {
    return new AppError('INTERNAL_ERROR', 500, message, true);
  },
} as const;
