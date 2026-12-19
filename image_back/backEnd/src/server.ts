import { fileURLToPath } from 'node:url';
import { resolve } from 'node:path';
import { buildApp } from './http.js';
import { createRuntime } from './runtime.js';
import { API_VERSION, VERSION } from './runtime.js';

interface CliOptions {
  dataDir?: string;
  host?: string;
  port?: number;
  setupCode?: string;
}

function usage(): string {
  return [
    'ImageBack backend ' + VERSION,
    '',
    'Usage: npm start -- [options]',
    '  --data-dir <absolute-or-relative-dir>   SQLite, staging and diagnostics root',
    '  --host <listen-ip>                      Temporary override of saved listen address',
    '  --port <1-65535>                        Temporary override of saved port',
    '  --setup-code <code>                     One-time admin setup code for an unconfigured DB',
    '  --help                                  Show this help',
    '',
    'Environment overrides: IMAGEBACK_DATA_DIR, IMAGEBACK_HOST, IMAGEBACK_PORT, IMAGEBACK_SETUP_CODE',
    'Bundled runtime requirement: Node.js 24+.',
  ].join('\n');
}

function parseCli(argv: string[]): CliOptions {
  const result: CliOptions = {};
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]!;
    if (arg === '--help' || arg === '-h') {
      console.log(usage());
      process.exit(0);
    }
    const take = (): string => {
      const value = argv[++i];
      if (value === undefined) throw new Error(`缺少参数值：${arg}`);
      return value;
    };
    if (arg === '--data-dir') result.dataDir = take();
    else if (arg === '--host') result.host = take();
    else if (arg === '--setup-code') result.setupCode = take();
    else if (arg === '--port') {
      const raw = take();
      if (!/^[0-9]+$/.test(raw)) throw new Error('--port 必须是 1 到 65535 的整数');
      const port = Number(raw);
      if (!Number.isSafeInteger(port) || port < 1 || port > 65535) throw new Error('--port 必须是 1 到 65535 的整数');
      result.port = port;
    } else {
      throw new Error(`未知参数：${arg}`);
    }
  }
  return result;
}

async function main(): Promise<void> {
  let cli: CliOptions;
  try {
    cli = parseCli(process.argv.slice(2));
  } catch (error) {
    console.error(error instanceof Error ? error.message : '参数错误');
    console.error(usage());
    process.exitCode = 2;
    return;
  }
  const projectRoot = fileURLToPath(new URL('../', import.meta.url));
  const dataDir = resolve(cli.dataDir ?? process.env.IMAGEBACK_DATA_DIR ?? resolve(projectRoot, 'data'));
  let hostOverride: string | undefined = cli.host ?? process.env.IMAGEBACK_HOST;
  let portOverride: number | undefined = cli.port;
  if (portOverride === undefined && process.env.IMAGEBACK_PORT) {
    const raw = process.env.IMAGEBACK_PORT;
    const parsed = /^[0-9]+$/.test(raw) ? Number(raw) : NaN;
    if (!Number.isSafeInteger(parsed) || parsed < 1 || parsed > 65535) {
      console.error('IMAGEBACK_PORT 必须是 1 到 65535 的整数');
      process.exitCode = 2;
      return;
    }
    portOverride = parsed;
  }
  if (hostOverride !== undefined && hostOverride.trim().length === 0) {
    console.error('IMAGEBACK_HOST/--host 不能为空');
    process.exitCode = 2;
    return;
  }
  let runtime: ReturnType<typeof createRuntime>;
  try {
    runtime = createRuntime({
      dataDir,
      hostOverride,
      portOverride,
      setupCode: cli.setupCode,
    });
  } catch (error) {
    console.error('后端启动失败：', error instanceof Error ? error.message : error);
    process.exitCode = 1;
    return;
  }
  const app = buildApp(runtime);
  let closing = false;
  const shutdown = async (signal: string): Promise<void> => {
    if (closing) return;
    closing = true;
    runtime.diag.info('server.shutdown', { signal });
    try {
      await app.close();
    } catch {
      // continue closing durable resources
    }
    try {
      await runtime.close();
    } catch {
      // process exit still follows
    }
  };
  process.on('SIGINT', () => void shutdown('SIGINT').then(() => process.exit(0)));
  process.on('SIGTERM', () => void shutdown('SIGTERM').then(() => process.exit(0)));
  process.on('SIGBREAK', () => void shutdown('SIGBREAK').then(() => process.exit(0)));
  try {
    const address = await app.listen({ host: runtime.activeServer.host, port: runtime.activeServer.port });
    await runtime.startBackground();
    const setupCode = runtime.auth.getSetupCodeForConsole();
    runtime.diag.info('server.listening', {
      address,
      host: runtime.activeServer.host,
      port: runtime.activeServer.port,
      apiVersion: API_VERSION,
      version: VERSION,
    });
    console.log(`\nImageBack backend ${VERSION} (API v${API_VERSION}) is listening on ${address}`);
    console.log(`Data directory: ${runtime.dataDir}`);
    console.log(`Diagnostics: ${runtime.activeServer.diagnosticsDir}`);
    console.log(`Admin HTML: http://${runtime.activeServer.host === '0.0.0.0' ? '127.0.0.1' : runtime.activeServer.host}:${runtime.activeServer.port}/admin`);
    if (setupCode) {
      console.log('\n=== ADMIN SETUP CODE (one-time; shown only on console) ===');
      console.log(`    ${setupCode}`);
      console.log('    Open /admin in a browser on this server to set the admin password.');
      console.log('==========================================================\n');
    }
    if (!runtime.auth.clientTokenConfigured()) {
      console.log('No client access token yet. After admin login, use “轮换客户端令牌” and enter it in the App.');
    }
    console.log('Press Ctrl+C to stop gracefully. Diagnostics never contain tokens or file bytes.\n');
  } catch (error) {
    runtime.diag.error('server.start_failed', {
      errorName: error instanceof Error ? error.name : 'Error',
      code: (error as NodeJS.ErrnoException).code ?? null,
    });
    console.error('后端监听或启动失败：', error instanceof Error ? error.message : error);
    await shutdown('startup-failure');
    process.exitCode = 1;
  }
}

await main();
