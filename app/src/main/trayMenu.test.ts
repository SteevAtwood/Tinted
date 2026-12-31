import { describe, expect, it, vi } from 'vitest';
import {
  buildTrayMenu,
  type TrayMenuActions,
  type TrayMenuItem,
  type TrayMenuModel,
} from './trayMenu';

const MODEL: TrayMenuModel = {
  kind: 'on',
  hotkey: 'CommandOrControl+Shift+E',
  hotkeyFailed: false,
  pillHotkey: 'CommandOrControl+\\',
  showPill: true,
  edgeGlow: 'flash',
  autoClean: false,
};

function actions() {
  return {
    toggleMode: vi.fn(),
    setShowPill: vi.fn(),
    setEdgeGlow: vi.fn(),
    setAutoClean: vi.fn(),
    openAuditLog: vi.fn(),
    openPreferences: vi.fn(),
    quit: vi.fn(),
  } satisfies TrayMenuActions;
}

const find = (items: TrayMenuItem[], label: string): TrayMenuItem => {
  const item = items.find((i) => i.label === label);
  if (!item) {
    throw new Error(`no item ${label}`);
  }
  return item;
};

describe('tray menu', () => {
  it('shows the state first and offers to pause', () => {
    const menu = buildTrayMenu(MODEL, actions());

    expect(menu[0]).toMatchObject({ label: '● Protected', enabled: false });
    expect(menu[1]).toMatchObject({ label: 'Pause protection', enabled: true });
    expect(menu[1]?.accelerator).toBe(MODEL.hotkey);
  });

  it('offers to resume while paused', () => {
    expect(buildTrayMenu({ ...MODEL, kind: 'off' }, actions())[1]?.label).toBe('Resume protection');
  });

  it('disables pausing while the core is down', () => {
    const menu = buildTrayMenu({ ...MODEL, kind: 'error' }, actions());

    expect(menu[0]?.label).toBe('● Not protected');
    expect(menu[1]?.enabled).toBe(false);
  });

  it('says so when the hotkey could not be registered', () => {
    const menu = buildTrayMenu({ ...MODEL, hotkeyFailed: true }, actions());

    expect(menu[1]?.accelerator).toBeUndefined();
    expect(menu[2]).toMatchObject({ enabled: false });
    expect(menu[2]?.label).toContain('Hotkey unavailable');
  });

  it('marks the current edge glow and changes it', () => {
    const handlers = actions();
    const submenu = find(buildTrayMenu(MODEL, handlers), 'Edge glow').submenu ?? [];

    expect(find(submenu, 'Flash').checked).toBe(true);
    find(submenu, 'Always').click?.();

    expect(handlers.setEdgeGlow).toHaveBeenCalledWith('persistent');
  });

  it('flips auto-clean', () => {
    const handlers = actions();

    find(buildTrayMenu(MODEL, handlers), 'Auto-clean clipboard').click?.();

    expect(handlers.setAutoClean).toHaveBeenCalledWith(true);
  });

  it('shows the shortcut for the pill only when it is registered', () => {
    const registered = buildTrayMenu(MODEL, actions());
    const failed = buildTrayMenu({ ...MODEL, pillHotkey: '' }, actions());

    expect(find(registered, 'Show pill').accelerator).toBe('CommandOrControl+\\');
    expect(find(failed, 'Show pill').accelerator).toBeUndefined();
  });

  it('flips the pill and quits', () => {
    const handlers = actions();
    const menu = buildTrayMenu(MODEL, handlers);

    find(menu, 'Show pill').click?.();
    find(menu, 'Quit Tinted').click?.();

    expect(handlers.setShowPill).toHaveBeenCalledWith(false);
    expect(handlers.quit).toHaveBeenCalled();
  });
});
