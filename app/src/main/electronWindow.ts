import { join } from 'node:path';
import { app, type BrowserWindow, type WebPreferences } from 'electron';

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

export function loadPage(window: BrowserWindow, page: 'index.html' | 'edge.html'): void {
  const url = devServerUrl ? `${devServerUrl}/${page}` : `${APP_ORIGIN}/${page}`;
  window.loadURL(url).catch(() => app.exit(1));
}

/** Only our own pages get to call into main. */
export function isAppUrl(url: string): boolean {
  return url.startsWith(`${APP_ORIGIN}/`) || (!!devServerUrl && url.startsWith(`${devServerUrl}/`));
}
