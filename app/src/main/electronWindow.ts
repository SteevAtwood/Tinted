import { join } from 'node:path';
import { app, type BrowserWindow, type WebPreferences } from 'electron';
import { errorName, logEvent } from './log';

/** Set on every window, so nobody has to trust a default. */
export const WEB_PREFERENCES: WebPreferences = {
  preload: join(__dirname, '../preload/index.js'),
  contextIsolation: true,
  nodeIntegration: false,
  sandbox: true,
  webSecurity: true,
  allowRunningInsecureContent: false,
  experimentalFeatures: false,
  spellcheck: false,
};

export const APP_ORIGIN = 'tinted://app';

const devServerUrl = app.isPackaged ? undefined : process.env['ELECTRON_RENDERER_URL'];

/** Screenshots of the pill (README GIF, design checks) need capture allowed. Dev builds only. */
export const ALLOW_CAPTURE = !app.isPackaged && process.env['TINTED_DEV_ALLOW_CAPTURE'] === '1';

/**
 * A failed load must not end the app: a display change destroys edge windows mid-load, which rejects
 * this promise, and an app that quits over that leaves the user with no protection at all.
 */
export function loadPage(window: BrowserWindow, page: 'index.html' | 'edge.html'): void {
  const url = devServerUrl ? `${devServerUrl}/${page}` : `${APP_ORIGIN}/${page}`;
  window.loadURL(url).catch((error: unknown) => {
    logEvent('page_load_failed', { page, error: errorName(error) });
    setTimeout(() => {
      if (!window.isDestroyed() && !window.webContents.isLoading()) {
        loadPage(window, page);
      }
    }, PAGE_RETRY_MS);
  });
}

const CRASH_RELOAD_MS = 1000;
const PAGE_RETRY_MS = 1000;

let quitting = false;

/** Lets the windows close. Call right before app.quit(). */
export function allowWindowsToClose(): void {
  quitting = true;
}

/**
 * Keeps a window showing state for the life of the app. Without this, Cmd+W or a script could close
 * the pill, and a crashed renderer would leave a blank one, with the state left only in the tray.
 */
export function keepWindowAlive(window: BrowserWindow, page: 'index.html' | 'edge.html'): void {
  window.on('close', (event) => {
    if (!quitting) {
      event.preventDefault();
    }
  });
  window.webContents.on('render-process-gone', (_event, details) => {
    logEvent('renderer_gone', { reason: details.reason, page });
    setTimeout(() => {
      if (!window.isDestroyed()) {
        loadPage(window, page);
      }
    }, CRASH_RELOAD_MS);
  });
}

/** Only our own pages get to call into main. */
export function isAppUrl(url: string): boolean {
  return url.startsWith(`${APP_ORIGIN}/`) || (!!devServerUrl && url.startsWith(`${devServerUrl}/`));
}
