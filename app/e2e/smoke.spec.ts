import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync, mkdirSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  _electron as electron,
  expect,
  test,
  type ElectronApplication,
  type Page,
} from '@playwright/test';
import { dataDir, logDir } from '../src/main/dirs';

// The real app and the real core jar, with its home in a temp folder. It proves what the unit tests
// cannot: the core really spawns, the client gets past its Host and Origin checks, the strict CSP
// lets the built pages run, and killing Java turns the pill red.

interface DaemonFile {
  port: number;
  token: string;
  pid: number;
}

const AWS_KEY = 'AKIATINTEDFAKE234567';

/** Exists at runtime, but Electron's typings leave it out. */
interface WithPreferences {
  getLastWebPreferences(): {
    contextIsolation?: boolean;
    nodeIntegration?: boolean;
    sandbox?: boolean;
  } | null;
}

let home: string;
let running: ElectronApplication | null = null;

function environment(extra: Record<string, string> = {}): Record<string, string> {
  const env: Record<string, string> = {};
  for (const [name, value] of Object.entries(process.env)) {
    if (
      value !== undefined &&
      name !== 'ELECTRON_RUN_AS_NODE' &&
      name !== 'ELECTRON_RENDERER_URL'
    ) {
      env[name] = value;
    }
  }
  return { ...env, TINTED_DEV_HOME: home, ...extra };
}

const data = () => dataDir(home, process.platform, process.env);
const daemonFile = () => join(data(), 'daemon.json');

function readDaemon(): DaemonFile {
  return JSON.parse(readFileSync(daemonFile(), 'utf8')) as DaemonFile;
}

async function launch(): Promise<{ app: ElectronApplication; pill: Page }> {
  const app = await electron.launch({ args: ['.'], env: environment() });
  running = app;
  const pill = await pillWindow(app);
  return { app, pill };
}

/** The first window can be an edge glow, so pick the pill by its page. */
async function pillWindow(app: ElectronApplication): Promise<Page> {
  for (let attempt = 0; attempt < 100; attempt++) {
    const page = app.windows().find((w) => w.url().endsWith('/index.html'));
    if (page) {
      return page;
    }
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  throw new Error('the pill window did not open');
}

async function check(text: string): Promise<number> {
  const { port, token } = readDaemon();
  const response = await fetch(`http://127.0.0.1:${port}/v1/check`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}` },
    body: JSON.stringify({ text, source: 'CLIPBOARD' }),
  });
  return response.status;
}

const status = (pill: Page) => pill.getByRole('status');

test.beforeEach(() => {
  home = mkdtempSync(join(tmpdir(), 'tinted-e2e-'));
});

test.afterEach(async () => {
  await running?.close();
  running = null;
  rmSync(home, { recursive: true, force: true });
});

test('starts the core and shows Protected under the strict CSP', async () => {
  const { pill } = await launch();

  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });
  await expect(pill.locator('.pill')).toHaveAttribute('data-state', 'on');
  const csp = await pill
    .locator('meta[http-equiv="Content-Security-Policy"]')
    .getAttribute('content');
  expect(csp).toContain("connect-src 'none'");
  expect(pill.url().startsWith('tinted://app/')).toBe(true);
});

test('keeps its windows locked down, and its files private', async () => {
  const { app, pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });

  const windows = await app.evaluate(({ BrowserWindow }) =>
    BrowserWindow.getAllWindows().map((w) => {
      const preferences = (w.webContents as unknown as WithPreferences).getLastWebPreferences();
      return {
        alwaysOnTop: w.isAlwaysOnTop(),
        contentProtected: w.isContentProtected(),
        contextIsolation: preferences?.contextIsolation,
        nodeIntegration: preferences?.nodeIntegration,
        sandbox: preferences?.sandbox,
      };
    }),
  );
  expect(windows.length).toBeGreaterThanOrEqual(2);
  for (const window of windows) {
    expect(window).toEqual({
      alwaysOnTop: true,
      contentProtected: true,
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
    });
  }
  const hasMenu = await app.evaluate(({ Menu }) => Menu.getApplicationMenu() !== null);
  expect(hasMenu).toBe(false);

  const hasNode = await pill.evaluate(() => 'require' in window || 'process' in window);
  expect(hasNode).toBe(false);
  expect(statSync(data()).mode & 0o777).toBe(0o700);
  expect(statSync(daemonFile()).mode & 0o777).toBe(0o600);
});

test('keeps its windows open when something tries to close them', async () => {
  const { app, pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });

  const before = await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows().length);
  await app.evaluate(({ BrowserWindow }) => {
    for (const window of BrowserWindow.getAllWindows()) {
      window.close();
    }
  });

  await expect(status(pill)).toContainText('Protected');
  const after = await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows().length);
  expect(after).toBe(before);
});

test('covers every display with an edge window', async () => {
  const { app, pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });

  const { displays, edges } = await app.evaluate(({ BrowserWindow, screen }) => ({
    displays: screen.getAllDisplays().map((d) => d.bounds),
    edges: BrowserWindow.getAllWindows()
      .filter((w) => w.webContents.getURL().endsWith('/edge.html'))
      .map((w) => w.getBounds()),
  }));

  expect(edges).toEqual(expect.arrayContaining(displays));
  expect(edges).toHaveLength(displays.length);
});

test('survives display changes while its pages are still loading', async () => {
  const { app, pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });

  // The second change destroys the windows the first one has only just started to load.
  await app.evaluate(({ screen }) => {
    screen.emit('display-metrics-changed');
    screen.emit('display-metrics-changed');
  });
  await new Promise((resolve) => setTimeout(resolve, 1500));

  await expect(status(pill)).toContainText('Protected');
  const edges = await app.evaluate(
    ({ BrowserWindow }) =>
      BrowserWindow.getAllWindows().filter((w) => w.webContents.getURL().endsWith('/edge.html'))
        .length,
  );
  expect(edges).toBeGreaterThan(0);
});

test('shows the hotkey only when it is really registered', async () => {
  const { app, pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });

  const registered = await app.evaluate(({ globalShortcut }) =>
    globalShortcut.isRegistered('CommandOrControl+Shift+E'),
  );

  if (registered) {
    await expect(pill.locator('.pill .hint')).toBeVisible();
  } else {
    await expect(pill.locator('.pill .hint')).toBeHidden();
  }
});

test('reloads the pill after its renderer crashes', async () => {
  const { app, pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });

  await app.evaluate(({ BrowserWindow }) => {
    BrowserWindow.getAllWindows()
      .find((w) => w.webContents.getURL().endsWith('/index.html'))
      ?.webContents.forcefullyCrashRenderer();
  });

  await expect
    .poll(
      () =>
        app.evaluate(({ BrowserWindow }) => {
          const window = BrowserWindow.getAllWindows().find((w) =>
            w.webContents.getURL().endsWith('/index.html'),
          );
          if (!window || window.webContents.isCrashed() || window.webContents.isLoading()) {
            return '';
          }
          // A script sent into a page that is just dying never answers, so each try gets a limit.
          return Promise.race([
            window.webContents.executeJavaScript(
              "document.querySelector('.pill .label').textContent",
            ) as Promise<string>,
            new Promise<string>((resolve) => setTimeout(() => resolve(''), 500)),
          ]);
        }),
      { timeout: 10_000 },
    )
    .toBe('Protected');
});

test('uses a temp home for the single-instance lock too', async () => {
  const { app, pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });

  const userData = await app.evaluate(({ app: electronApp }) => electronApp.getPath('userData'));

  expect(userData.startsWith(data())).toBe(true);
});

test('turns red within 3 s when Java is killed, then recovers', async () => {
  const { pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });
  const { pid } = readDaemon();

  const killedAt = Date.now();
  process.kill(pid, 'SIGKILL');
  await expect(status(pill)).toContainText('Not protected', { timeout: 3000 });
  expect(Date.now() - killedAt).toBeLessThan(3000);
  await expect(status(pill)).toContainText('core offline');
  await expect(pill.locator('.pill .retry')).toBeVisible();

  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });
  await expect(pill.locator('.pill')).toHaveAttribute('data-state', 'on');
  expect(readDaemon().pid).not.toBe(pid);
});

test('turns red when Java hangs, and restarts it', async () => {
  const { pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });
  const { pid } = readDaemon();

  process.kill(pid, 'SIGSTOP');
  await expect(status(pill)).toContainText('core not responding', { timeout: 4000 });

  await expect(pill.locator('.pill')).toHaveAttribute('data-state', 'on', { timeout: 30_000 });
  expect(readDaemon().pid).not.toBe(pid);
});

test('a chosen pause survives a core crash and an app restart', async () => {
  const first = await launch();
  await expect(status(first.pill)).toContainText('Protected', { timeout: 15_000 });

  await first.pill.locator('.pill').click();
  await expect(first.pill.locator('.panel')).toBeVisible();
  await first.pill.locator('.panel .toggle').click();
  await expect(first.pill.locator('.panel')).toHaveAttribute('data-state', 'off');
  await first.pill.keyboard.press('Escape');
  await expect(first.pill.locator('.pill')).toBeVisible();
  await expect(status(first.pill)).toContainText('Paused');
  expect(
    (JSON.parse(readFileSync(join(data(), 'settings.json'), 'utf8')) as { mode: string }).mode,
  ).toBe('OFF');

  // A crash: the new core starts ON and has to be told.
  const crashed = readDaemon().pid;
  process.kill(crashed, 'SIGKILL');
  await expect(status(first.pill)).toContainText('Not protected', { timeout: 3000 });
  await expect(status(first.pill)).toContainText('Paused', { timeout: 15_000 });
  await expect
    .poll(
      async () => {
        const { port, token } = readDaemon();
        const health = await fetch(`http://127.0.0.1:${port}/v1/health`, {
          headers: { Authorization: `Bearer ${token}` },
        });
        return ((await health.json()) as { mode: string }).mode;
      },
      { timeout: 5000 },
    )
    .toBe('OFF');

  await first.app.close();
  running = null;

  const second = await launch();
  await expect(status(second.pill)).toContainText('Paused', { timeout: 15_000 });
});

test('quitting stops the core and removes daemon.json', async () => {
  const { app, pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });
  const { pid } = readDaemon();

  await app.close();
  running = null;

  expect(isAlive(pid)).toBe(false);
  expect(() => statSync(daemonFile())).toThrow();
});

test('a crashed app leaves no core behind', async () => {
  const { app, pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });
  const { pid } = readDaemon();

  app.process().kill('SIGKILL');
  running = null;

  await expect.poll(() => isAlive(pid), { timeout: 10_000 }).toBe(false);
});

test('shows a finding in the feed with metadata only, and writes no value', async () => {
  const { pill } = await launch();
  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });
  await expect.poll(() => check(`key=${AWS_KEY}`), { timeout: 5000 }).toBe(200);

  await expect(status(pill)).toContainText('1 hidden', { timeout: 5000 });
  await pill.locator('.pill').click();
  const row = pill.locator('.row').first();
  await expect(row).toContainText('AWS access key');
  await expect(row).toContainText('×1');
  await expect(row).toContainText('clipboard');
  await expect(row).toHaveAttribute('data-action', 'redact');
  await expect(pill.locator('.subheader')).toContainText('rules · clipboard');
  await expect(pill.locator('.today')).toContainText('Today: 1 hidden');

  const page = await pill.evaluate(() => document.documentElement.outerHTML);
  expect(page.includes(AWS_KEY)).toBe(false);
  const audit = readFileSync(
    join(logDir(home, process.platform, process.env), 'audit.jsonl'),
    'utf8',
  );
  expect(audit.includes(AWS_KEY)).toBe(false);
});

test('a hotkey that cannot be registered is reported and does not stop the app', async () => {
  mkdirSync(data(), { recursive: true, mode: 0o700 });
  writeFileSync(join(data(), 'settings.json'), JSON.stringify({ hotkey: 'Not+A+Key' }));

  const { pill } = await launch();

  await expect(status(pill)).toContainText('Protected', { timeout: 15_000 });
  await expect(pill.locator('.pill .hint')).toBeHidden();
});

function isAlive(pid: number): boolean {
  try {
    execFileSync('kill', ['-0', String(pid)], { stdio: 'ignore' });
    return true;
  } catch {
    return false;
  }
}
