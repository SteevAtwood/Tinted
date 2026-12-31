import { mkdirSync, existsSync } from 'node:fs';
import { join, normalize, sep } from 'node:path';
import { pathToFileURL } from 'node:url';
import {
  app,
  globalShortcut,
  ipcMain,
  Menu,
  net,
  protocol,
  screen,
  session,
  shell,
  type IpcMainEvent,
} from 'electron';
import { Channel } from '../shared/ipc';
import { AppController } from './appController';
import { electronClipboard, memoryClipboard } from './clipboardPort';
import { ClipboardSensor } from './clipboardSensor';
import { createCoreClient } from './coreClient';
import { CoreProcess } from './coreProcess';
import { spawnCore } from './coreSpawn';
import { readDaemonFile } from './daemonFile';
import { dataDir, logDir } from './dirs';
import { EdgeWindows } from './edgeWindows';
import { allowWindowsToClose, isAppUrl } from './electronWindow';
import { hotkeyLabel } from './hotkey';
import { logEvent } from './log';
import { PillWindow } from './pillWindow';
import { toSnapshot } from './protectionState';
import { loadSettings, readSettings, saveSettings } from './settings';
import { TrayController } from './trayController';

// Tests point the whole app and its core at a temp home. Never honored in a packaged build.
const homeOverride = app.isPackaged ? null : (process.env['TINTED_DEV_HOME'] ?? null);
const home = homeOverride ?? app.getPath('home');
const dataDirectory = dataDir(home, process.platform, process.env);
const logDirectory = logDir(home, process.platform, process.env);
const settingsFile = join(dataDirectory, 'settings.json');

protocol.registerSchemesAsPrivileged([
  { scheme: 'tinted', privileges: { standard: true, secure: true, corsEnabled: true } },
]);

function serveBundledFiles(): void {
  const root = join(__dirname, '..', 'renderer');
  protocol.handle('tinted', (request) => {
    const target = normalize(join(root, new URL(request.url).pathname));
    if (!target.startsWith(root + sep)) {
      return new Response(null, { status: 404 });
    }
    return net.fetch(pathToFileURL(target).toString());
  });
}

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

function start(): void {
  denyAllPermissions();
  serveBundledFiles();
  app.dock?.hide();
  // The default menu would bring Cmd+W, reload, and devtools shortcuts along.
  Menu.setApplicationMenu(null);

  const settings = loadSettings(settingsFile);
  const hotkeyRegistered = registerHotkey(settings.hotkey, () => {
    pill.moveToCursorDisplay();
    controller.toggleMode();
  });
  // The same key as the first one cannot be registered twice, and the first one matters more.
  const pillHotkey =
    settings.pillHotkey !== settings.hotkey &&
    registerHotkey(settings.pillHotkey, () => {
      const show = !controller.currentSettings.showPill;
      if (show) {
        pill.moveToCursorDisplay();
      }
      controller.setShowPill(show);
    })
      ? settings.pillHotkey
      : '';

  const edges = new EdgeWindows();
  const tray = new TrayController({
    toggleMode: () => controller.toggleMode(),
    setShowPill: (show) => controller.setShowPill(show),
    setEdgeGlow: (glow) => controller.setEdgeGlow(glow),
    setAutoClean: (autoClean) => controller.setAutoClean(autoClean),
    openAuditLog,
    openPreferences,
    quit: () => app.quit(),
  });
  const controller: AppController = new AppController({
    settings,
    readSettings: () => readSettings(settingsFile),
    saveSettings: (next) => saveSettings(settingsFile, next),
    hotkeyHint: hotkeyRegistered ? hotkeyLabel(settings.hotkey, process.platform) : '',
    render: (state, snapshot) => {
      const current = controller.currentSettings;
      pill.render(snapshot, state.settled && current.showPill);
      tray.render({
        kind: snapshot.protection.kind,
        // What is registered, not what the file says now. A new hotkey applies after a restart.
        hotkey: settings.hotkey,
        hotkeyFailed: !hotkeyRegistered,
        pillHotkey,
        showPill: current.showPill,
        edgeGlow: current.edgeGlow,
        autoClean: current.autoClean,
      });
    },
    playEdge: (command) => edges.play(command),
    now: () => Date.now(),
  });
  const pill = new PillWindow({
    offsetFor: (displayId) => controller.currentSettings.pillOffsets[displayId] ?? 0,
    saveOffset: (displayId, offset) => controller.setPillOffset(displayId, offset),
    onClickedAway: () => controller.setExpanded(false),
  });
  tray.render({
    kind: toSnapshot(controller.current, '').protection.kind,
    hotkey: settings.hotkey,
    hotkeyFailed: !hotkeyRegistered,
    pillHotkey,
    showPill: settings.showPill,
    edgeGlow: settings.edgeGlow,
    autoClean: settings.autoClean,
  });

  const fakeClipboard = !app.isPackaged && process.env['TINTED_DEV_FAKE_CLIPBOARD'] === '1';
  const sensor = new ClipboardSensor({
    clipboard: fakeClipboard ? memoryClipboard() : electronClipboard,
    client: () => controller.coreClient,
    isActive: () => controller.sensorActive,
    maxInputBytes: () => controller.current.maxInputBytes,
    autoClean: () => controller.currentSettings.autoClean,
    events: controller.sensorEvents,
  });

  const core = new CoreProcess(
    {
      spawn: () => spawnCore(homeOverride),
      readDaemonFile: (pid) => readDaemonFile(dataDirectory, pid),
      createClient: createCoreClient,
    },
    {
      onUp: (client) => controller.onCoreUp(client),
      onHealthy: (client, health) => controller.onCoreHealthy(client, health),
      onLost: (reason) => controller.onCoreLost(reason),
    },
  );

  // Only the pill's own page may call in, and every argument is checked. Nothing here takes text.
  const trusted = (event: IpcMainEvent) =>
    event.sender === pill.window.webContents && isAppUrl(event.senderFrame?.url ?? '');
  ipcMain.on(Channel.toggleMode, (event) => {
    if (trusted(event)) {
      controller.toggleMode();
    }
  });
  ipcMain.on(Channel.retry, (event) => {
    if (trusted(event)) {
      core.retryNow();
    }
  });
  ipcMain.on(Channel.setExpanded, (event, expanded: unknown) => {
    if (trusted(event) && typeof expanded === 'boolean') {
      controller.setExpanded(expanded);
    }
  });
  ipcMain.on(Channel.pointer, (event, inside: unknown) => {
    if (trusted(event) && typeof inside === 'boolean') {
      pill.setPointerInside(inside);
    }
  });
  ipcMain.on(Channel.openAuditLog, (event) => {
    if (trusted(event)) {
      openAuditLog();
    }
  });
  ipcMain.on(Channel.drag, (event, deltaX: unknown) => {
    if (trusted(event) && typeof deltaX === 'number' && Number.isFinite(deltaX)) {
      pill.dragBy(deltaX);
    }
  });
  ipcMain.on(Channel.clean, (event) => {
    if (trusted(event)) {
      void sensor.clean();
    }
  });
  ipcMain.on(Channel.keep, (event) => {
    if (trusted(event)) {
      sensor.keep();
    }
  });
  ipcMain.on(Channel.undo, (event) => {
    if (trusted(event)) {
      void sensor.restore();
    }
  });
  const ROW_ID = /^row-\d{1,9}$/;
  ipcMain.on(Channel.allow, (event, rowId: unknown) => {
    if (trusted(event) && typeof rowId === 'string' && ROW_ID.test(rowId)) {
      const fingerprint = controller.fingerprintOf(rowId);
      if (fingerprint !== null) {
        void sensor.allow(fingerprint);
      }
    }
  });
  ipcMain.on(Channel.dragEnd, (event) => {
    if (trusted(event)) {
      pill.dragEnd();
    }
  });

  screen.on('display-removed', () => pill.refit());
  screen.on('display-added', () => pill.refit());
  screen.on('display-metrics-changed', () => pill.refit());

  let quitting = false;
  app.on('before-quit', (event) => {
    if (quitting) {
      return;
    }
    event.preventDefault();
    quitting = true;
    sensor.stop();
    controller.dispose();
    void core.shutdown().finally(() => {
      allowWindowsToClose();
      app.quit();
    });
  });

  core.start();
  sensor.start();
}

function registerHotkey(accelerator: string, onPress: () => void): boolean {
  try {
    const registered = globalShortcut.register(accelerator, onPress);
    if (!registered) {
      logEvent('hotkey_unavailable');
    }
    return registered;
  } catch {
    // An accelerator Electron cannot parse, typed into settings.json by hand.
    logEvent('hotkey_invalid');
    return false;
  }
}

function openAuditLog(): void {
  mkdirSync(logDirectory, { recursive: true, mode: 0o700 });
  void shell.openPath(logDirectory);
}

function openPreferences(): void {
  if (!existsSync(settingsFile)) {
    saveSettings(settingsFile, loadSettings(settingsFile));
  }
  void shell.openPath(settingsFile);
}

// Electron's default userData differs from the data directory by case alone, which is the same
// folder on a default macOS volume, and its files do not belong beside the salt. This comes first
// because the single-instance lock lives in userData, so a test's temp home gets its own lock.
mkdirSync(dataDirectory, { recursive: true, mode: 0o700 });
app.setPath('userData', join(dataDirectory, 'electron'));

if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  denyNavigationAndPopups();
  app.on('window-all-closed', () => undefined);
  app.on('will-quit', () => globalShortcut.unregisterAll());
  app
    .whenReady()
    .then(start)
    .catch(() => app.exit(1));
}
