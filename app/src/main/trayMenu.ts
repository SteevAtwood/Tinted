import { t } from '../shared/i18n';
import type { ProtectionView } from '../shared/ipc';
import type { EdgeGlow } from './settings';

export interface TrayMenuModel {
  kind: ProtectionView['kind'];
  hotkey: string;
  hotkeyFailed: boolean;
  /** Empty when the shortcut for the pill could not be registered. */
  pillHotkey: string;
  showPill: boolean;
  edgeGlow: EdgeGlow;
  autoClean: boolean;
}

export interface TrayMenuActions {
  toggleMode(): void;
  setShowPill(show: boolean): void;
  setEdgeGlow(glow: EdgeGlow): void;
  setAutoClean(autoClean: boolean): void;
  openAuditLog(): void;
  openPreferences(): void;
  quit(): void;
}

export interface TrayMenuItem {
  label?: string;
  type?: 'separator' | 'checkbox' | 'radio';
  enabled?: boolean;
  checked?: boolean;
  accelerator?: string;
  click?: () => void;
  submenu?: TrayMenuItem[];
}

const STATE_KEY = { on: 'state.on', off: 'state.off', error: 'state.error' } as const;

/** docs/DESIGN.md §8. Pausing is not offered while the core is down, because it could not work. */
export function buildTrayMenu(model: TrayMenuModel, actions: TrayMenuActions): TrayMenuItem[] {
  const glow = (label: string, value: EdgeGlow): TrayMenuItem => ({
    label,
    type: 'radio',
    checked: model.edgeGlow === value,
    click: () => actions.setEdgeGlow(value),
  });
  return [
    { label: `● ${t(STATE_KEY[model.kind])}`, enabled: false },
    {
      label: t(model.kind === 'off' ? 'tray.resume' : 'tray.pause'),
      enabled: model.kind !== 'error',
      ...(model.hotkeyFailed ? {} : { accelerator: model.hotkey }),
      click: () => actions.toggleMode(),
    },
    ...(model.hotkeyFailed ? [{ label: t('tray.hotkeyFailed'), enabled: false }] : []),
    { type: 'separator' },
    {
      label: t('tray.showPill'),
      type: 'checkbox',
      checked: model.showPill,
      ...(model.pillHotkey ? { accelerator: model.pillHotkey } : {}),
      click: () => actions.setShowPill(!model.showPill),
    },
    {
      label: t('tray.edgeGlow'),
      submenu: [
        glow(t('tray.edgeFlash'), 'flash'),
        glow(t('tray.edgeAlways'), 'persistent'),
        glow(t('tray.edgeOff'), 'off'),
      ],
    },
    {
      label: t('tray.autoClean'),
      type: 'checkbox',
      checked: model.autoClean,
      click: () => actions.setAutoClean(!model.autoClean),
    },
    { type: 'separator' },
    { label: t('tray.openAudit'), click: () => actions.openAuditLog() },
    { label: t('tray.preferences'), click: () => actions.openPreferences() },
    { type: 'separator' },
    { label: t('tray.quit'), click: () => actions.quit() },
  ];
}
