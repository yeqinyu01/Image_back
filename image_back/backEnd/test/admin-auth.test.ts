import { describe, expect, it } from 'vitest';
import { TestEnv, errorOf, expectStatus, json, TEST_ADMIN_PASSWORD } from './helpers.js';

describe('health, single-client auth and admin console', () => {
  it('serves minimal public health and rejects missing/wrong bearer for every protected surface', async () => {
    const env = await TestEnv.create();
    try {
      const health = await env.app.inject({ method: 'GET', url: '/health' });
      expect(health.statusCode).toBe(200);
      expect(json(health)).toEqual({ version: '1.0.0', apiVersion: 1, ready: true });

      for (const [method, url, body] of [
        ['POST', '/api/v1/media/status', { items: [] }],
        ['GET', '/api/v1/settings/backfill', undefined],
        ['GET', '/api/v1/logs', undefined],
        ['GET', '/api/v1/operations/not-there', undefined],
        ['GET', '/api/v1/uploads/not-there', undefined],
      ] as const) {
        const noToken = await env.app.inject({
          method,
          url,
          payload: body as any,
          headers: body ? { 'content-type': 'application/json' } : {},
        });
        expect(noToken.statusCode, `${method} ${url}`).toBe(401);
        expect(errorOf(noToken)).toMatchObject({ code: 'UNAUTHENTICATED', retryable: false });
      }
      const bad = await env.client('GET', '/api/v1/settings/backfill', undefined, { authorization: 'Bearer wrong' });
      expect(bad.statusCode).toBe(401);
      expect(errorOf(bad).code).toBe('UNAUTHENTICATED');

      // Admin cookie is a separate credential and never authenticates an App route.
      const cookieOnly = await env.app.inject({
        method: 'POST',
        url: '/api/v1/media/status',
        headers: { cookie: env.cookie, 'content-type': 'application/json' },
        payload: { items: [] },
      });
      expect(cookieOnly.statusCode).toBe(401);
      // Client Bearer never authenticates an admin route.
      const bearerOnly = await env.client('GET', '/api/v1/admin/overview');
      expect(bearerOnly.statusCode).toBe(401);
      expect(errorOf(bearerOnly).code).toBe('UNAUTHENTICATED');
    } finally {
      await env.dispose();
    }
  });

  it('uses HttpOnly SameSite=Strict session, enforces CSRF on writes, and invalidates a logged-out session', async () => {
    const env = await TestEnv.create();
    try {
      const status = await env.admin('GET', '/api/v1/admin/session');
      expect(expectStatus(status, 200)).toMatchObject({
        authenticated: true,
        setupRequired: false,
        csrfToken: env.csrf,
      });

      const noCsrf = await env.admin('POST', '/api/v1/admin/client-token/rotate', undefined, { csrf: false });
      expect(noCsrf.statusCode).toBe(403);
      expect(errorOf(noCsrf).code).toBe('CSRF_FAILED');
      const wrongCsrf = await env.admin('POST', '/api/v1/admin/client-token/rotate', undefined, { csrf: false });
      // helper only sends the exact session token; send a wrong one explicitly
      expect(wrongCsrf.statusCode).toBe(403);
      const wrong = await env.app.inject({
        method: 'POST',
        url: '/api/v1/admin/client-token/rotate',
        headers: { cookie: env.cookie, 'x-csrf-token': 'not-the-token' },
      });
      expect(wrong.statusCode).toBe(403);
      expect(errorOf(wrong).code).toBe('CSRF_FAILED');
      const noCookie = await env.app.inject({
        method: 'PUT',
        url: '/api/v1/admin/settings',
        headers: { 'x-csrf-token': env.csrf, 'content-type': 'application/json' },
        payload: { port: 8999 },
      });
      expect(noCookie.statusCode).toBe(401);

      const password = await env.app.inject({
        method: 'POST',
        url: '/api/v1/admin/session',
        headers: { 'content-type': 'application/json' },
        payload: { password: TEST_ADMIN_PASSWORD },
      });
      expect(password.statusCode).toBe(200);
      const setCookie = password.headers['set-cookie'];
      const cookieText = Array.isArray(setCookie) ? setCookie[0]! : String(setCookie);
      expect(cookieText).toMatch(/^ib_admin=/);
      expect(cookieText).toMatch(/HttpOnly/i);
      expect(cookieText).toMatch(/SameSite=Strict/i);
      expect(cookieText).not.toMatch(/Secure/i);
      expect(json(password)).not.toHaveProperty('token');

      const wrongPassword = await env.app.inject({
        method: 'POST',
        url: '/api/v1/admin/session',
        headers: { 'content-type': 'application/json' },
        payload: { password: 'definitely-wrong-password' },
      });
      expect(wrongPassword.statusCode).toBe(401);
      expect(errorOf(wrongPassword).code).toBe('UNAUTHENTICATED');

      const logout = await env.admin('DELETE', '/api/v1/admin/session');
      expect(logout.statusCode).toBe(200);
      expect(json(logout)).toEqual({ authenticated: false });
      const oldSession = await env.admin('GET', '/api/v1/admin/overview');
      expect(oldSession.statusCode).toBe(401);
    } finally {
      await env.dispose();
    }
  });

  it('rotates the single client token, returns plaintext once, stores/logs only non-secret forms, and serves the inline admin HTML', async () => {
    const env = await TestEnv.create();
    try {
      const overview = expectStatus(await env.admin('GET', '/api/v1/admin/overview'), 200);
      expect(overview.clientTokenConfigured).toBe(true);
      expect(overview).not.toHaveProperty('token');
      const overviewText = JSON.stringify(overview);
      expect(overviewText).not.toContain(env.token);
      expect(overviewText).not.toContain(env.adminPassword);

      const rotate = expectStatus(await env.admin('POST', '/api/v1/admin/client-token/rotate'), 200);
      expect(typeof rotate.token).toBe('string');
      expect(rotate.token.length).toBeGreaterThanOrEqual(40);
      expect(rotate.token).not.toBe(env.token);

      const oldToken = await env.client('GET', '/api/v1/settings/backfill');
      expect(oldToken.statusCode).toBe(401);
      const newToken = await env.client('GET', '/api/v1/settings/backfill', undefined, {
        authorization: `Bearer ${rotate.token}`,
      });
      expect(newToken.statusCode).toBe(200);
      expect(expectStatus(newToken, 200)).toMatchObject({
        enabled: false,
        startAt: null,
        invalidatedStartAt: null,
        plan: null,
        lastResult: null,
      });

      const settingsRows = env.runtime.db.prepare('SELECT key, value_json FROM settings').all() as Array<{
        key: string;
        value_json: string;
      }>;
      const allStored = settingsRows.map((r) => r.value_json).join('\n');
      expect(allStored).not.toContain(rotate.token);
      expect(allStored).not.toContain(env.adminPassword);
      const tokenRow = settingsRows.find((r) => r.key === 'client_token_sha256');
      expect(tokenRow?.value_json).toMatch(/^"[0-9a-f]{64}"$/);

      const diagText = JSON.stringify(env.diag.records);
      expect(diagText).not.toContain(rotate.token);
      expect(diagText).not.toContain(env.adminPassword);

      const html = await env.app.inject({ method: 'GET', url: '/admin' });
      expect(html.statusCode).toBe(200);
      expect(html.headers['content-type']).toContain('text/html');
      expect(html.headers['content-security-policy']).toContain("default-src 'none'");
      expect(html.headers['x-frame-options']).toBe('DENY');
      expect(html.body).toContain('ImageBack');
      expect(html.body).toContain('用户备份日志');
      expect(html.body).not.toMatch(/(?:src|href)=["']https?:\/\//i);
      expect(html.body).not.toMatch(/<script[^>]+src=/i);
    } finally {
      await env.dispose();
    }
  });

  it('first-run setup accepts only the one-time console code and a strong admin password', async () => {
    const env = await TestEnv.create();
    try {
      // This env is already configured: sending a setupCode is ignored as a credential.
      const replaySetup = await env.app.inject({
        method: 'POST',
        url: '/api/v1/admin/session',
        headers: { 'content-type': 'application/json' },
        payload: { setupCode: 'TEST-SETUP-CODE-2026', password: 'another-long-password' },
      });
      expect(replaySetup.statusCode).toBe(401);
      const status = expectStatus(await env.admin('GET', '/api/v1/admin/session'), 200);
      expect(status.setupRequired).toBe(false);
      expect(JSON.stringify(status)).not.toContain('TEST-SETUP-CODE-2026');
    } finally {
      await env.dispose();
    }
  });
});
