import { BrowserWindow, screen } from 'electron';
import { Channel, type Snapshot } from '../shared/ipc';
import { ALLOW_CAPTURE, keepWindowAlive, loadPage, WEB_PREFERENCES } from './electronWindow';
import { clampOffset, PANEL_WINDOW_SIZE, PILL_WINDOW_SIZE, pillBounds } from './pillBounds';

export interface PillWindowOptions {
  offsetFor(displayId: string): number;
  saveOffset(displayId: string, offset: number): void;
  onClickedAway(): void;
}

/** The pill and panel: one transparent window that passes clicks through outside its shape. */
export class PillWindow {
  readonly window: BrowserWindow;
  private expanded = false;
  private visible = false;
  private snapshot: Snapshot | null = null;
  private displayId: string;
  private offset: number;

  constructor(private readonly options: PillWindowOptions) {
    const display = screen.getDisplayNearestPoint(screen.getCursorScreenPoint());
    this.displayId = String(display.id);
    this.offset = options.offsetFor(this.displayId);
    this.window = new BrowserWindow({
      ...pillBounds(display.workArea, PILL_WINDOW_SIZE, this.offset),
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
      // Tinted is rarely the active app, and without this the first click only activates the window.
      acceptFirstMouse: true,
      // A non-activating panel takes the keyboard for its buttons and Esc without pulling the user's
      // app out of the foreground.
      ...(process.platform === 'darwin' ? { type: 'panel' } : {}),
      webPreferences: WEB_PREFERENCES,
    });
    this.window.setAlwaysOnTop(true, 'screen-saver');
    this.window.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
    this.window.setContentProtection(!ALLOW_CAPTURE);
    this.window.setIgnoreMouseEvents(true, { forward: true });
    this.window.on('blur', () => {
      if (this.expanded) {
        this.options.onClickedAway();
      }
    });
    // The page still counts as loading during this event, and it is listening by now.
    this.window.webContents.on('did-finish-load', () => {
      if (this.snapshot) {
        this.window.webContents.send(Channel.snapshot, this.snapshot);
      }
    });
    keepWindowAlive(this.window, 'index.html');
    loadPage(this.window, 'index.html');
  }

  render(snapshot: Snapshot, show: boolean): void {
    if (this.window.isDestroyed()) {
      return;
    }
    this.snapshot = snapshot;
    this.applyExpanded(snapshot.expanded);
    this.send();
    if (show && !this.visible) {
      this.visible = true;
      this.window.showInactive();
    } else if (!show && this.visible) {
      this.visible = false;
      this.window.hide();
    }
  }

  private send(): void {
    if (
      this.snapshot &&
      !this.window.isDestroyed() &&
      !this.window.webContents.isLoading() &&
      !this.window.webContents.isCrashed()
    ) {
      this.window.webContents.send(Channel.snapshot, this.snapshot);
    }
  }

  private size() {
    return this.expanded ? PANEL_WINDOW_SIZE : PILL_WINDOW_SIZE;
  }

  private applyExpanded(expanded: boolean): void {
    if (expanded === this.expanded) {
      return;
    }
    this.expanded = expanded;
    if (expanded) {
      this.window.setFocusable(true);
      this.refit();
      this.window.focus();
    } else {
      this.refit();
      this.window.setFocusable(false);
      // The panel is gone from under the pointer, so no leave event will arrive for it.
      this.window.setIgnoreMouseEvents(true, { forward: true });
    }
  }

  setPointerInside(inside: boolean): void {
    this.window.setIgnoreMouseEvents(!inside, { forward: true });
  }

  private workArea() {
    const display = screen.getAllDisplays().find((d) => String(d.id) === this.displayId);
    if (display) {
      return display.workArea;
    }
    // The pill's display was unplugged. It moves to the primary one for good, with the position
    // saved for that display, or a later drag would be stored under the display that is gone.
    const primary = screen.getPrimaryDisplay();
    this.displayId = String(primary.id);
    this.offset = this.options.offsetFor(this.displayId);
    return primary.workArea;
  }

  refit(): void {
    this.window.setBounds(pillBounds(this.workArea(), this.size(), this.offset));
  }

  /** The hotkey brings the pill to the display the user is working on. */
  moveToCursorDisplay(): void {
    const display = screen.getDisplayNearestPoint(screen.getCursorScreenPoint());
    if (String(display.id) !== this.displayId) {
      this.displayId = String(display.id);
      this.offset = this.options.offsetFor(this.displayId);
      this.refit();
    }
  }

  dragBy(deltaX: number): void {
    this.offset = clampOffset(this.workArea(), this.size(), this.offset + deltaX);
    this.refit();
  }

  dragEnd(): void {
    this.options.saveOffset(this.displayId, this.offset);
  }
}
