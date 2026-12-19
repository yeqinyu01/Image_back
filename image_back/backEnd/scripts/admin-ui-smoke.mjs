#!/usr/bin/env node
/**
 * Optional real-browser smoke for the single HTML admin page. It expects a
 * freshly started backend (admin not configured yet) and a local Chrome/Edge.
 *
 * Required env:
 *   IMAGEBACK_ADMIN_SETUP_CODE  one-time code printed by the backend console
 *   IMAGEBACK_ADMIN_PASSWORD    new admin password to set (>=10 chars)
 *   IMAGEBACK_SMOKE_ROOT        host directory under which three targets are made
 * Optional:
 *   IMAGEBACK_ADMIN_URL         default http://127.0.0.1:8799/admin
 *   IMAGEBACK_SCREENSHOT_DIR    saves admin UI evidence screenshots there
 *   IMAGEBACK_SAVED_HOST/PORT   save values matching the running process (optional)
 *   CHROME_PATH                 browser executable override
 *
 * The printed ACCESS_TOKEN is intentionally returned to the caller for the
 * following live API/emulator smoke. It is never written into the screenshots.
 */
import { existsSync } from 'node:fs';
import { mkdir, stat } from 'node:fs/promises';
import { join, resolve } from 'node:path';
import { chromium } from 'playwright-core';

const required = (name) => {
  const value = process.env[name];
  if (!value) throw new Error(`Missing required environment variable ${name}`);
  return value;
};

const adminUrl = process.env.IMAGEBACK_ADMIN_URL || 'http://127.0.0.1:8799/admin';
const setupCode = process.env.IMAGEBACK_ADMIN_SETUP_CODE;
const password = required('IMAGEBACK_ADMIN_PASSWORD');
const targetsRoot = resolve(required('IMAGEBACK_SMOKE_ROOT'));
const screenshotDir = process.env.IMAGEBACK_SCREENSHOT_DIR ? resolve(process.env.IMAGEBACK_SCREENSHOT_DIR) : null;
const browserCandidates = [
  process.env.CHROME_PATH,
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  '/usr/bin/google-chrome',
  '/usr/bin/chromium',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
].filter(Boolean);
const executablePath = browserCandidates.find((candidate) => existsSync(candidate));
if (!executablePath) throw new Error('No Chrome/Edge executable found; set CHROME_PATH');

if (screenshotDir) await mkdir(screenshotDir, { recursive: true });
const browser = await chromium.launch({ executablePath, headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, locale: 'zh-CN' });
const page = await context.newPage();
page.setDefaultTimeout(20_000);
const dialogs = [];
page.on('dialog', async (dialog) => {
  dialogs.push(dialog.message());
  await dialog.accept();
});
const pageErrors = [];
page.on('pageerror', (error) => pageErrors.push(error.message));
page.on('console', (message) => {
  if (message.type() === 'error') pageErrors.push(`console: ${message.text()}`);
});
const shot = async (name) => {
  if (!screenshotDir) return;
  await page.screenshot({ path: join(screenshotDir, name), fullPage: true });
};

async function visible(selector) {
  return page.locator(selector).isVisible().catch(() => false);
}

await page.goto(`${adminUrl.replace(/\/admin\/?$/, '')}/admin`, { waitUntil: 'domcontentloaded' });
await page.locator('#loginView').waitFor({ state: 'visible' });
const setupRequired = await visible('#setupFields');
if (setupRequired) {
  if (!setupCode) throw new Error('Admin is unconfigured: set IMAGEBACK_ADMIN_SETUP_CODE');
  await page.locator('#setupCode').fill(setupCode);
  await page.locator('#loginPassword').fill(password);
  await page.locator('#loginPassword2').fill(password);
} else {
  await page.locator('#loginPassword').fill(password);
}
await shot(setupRequired ? 'admin-01-setup.png' : 'admin-01-login.png');
await page.locator('#loginSubmit').click();
await page.locator('#appView').waitFor({ state: 'visible' });
await page.locator('#ovStats .metric').first().waitFor();
await page.waitForTimeout(250);
await shot('admin-02-overview-empty.png');

// Targets: add three real host directories through the single HTML form.
await page.locator('button[data-tab="targets"]').click();
await page.locator('#tab-targets').waitFor({ state: 'visible' });
const targetSpecs = [
  { name: '归档盘 A', folder: 'archive-a' },
  { name: '相册盘 B', folder: 'gallery-b' },
  { name: '离线盘 C', folder: 'cold-c' },
];
for (const spec of targetSpecs) {
  const path = join(targetsRoot, spec.folder);
  await mkdir(path, { recursive: true });
  const existing = page.locator('#targetsList .target-card').filter({ hasText: spec.name });
  if ((await existing.count()) === 0) {
    await page.locator('#targetName').fill(spec.name);
    await page.locator('#targetPath').fill(path);
    await page.locator('#targetEnabled').check();
    await page.locator('#addTargetBtn').click();
    await page.locator('#targetsList .target-card').filter({ hasText: spec.name }).waitFor();
  }
}
await page.locator('#targetError').waitFor({ state: 'hidden' });
await page.waitForTimeout(250);
await shot('admin-03-targets.png');

// Save runtime settings through the UI. For this acceptance the temporary CLI
// listen override is 0.0.0.0:8799, so save the same values to verify the
// "no restart required when saved == active" path on this temp dataset.
await page.locator('button[data-tab="settings"]').click();
await page.locator('#settingsForm').waitFor({ state: 'visible' });
if (process.env.IMAGEBACK_SAVED_HOST || process.env.IMAGEBACK_SAVED_PORT) {
  if (process.env.IMAGEBACK_SAVED_HOST) await page.locator('#setHost').fill(process.env.IMAGEBACK_SAVED_HOST);
  if (process.env.IMAGEBACK_SAVED_PORT) await page.locator('#setPort').fill(process.env.IMAGEBACK_SAVED_PORT);
  await page.locator('#saveSettingsBtn').click();
  await page.waitForTimeout(250);
  if (await visible('#settingsRestart')) throw new Error('saved settings unexpectedly still require a restart');
}
await shot('admin-04-settings.png');

// Token: rotate through the real confirm dialog; capture the one-time plaintext
// in memory for the next smoke stage, never in a screenshot.
await page.locator('button[data-tab="token"]').click();
await page.locator('#tab-token').waitFor({ state: 'visible' });
await page.locator('#rotateTokenBtn').click();
await page.locator('#tokenOnce').waitFor({ state: 'visible' });
const accessToken = (await page.locator('#tokenValue').textContent()).trim();
if (!accessToken || accessToken.length < 32) throw new Error('did not receive a one-time client token');
// Check copy button feedback without saving the token anywhere.
await page.locator('#copyTokenBtn').click();
await page.waitForTimeout(150);
// Leaving the tab intentionally discards the visible secret from the DOM.
await page.locator('button[data-tab="backfill"]').click();
await page.locator('#tab-backfill').waitFor({ state: 'visible' });
await page.waitForTimeout(200);
await shot('admin-05-backfill-empty.png');
const tokenStillVisible = await visible('#tokenOnce');
if (tokenStillVisible) throw new Error('one-time token should be cleared after leaving its tab');

await page.locator('button[data-tab="logs"]').click();
await page.locator('#tab-logs').waitFor({ state: 'visible' });
await page.waitForTimeout(200);
await shot('admin-06-logs-empty.png');

await browser.close();
if (pageErrors.length) {
  console.error('Browser page errors:', pageErrors);
  process.exitCode = 1;
} else {
  console.log(JSON.stringify({
    ok: true,
    setupConfigured: setupRequired,
    targets: targetSpecs.map((t) => t.name),
    accessToken,
    dialogs,
  }));
}
