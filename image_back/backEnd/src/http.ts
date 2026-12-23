import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import cookie from '@fastify/cookie';
import Fastify, {
  type FastifyInstance,
  type FastifyReply,
  type FastifyRequest,
} from 'fastify';
import type { AdminSessionInfo } from './admin-service.js';
import { AppError, Errors, errorBody } from './errors.js';
import {
  contentDisposition,
  contentEtag,
  createContentStream,
  decideContentRange,
} from './library-http.js';
import { API_VERSION, VERSION, type BackendRuntime } from './runtime.js';
import {
  integerPathId,
  validateId,
  validateIdempotencyKey,
  validateLimit,
} from './validation.js';

declare module 'fastify' {
  interface FastifyRequest {
    adminSession: AdminSessionInfo | undefined;
    logAccess: 'client' | 'admin' | undefined;
  }
}

const ADMIN_COOKIE = 'ib_admin';
const ADMIN_HTML = fileURLToPath(new URL('../admin.html', import.meta.url));
const MAX_OCTET_BODY = 16 * 1024 * 1024 + 4096;

const ADMIN_CSP =
  "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
  "connect-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";

function rawPathParam(value: unknown): string {
  return typeof value === 'string' ? value : '';
}

function headerText(value: string | string[] | undefined): string | undefined {
  return typeof value === 'string' ? value : Array.isArray(value) ? value[0] : undefined;
}

export function buildApp(runtime: BackendRuntime): FastifyInstance {
  const app = Fastify({
    logger: false,
    bodyLimit: 64 * 1024 * 1024,
    trustProxy: false,
  });
  app.register(cookie);
  app.addContentTypeParser(
    'application/octet-stream',
    { parseAs: 'buffer', bodyLimit: MAX_OCTET_BODY },
    (_request, body, done) => done(null, body),
  );

  app.addHook('onRequest', async (request, reply) => {
    reply.header('X-Content-Type-Options', 'nosniff');
    reply.header('Referrer-Policy', 'no-referrer');
    reply.header('X-Frame-Options', 'DENY');
    if (request.url.startsWith('/api/') || request.url.startsWith('/admin')) {
      reply.header('Cache-Control', 'no-store');
    }
    request.adminSession = undefined;
    request.logAccess = undefined;
  });
  if (process.env.IMAGEBACK_TRACE_REQUESTS === '1') {
    app.addHook('onResponse', async (request, reply) => {
      runtime.diag.info('http.response', {
        method: request.method,
        route: request.routeOptions?.url ?? 'not-found',
        statusCode: reply.statusCode,
        remoteAddress: request.ip,
      });
    });
    app.server.on('clientError', (error, socket) => {
      runtime.diag.warn('http.client_error', {
        errorCode: (error as NodeJS.ErrnoException).code ?? null,
        remoteAddress: (socket as { remoteAddress?: string }).remoteAddress ?? null,
      });
    });
  }

  const requireClient = async (request: FastifyRequest): Promise<void> => {
    if (!runtime.auth.verifyClientAuthorization(request.headers.authorization)) {
      throw Errors.unauthenticated();
    }
  };

  const requireAdmin = async (request: FastifyRequest): Promise<void> => {
    const raw = request.cookies?.[ADMIN_COOKIE];
    const session = runtime.auth.getSession(raw, runtime.clock.now());
    if (!session) throw Errors.adminUnauthenticated();
    request.adminSession = session;
  };

  const requireCsrf = async (request: FastifyRequest, reply: FastifyReply): Promise<void> => {
    const session = request.adminSession;
    if (!session) throw Errors.adminUnauthenticated();
    const method = request.method.toUpperCase();
    if (method === 'GET' || method === 'HEAD' || method === 'OPTIONS') return;
    if (!runtime.auth.verifyCsrf(session, headerText(request.headers['x-csrf-token']))) {
      reply.header('Cache-Control', 'no-store');
      throw Errors.csrf();
    }
  };

  const requireAdminWrite = [requireAdmin, requireCsrf];

  const requireLogsAccess = async (request: FastifyRequest): Promise<void> => {
    if (runtime.auth.verifyClientAuthorization(request.headers.authorization)) {
      request.logAccess = 'client';
      return;
    }
    const raw = request.cookies?.[ADMIN_COOKIE];
    const session = runtime.auth.getSession(raw, runtime.clock.now());
    if (!session) throw Errors.unauthenticated();
    request.adminSession = session;
    request.logAccess = 'admin';
    const method = request.method.toUpperCase();
    if (method !== 'GET' && method !== 'HEAD' && method !== 'OPTIONS') {
      if (!runtime.auth.verifyCsrf(session, headerText(request.headers['x-csrf-token']))) {
        throw Errors.csrf();
      }
    }
  };

  // -----------------------------------------------------------------
  // Public health and single HTML admin shell
  // -----------------------------------------------------------------
  app.get('/health', async (_request, reply) => {
    reply.header('Cache-Control', 'no-store');
    return { version: VERSION, apiVersion: API_VERSION, ready: true };
  });

  app.get('/favicon.ico', async (_request, reply) => reply.code(204).send());
  app.get('/admin', async (_request, reply) => serveAdmin(reply));
  app.get('/admin/', async (_request, reply) => serveAdmin(reply));

  async function serveAdmin(reply: FastifyReply): Promise<string> {
    let html: string;
    try {
      html = await readFile(ADMIN_HTML, 'utf8');
    } catch {
      throw Errors.internal('管理员配置页文件缺失，请检查后端安装目录');
    }
    reply
      .header('Content-Type', 'text/html; charset=utf-8')
      .header('Content-Security-Policy', ADMIN_CSP)
      .header('X-Frame-Options', 'DENY')
      .header('Cache-Control', 'no-store');
    return html;
  }

  // -----------------------------------------------------------------
  // Android App v1 API
  // -----------------------------------------------------------------
  app.post('/api/v1/media/status', { preHandler: requireClient }, async (request) => {
    return runtime.service.status(request.body);
  });

  app.post('/api/v1/operations', { preHandler: requireClient }, async (request, reply) => {
    const key = validateIdempotencyKey(request.headers['idempotency-key']);
    const result = runtime.service.createOperation(key, request.body);
    reply.code(result.created ? 201 : 200);
    return result.operation;
  });

  app.get('/api/v1/operations/:id', { preHandler: requireClient }, async (request) => {
    return runtime.service.getOperation(validateId(rawPathParam((request.params as Record<string, unknown>).id), '操作 ID'));
  });

  app.get('/api/v1/uploads/:id', { preHandler: requireClient }, async (request) => {
    return runtime.service.getUpload(validateId(rawPathParam((request.params as Record<string, unknown>).id), '上传会话 ID'));
  });

  app.put('/api/v1/uploads/:id/chunks/:seq', { preHandler: requireClient }, async (request) => {
    const params = request.params as Record<string, unknown>;
    const uploadId = validateId(rawPathParam(params.id), '上传会话 ID');
    const seq = integerPathId(rawPathParam(params.seq), '分片序号');
    const contentType = headerText(request.headers['content-type']);
    if (!contentType || !contentType.toLowerCase().startsWith('application/octet-stream')) {
      throw Errors.chunkRejected('分片请求必须使用 Content-Type: application/octet-stream', 422);
    }
    const sha = headerText(request.headers['x-chunk-sha256']);
    return runtime.service.putChunk(uploadId, seq, sha, request.body);
  });

  app.post('/api/v1/uploads/:id/complete', { preHandler: requireClient }, async (request) => {
    const uploadId = validateId(rawPathParam((request.params as Record<string, unknown>).id), '上传会话 ID');
    return runtime.service.completeUpload(uploadId);
  });

  app.post('/api/v1/media/:id/verify', { preHandler: requireClient }, async (request) => {
    const mediaId = validateId(rawPathParam((request.params as Record<string, unknown>).id), '媒体 ID');
    return runtime.service.startVerification(mediaId);
  });

  app.get('/api/v1/verifications/:id', { preHandler: requireClient }, async (request) => {
    return runtime.service.getVerification(
      validateId(rawPathParam((request.params as Record<string, unknown>).id), '复核任务 ID'),
    );
  });

  app.get('/api/v1/settings/backfill', { preHandler: requireClient }, async () => {
    runtime.service.tickBackfill(runtime.clock.now());
    return runtime.service.getBackfill();
  });

  app.put('/api/v1/settings/backfill', { preHandler: requireClient }, async (request) => {
    return runtime.service.updateBackfill(request.body);
  });

  app.delete(
    '/api/v1/settings/backfill/doubtful/:mediaId',
    { preHandler: requireClient },
    async (request) => {
      const mediaId = validateId(
        rawPathParam((request.params as Record<string, unknown>).mediaId),
        '媒体 ID',
      );
      return runtime.service.dismissBackfillDoubtful(mediaId);
    },
  );

  // -----------------------------------------------------------------
  // Online library: authenticated read-only metadata, thumbnails and bytes.
  // -----------------------------------------------------------------
  app.get(
    '/api/v1/library/albums',
    { preHandler: requireClient, exposeHeadRoute: false },
    async (request) => {
      const query = request.query as Record<string, unknown>;
      const limit = validateLimit(query.limit, 50, 100);
      return runtime.library.listAlbums(limit, query.cursor);
    },
  );

  app.get(
    '/api/v1/library/albums/:albumId/media',
    { preHandler: requireClient, exposeHeadRoute: false },
    async (request) => {
      const query = request.query as Record<string, unknown>;
      const limit = validateLimit(query.limit, 60, 100);
      const albumId = rawPathParam((request.params as Record<string, unknown>).albumId);
      return runtime.library.getAlbumMedia(albumId, limit, query.cursor);
    },
  );

  app.get(
    '/api/v1/library/media/:mediaId/thumbnail',
    { preHandler: requireClient, exposeHeadRoute: false },
    async (request, reply) => {
      const mediaId = rawPathParam((request.params as Record<string, unknown>).mediaId);
      const thumbnail = await runtime.thumbnails.getThumbnail(mediaId);
      return reply
        .code(200)
        .header('Content-Type', thumbnail.contentType)
        .header('Content-Length', String(thumbnail.body.length))
        .header('Cache-Control', 'private, max-age=3600')
        .header('ETag', thumbnail.etag)
        .send(thumbnail.body);
    },
  );

  async function serveLibraryContent(
    request: FastifyRequest,
    reply: FastifyReply,
    headOnly: boolean,
  ): Promise<FastifyReply> {
    const mediaId = rawPathParam((request.params as Record<string, unknown>).mediaId);
    const opened = await runtime.library.openVerifiedSource(mediaId);
    const { media, file } = opened;
    try {
      const etag = contentEtag(media.sha256, media.size_bytes);
      const decision = decideContentRange(
        headerText(request.headers.range),
        headerText(request.headers['if-range']),
        etag,
        media.size_bytes,
      );
      const length = decision.end - decision.start + 1;
      reply
        .code(decision.partial ? 206 : 200)
        .header('Content-Type', media.mime_type)
        .header('Content-Length', String(length))
        .header('Accept-Ranges', 'bytes')
        .header('ETag', etag)
        .header('Cache-Control', 'private, no-store')
        .header('Content-Disposition', contentDisposition(media.original_name))
        .header('Content-Security-Policy', "default-src 'none'; sandbox");
      if (decision.partial) {
        reply.header(
          'Content-Range',
          `bytes ${decision.start}-${decision.end}/${media.size_bytes}`,
        );
      }
      if (headOnly) {
        await file.handle.close().catch(() => undefined);
        return reply.send();
      }
      const stream = createContentStream(file, decision.start, decision.end, media.sha256);
      void stream.completed.then((ok) => {
        if (!ok) {
          // The response was already started. The client sees an aborted
          // transfer and retries; never splice a different replica into it.
          runtime.diag.warn('library.content_stream_aborted', { mediaId });
          if (!reply.raw.destroyed) reply.raw.destroy();
        }
      });
      return reply.send(stream.body);
    } catch (error) {
      await file.handle.close().catch(() => undefined);
      throw error;
    }
  }

  app.get(
    '/api/v1/library/media/:mediaId/content',
    { preHandler: requireClient, exposeHeadRoute: false },
    async (request, reply) => serveLibraryContent(request, reply, false),
  );

  app.head('/api/v1/library/media/:mediaId/content', { preHandler: requireClient }, async (request, reply) =>
    serveLibraryContent(request, reply, true),
  );

  // Logs accept either the Client Bearer (normal App path) or the independent
  // admin cookie (admin HTML); admin writes additionally require CSRF.
  app.get('/api/v1/logs', { preHandler: requireLogsAccess }, async (request) => {
    const query = request.query as Record<string, unknown>;
    const limit = validateLimit(query.limit, 30, 100);
    const cursor = typeof query.cursor === 'string' ? query.cursor : undefined;
    if (query.cursor !== undefined && typeof query.cursor !== 'string') throw Errors.invalid('cursor 格式不正确');
    return runtime.service.listLogs(limit, cursor);
  });

  app.get('/api/v1/logs/:id', { preHandler: requireLogsAccess }, async (request) => {
    return runtime.service.getLog(validateId(rawPathParam((request.params as Record<string, unknown>).id), '日志 ID'));
  });

  app.delete('/api/v1/logs/:id', { preHandler: requireLogsAccess }, async (request) => {
    const id = validateId(rawPathParam((request.params as Record<string, unknown>).id), '日志 ID');
    if (!runtime.service.deleteLog(id)) throw Errors.notFound('日志不存在或已删除');
    return { deleted: true, id };
  });

  app.post('/api/v1/logs/batch-delete', { preHandler: requireLogsAccess }, async (request) => {
    return runtime.service.batchDeleteLogs(request.body);
  });

  // -----------------------------------------------------------------
  // Independent admin session + same-origin admin API
  // -----------------------------------------------------------------
  app.get('/api/v1/admin/session', async (request) => {
    return runtime.admin.getSessionStatus(request.cookies?.[ADMIN_COOKIE]);
  });

  app.post('/api/v1/admin/session', async (request, reply) => {
    const result = await runtime.admin.login(request.ip, request.body);
    reply.setCookie(ADMIN_COOKIE, result.token, {
      path: '/',
      httpOnly: true,
      sameSite: 'strict',
      secure: false, // current LAN HTTP scope; use a TLS reverse proxy off-LAN
      maxAge: Math.floor((result.expiresAt - runtime.clock.now()) / 1000),
    });
    return {
      authenticated: true,
      configuredNow: result.configuredNow,
      csrfToken: result.csrfToken,
      expiresAt: result.expiresAt,
    };
  });

  app.delete('/api/v1/admin/session', { preHandler: requireAdminWrite }, async (request, reply) => {
    runtime.admin.logout(request.cookies?.[ADMIN_COOKIE]);
    reply.clearCookie(ADMIN_COOKIE, { path: '/' });
    return { authenticated: false };
  });

  app.get('/api/v1/admin/overview', { preHandler: [requireAdmin] }, async () => {
    return runtime.admin.overview();
  });

  app.get('/api/v1/admin/settings', { preHandler: [requireAdmin] }, async () => {
    return runtime.admin.getSettingsInfo();
  });

  app.put('/api/v1/admin/settings', { preHandler: requireAdminWrite }, async (request) => {
    return runtime.admin.updateSettings(request.body);
  });

  app.get('/api/v1/admin/targets', { preHandler: [requireAdmin] }, async (request) => {
    const query = request.query as Record<string, unknown>;
    return runtime.admin.listTargets({
      includeRemoved: query.includeRemoved === '1',
      probe: query.probe !== '0',
    });
  });

  app.post('/api/v1/admin/targets', { preHandler: requireAdminWrite }, async (request, reply) => {
    const result = await runtime.admin.addTarget(request.body);
    reply.code(201);
    return result;
  });

  app.patch('/api/v1/admin/targets/:id', { preHandler: requireAdminWrite }, async (request) => {
    const id = validateId(rawPathParam((request.params as Record<string, unknown>).id), '目录 ID');
    return runtime.admin.updateTarget(id, request.body);
  });

  app.delete('/api/v1/admin/targets/:id', { preHandler: requireAdminWrite }, async (request) => {
    const id = validateId(rawPathParam((request.params as Record<string, unknown>).id), '目录 ID');
    return runtime.admin.removeTarget(id);
  });

  app.post('/api/v1/admin/targets/:id/restore', { preHandler: requireAdminWrite }, async (request) => {
    const id = validateId(rawPathParam((request.params as Record<string, unknown>).id), '目录 ID');
    return runtime.admin.restoreTarget(id);
  });

  app.post('/api/v1/admin/targets/:id/probe', { preHandler: requireAdminWrite }, async (request) => {
    const id = validateId(rawPathParam((request.params as Record<string, unknown>).id), '目录 ID');
    return runtime.admin.probeTargetById(id);
  });

  app.post('/api/v1/admin/client-token/rotate', { preHandler: requireAdminWrite }, async () => {
    return runtime.admin.rotateClientToken();
  });

  app.post('/api/v1/admin/backfill/cancel', { preHandler: requireAdminWrite }, async () => {
    return runtime.admin.cancelBackfill();
  });

  app.get('/api/v1/admin/backfill', { preHandler: [requireAdmin] }, async () => {
    return runtime.admin.getBackfill();
  });

  app.delete(
    '/api/v1/admin/backfill/doubtful/:mediaId',
    { preHandler: requireAdminWrite },
    async (request) => {
      const mediaId = validateId(
        rawPathParam((request.params as Record<string, unknown>).mediaId),
        '媒体 ID',
      );
      return runtime.admin.dismissBackfillDoubtful(mediaId);
    },
  );

  app.post('/api/v1/admin/password', { preHandler: requireAdminWrite }, async (request) => {
    runtime.admin.changePassword(request.adminSession!, request.body);
    return { changed: true };
  });

  // -----------------------------------------------------------------
  // Unified error envelope: every non-2xx JSON response has error.code etc.
  // -----------------------------------------------------------------
  app.setNotFoundHandler((_request, reply) => {
    reply.code(404).send(errorBody('NOT_FOUND', '接口不存在', false));
  });

  app.setErrorHandler((error: unknown, request, reply) => {
    if (error instanceof AppError) {
      for (const [name, value] of Object.entries(error.headers)) reply.header(name, value);
      return reply.code(error.statusCode).send(errorBody(error.code, error.message, error.retryable));
    }
    const e = error as { code?: string; statusCode?: number; name?: string };
    if (e.code === 'FST_ERR_CTP_BODY_TOO_LARGE') {
      if (request.url.includes('/chunks/')) {
        const wrapped = Errors.chunkRejected('分片请求体超过服务器允许的大小', 422);
        return reply.code(wrapped.statusCode).send(errorBody(wrapped.code, wrapped.message, wrapped.retryable));
      }
      const wrapped = Errors.invalid('请求体超过服务器允许的大小限制');
      return reply.code(413).send(errorBody(wrapped.code, wrapped.message, wrapped.retryable));
    }
    if (typeof e.code === 'string' && e.code.startsWith('FST_ERR_CTP')) {
      const wrapped = Errors.invalid('Content-Type 不受支持，或请求体不是有效的 UTF-8 JSON');
      return reply.code(wrapped.statusCode).send(errorBody(wrapped.code, wrapped.message, wrapped.retryable));
    }
    runtime.diag.error('http.unhandled_error', {
      method: request.method,
      route: request.routeOptions?.url ?? 'unknown',
      errorName: e.name ?? 'Error',
      errorCode: e.code ?? null,
    });
    const wrapped = Errors.internal();
    return reply.code(wrapped.statusCode).send(errorBody(wrapped.code, wrapped.message, wrapped.retryable));
  });

  return app;
}
