import { join } from 'node:path';
import { app, Menu, nativeImage, Tray, type NativeImage } from 'electron';
import { t } from '../shared/i18n';
import type { ProtectionView } from '../shared/ipc';
import { buildTrayMenu, type TrayMenuActions, type TrayMenuModel } from './trayMenu';

const ICON_FILES: Record<ProtectionView['kind'], string> = {
  on: 'trayOn.png',
  off: 'trayOffTemplate.png',
  error: 'trayError.png',
};

const LABEL_KEYS = { on: 'state.on', off: 'state.off', error: 'state.error' } as const;

export class TrayController {
  // A field and not a local: a Tray that gets garbage collected disappears from the menu bar.
  private readonly tray: Tray;
  private readonly icons: Record<ProtectionView['kind'], NativeImage>;
  private kind: ProtectionView['kind'] | null = null;

  constructor(private readonly actions: TrayMenuActions) {
    const icon = (file: string) =>
      nativeImage.createFromPath(join(app.getAppPath(), 'assets', 'icons', file));
    this.icons = {
      on: icon(ICON_FILES.on),
      off: icon(ICON_FILES.off),
      error: icon(ICON_FILES.error),
    };
    this.tray = new Tray(this.icons.error);
  }

  render(model: TrayMenuModel): void {
    if (model.kind !== this.kind) {
      this.kind = model.kind;
      this.tray.setImage(this.icons[model.kind]);
      this.tray.setToolTip(`Tinted: ${t(LABEL_KEYS[model.kind])}`);
    }
    this.tray.setContextMenu(Menu.buildFromTemplate(buildTrayMenu(model, this.actions)));
  }
}
