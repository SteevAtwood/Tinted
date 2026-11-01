import { join } from 'node:path';
import { app, BrowserWindow, screen, session } from 'electron';
import { pillBounds } from './pillBounds';

// Screenshots of the pill (README GIF, design checks) need capture allowed. Dev builds only.
const allowCapture = !app.isPackaged && process.env['TINTED_DEV_ALLOW_CAPTURE'] === '1';

let pillWindow: BrowserWindow | null = null;

function denyNavigationAndPopups(): void {
  app.on('web-contents-created', (_event, contents) => {
    contents.on('will-navigate', (event) => event.preventDefault());
    contents.on('will-attach-webview', (event) => event.preventDefault());
    contents.setWindowOpenHandler(() => ({ action: 'deny' }));
  });
}

function denyAllPermissions(): void {
  session.defaultSession.setPermissionRequestHandler((_contents, _permission, callback) =>
    callback(false),
  );
  session.defaultSession.setPermissionCheckHandler(() => false);
}

function createPillWindow(): BrowserWindow {
  const display = screen.getDisplayNearestPoint(screen.getCursorScreenPoint());
  const pill = new BrowserWindow({
    ...pillBounds(display.workArea),
    show: false,
    frame: false,
    transparent: true,
    backgroundColor: '#00000000',
    hasShadow: false,
    resizable: false,
    movable: false,
    minimizable: false,
    maximizable: false,
    fullscreenable: false,
    focusable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    webPreferences: {
      preload: join(__dirname, '../preload/index.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
      allowRunningInsecureContent: false,
      experimentalFeatures: false,
      spellcheck: false,
    },
  });

  pill.setAlwaysOnTop(true, 'screen-saver');
  pill.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
  pill.setContentProtection(!allowCapture);
  // The Phase 0 pill only displays. Clicks pass through to the app underneath.
  pill.setIgnoreMouseEvents(true, { forward: true });
  pill.once('ready-to-show', () => pill.showInactive());

  const devServerUrl = process.env['ELECTRON_RENDERER_URL'];
  const loaded =
    !app.isPackaged && devServerUrl
      ? pill.loadURL(devServerUrl)
      : pill.loadFile(join(__dirname, '../renderer/index.html'));
  loaded.catch(() => app.exit(1));

  return pill;
}

if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  denyNavigationAndPopups();

  app
    .whenReady()
    .then(() => {
      // The Dock icon stays until the tray arrives in Phase 4; it is the way to quit outside a terminal.
      denyAllPermissions();
      pillWindow = createPillWindow();
      pillWindow.on('closed', () => {
        pillWindow = null;
      });
    })
    .catch(() => app.exit(1));

  app.on('window-all-closed', () => app.quit());
}
