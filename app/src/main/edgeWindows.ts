import { BrowserWindow, screen } from 'electron';
import { Channel, type EdgeCommand } from '../shared/ipc';
import { ALLOW_CAPTURE, keepWindowAlive, loadPage, WEB_PREFERENCES } from './electronWindow';

/** Longest effect, docs/DESIGN.md §7: the sweep takes 300 + 200 + 600 ms. */
const EFFECT_MS = 1200;

/** One click-through window per display. Hidden whenever no glow rests on it, so it never repaints. */
export class EdgeWindows {
  private windows: BrowserWindow[] = [];
  private last: EdgeCommand | null = null;
  private hideTimer: ReturnType<typeof setTimeout> | null = null;

  constructor() {
    this.rebuild();
    screen.on('display-added', () => this.rebuild());
    screen.on('display-removed', () => this.rebuild());
    screen.on('display-metrics-changed', () => this.rebuild());
  }

  private rebuild(): void {
    for (const window of this.windows) {
      window.destroy();
    }
    this.windows = screen.getAllDisplays().map((display) => this.create(display.bounds));
    if (this.last && this.last.rest > 0) {
      this.play({ ...this.last, effect: 'steady' });
    }
  }

  private create(bounds: Electron.Rectangle): BrowserWindow {
    const window = new BrowserWindow({
      ...bounds,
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
      // macOS otherwise pushes the window below the menu bar, and its bottom edge off the screen.
      enableLargerThanScreen: true,
      webPreferences: WEB_PREFERENCES,
    });
    window.setAlwaysOnTop(true, 'screen-saver');
    window.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
    window.setContentProtection(!ALLOW_CAPTURE);
    window.setIgnoreMouseEvents(true);
    // A command sent before the page has loaded would be lost.
    window.webContents.on('did-finish-load', () => {
      if (this.last && window.isVisible()) {
        window.webContents.send(Channel.edge, this.last);
      }
    });
    keepWindowAlive(window, 'edge.html');
    loadPage(window, 'edge.html');
    return window;
  }

  play(command: EdgeCommand): void {
    this.last = command;
    if (this.hideTimer) {
      clearTimeout(this.hideTimer);
      this.hideTimer = null;
    }
    for (const window of this.windows) {
      if (window.isDestroyed()) {
        continue;
      }
      window.showInactive();
      if (!window.webContents.isLoading() && !window.webContents.isCrashed()) {
        window.webContents.send(Channel.edge, command);
      }
    }
    if (command.rest === 0) {
      this.hideTimer = setTimeout(() => {
        for (const window of this.windows) {
          if (!window.isDestroyed()) {
            window.hide();
          }
        }
      }, EFFECT_MS);
    }
  }
}
