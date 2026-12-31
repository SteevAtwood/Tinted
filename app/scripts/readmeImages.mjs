// Makes the README pictures in docs/images: npm run readme-images
// Tinted keeps its windows out of screen capture, so a screenshot cannot show them. This starts the
// built app with a temporary home and the in-memory clipboard, copies fake keys from fixtures/, and
// has each window draw itself over the DevTools protocol. readmeCompose.mjs then sets those
// pictures on a drawn desktop. It needs the daemon jar and Java 21, like npm run e2e.
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { _electron as electron } from '@playwright/test';
import electronBinary from 'electron';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..');
const fixtures = join(appDir, '..', 'fixtures', 'true-positives');
const output = join(appDir, '..', 'docs', 'images');

const home = mkdtempSync(join(tmpdir(), 'tinted-readme-'));
const captures = join(home, 'captures');
// Where dirs.ts puts the data folder on macOS, the only platform the app has.
const data = join(home, 'Library', 'Application Support', 'Tinted');
mkdirSync(captures);
mkdirSync(data, { recursive: true, mode: 0o700 });
// By default the edge glow only flashes. "Always" keeps it on long enough to draw.
writeFileSync(join(data, 'settings.json'), JSON.stringify({ edgeGlow: 'persistent' }));

const env = { ...process.env, TINTED_DEV_HOME: home, TINTED_DEV_FAKE_CLIPBOARD: '1' };
// VS Code sets the first, and with it Electron starts as plain Node.
delete env.ELECTRON_RUN_AS_NODE;
delete env.ELECTRON_RENDERER_URL;

const startedAt = Date.now();
const fixture = (name) => readFileSync(join(fixtures, name), 'utf8');
const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function windowWith(app, page) {
  for (let attempt = 0; attempt < 100; attempt++) {
    const found = app.windows().find((w) => w.url().endsWith(`/${page}`));
    if (found) {
      return found;
    }
    await pause(100);
  }
  throw new Error(`the ${page} window did not open`);
}

/** Waits out the transitions, then has the window draw itself on a transparent background. */
async function capture(page, name) {
  await pause(900);
  await page.screenshot({ path: join(captures, `${name}.png`), omitBackground: true });
  console.log(`${name} at ${((Date.now() - startedAt) / 1000).toFixed(1)} s`);
}

async function run() {
  const app = await electron.launch({ args: ['.'], cwd: appDir, env });
  try {
    const pill = await windowWith(app, 'index.html');
    const edge = await windowWith(app, 'edge.html');
    pill.setDefaultTimeout(15_000);
    // The pictures sit on a dark desktop, whatever this machine's appearance is.
    await pill.emulateMedia({ colorScheme: 'dark' });
    await edge.emulateMedia({ colorScheme: 'dark' });
    const copy = (text) =>
      app.evaluate((_electron, value) => {
        globalThis.__tintedClipboard.text = value;
      }, text);
    const toastAction = (name) => pill.locator('.toast-action', { hasText: name });

    await pill.getByRole('status').filter({ hasText: 'Protected' }).waitFor();
    await capture(pill, 'pill-protected');
    await capture(edge, 'edge-on');

    await copy(fixture('aws-access-key-id-env-file.env'));
    await toastAction('Clean').waitFor();
    await capture(pill, 'toast-found');
    await toastAction('Clean').click();
    await toastAction('Undo').waitFor();
    await capture(pill, 'toast-hidden');
    // What a paste would now give: the drawn chat shows this text and nothing made up.
    const pasted = await app.evaluate(() => globalThis.__tintedClipboard.text);
    if (!pasted.includes('[[TINT:')) {
      throw new Error('Clean left no placeholder in the clipboard');
    }
    writeFileSync(join(captures, 'pasted.txt'), pasted);

    await copy(fixture('github-pat-env-file.env'));
    await toastAction('Clean').click();
    await toastAction('Undo').waitFor();

    // The third one is kept, so the panel shows a row that was left as it was.
    await copy(fixture('generic-password-literal-config.ts'));
    await toastAction('Clean').waitFor();
    await pill.locator('.toast-text').click();
    await pill.locator('.panel').waitFor();
    await pill.locator('.row').first().getByRole('button', { name: 'Keep' }).click();
    await capture(pill, 'panel');

    await pill.locator('.panel .toggle').click();
    await pill.keyboard.press('Escape');
    await pill.locator('.panel').waitFor({ state: 'hidden' });
    await capture(pill, 'pill-paused');

    // Red needs protection on and the core gone. The app brings the core back within seconds,
    // so the picture is taken as soon as the pill turns.
    await pill.locator('.pill').click();
    await pill.locator('.panel .toggle').click();
    await pill.keyboard.press('Escape');
    await pill.locator('.panel').waitFor({ state: 'hidden' });
    await pill.getByRole('status').filter({ hasText: 'Protected' }).waitFor();
    const daemon = JSON.parse(readFileSync(join(data, 'daemon.json'), 'utf8'));
    process.kill(daemon.pid, 'SIGKILL');
    await pill.locator('.pill[data-state="error"]').waitFor();
    await capture(pill, 'pill-error');
  } finally {
    await app.close();
  }

  const composed = spawnSync(
    electronBinary,
    [join(appDir, 'scripts', 'readmeCompose.mjs'), captures, output],
    { env, stdio: 'inherit' },
  );
  if (composed.status !== 0) {
    throw new Error('the pictures were captured but could not be composed');
  }
}

try {
  await run();
} finally {
  rmSync(home, { recursive: true, force: true });
}
