# Windows on macOS

Read when creating or changing the pill, panel, toast, edge-glow windows, tray, display handling, focus, click-through, the global shortcut, or screen-capture protection. Visual spec: `docs/DESIGN.md` §4 to §9. This file covers window mechanics; appearance belongs to `docs/DESIGN.md`.

## Pill window

Start from DESIGN.md §9. Points that the sample leaves implicit:

- Create with `show: false` and reveal with `showInactive()` after `ready-to-show`, so the pill never takes focus from the app the user is typing in.
- Call `setAlwaysOnTop(true, 'screen-saver')` after construction; the constructor flag alone uses a lower level.
- `setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true })` keeps it over full-screen apps.
- Collapsed: `focusable: false`. Expanded: `setFocusable(true)` then `focus()`, so buttons and `Esc` work. On collapse return to non-focusable. Collapse on the window's `blur` event while expanded (click outside).
- `backgroundColor: '#00000000'`, `hasShadow: false`; the CSS draws the shadow.

## Window size and vibrancy

DESIGN.md §9 sizes one window to hold the panel (`width: 320`), but the panel is 360 px wide. Raise that mismatch rather than guessing; size from content.

Prefer a tight window: bounds match the visible pill plus shadow margin. On expand, `setBounds` to the panel size first, then animate content in. On collapse, animate content out, then `setBounds` back. Recompute the top-center position after every resize.

Native vibrancy (`vibrancy: 'hud'`, `visualEffectState: 'active'`) blurs the whole window rectangle with at most the system corner radius, which may not match the 18 px pill radius. Build both options (vibrancy on a tight window, and no vibrancy with the more opaque `--tint-glass-bg`), look at them over light and dark wallpapers, and report which one shipped and why. CSS `backdrop-filter` does not blur the desktop behind a transparent window.

## Click-through

```ts
pill.setIgnoreMouseEvents(true, { forward: true });

ipcMain.on('tinted:pointer', (event, inside: unknown) => {
  assertFromPill(event);
  if (typeof inside !== 'boolean') return;
  pill.setIgnoreMouseEvents(!inside, { forward: true });
});
```

`forward: true` (macOS and Windows) keeps delivering mouse-move events so the renderer can detect `pointerenter` on the pill shape. Send IPC only on transitions, not on every move. While the panel is expanded, keep mouse events enabled over the panel.

## Position and displays

```ts
const display = screen.getDisplayNearestPoint(screen.getCursorScreenPoint());
const { x, y, width } = display.workArea;
pill.setBounds({ x: Math.round(x + (width - w) / 2), y: y + 12, width: w, height: h });
```

- `screen` is usable only after `app` is ready.
- Hotkey press moves the pill to the display under the cursor (DESIGN.md §9).
- Remember the dragged position per display in the settings file, keyed by `display.id`. Ids can change after reconnects; fall back to top-center.
- On `display-added`, `display-removed`, and `display-metrics-changed`, recompute pill bounds and recreate edge-glow windows.

## Edge-glow windows

One window per display, bounds `display.bounds`, created with `frame: false`, `transparent: true`, `focusable: false`, `hasShadow: false`, `skipTaskbar: true`, then `setAlwaysOnTop(true, 'screen-saver')`, `setIgnoreMouseEvents(true)` (no forward), `setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true })`, `setContentProtection(true)`.

They must not repaint while idle: no infinite CSS animations, transitions only on state changes. Hide them when the glow has faded to 0 in `flash` mode or when `edgeGlow` is `off`, and show them again for the next transition. ERROR keeps a persistent red glow in every mode except `off`.

## Dock, tray, single instance

- `app.dock?.hide()` at startup, plus `LSUIElement: true` in `mac.extendInfo` (electron-builder) so the packaged app never flashes a Dock icon.
- Keep the `Tray` in a module-level variable so it is not garbage collected. OFF uses a template image (file name ending in `Template`, or `nativeImage.setTemplateImage(true)`) so macOS tints it; ON and ERROR use colored, non-template images. Ship `@1x` and `@2x`.
- Rebuild the tray menu from the state snapshot with `Menu.buildFromTemplate` on every state change.
- `app.requestSingleInstanceLock()`; a second instance quits immediately. Two instances would spawn two cores and fight over the clipboard.

## Global shortcut

- Register after `ready`. `globalShortcut.register` returns `false` when it could not register, for example when another app already holds the same global hotkey; the docs also warn that some conflicts fail silently, so verify on the target macOS. Surface a failure in the tray menu and settings.
- A successful registration is its own problem: a global shortcut wins over every app's menu shortcut. With the default `CommandOrControl+Shift+E`, VS Code's Explorer shortcut (and the same combination in other apps) stops working while Tinted runs. The plan marks the final choice TBD; keep it configurable and leave the choice to the user.
- `globalShortcut.unregisterAll()` on `will-quit`.

## Screen-capture protection

`setContentProtection(true)` asks macOS to exclude the window from capture. Whether a given capture path honors it depends on the macOS version and the capture API, and newer capture frameworks may not. Phase 4 requires manual verification: test the built-in screenshot tool (`Cmd+Shift+5`), QuickTime recording, and one screen-sharing app; record macOS version, chip, and result in the docs. Read `TINTED_DEV_ALLOW_CAPTURE=1` only when `!app.isPackaged`.

## Reduced motion and appearance

The renderer uses `@media (prefers-reduced-motion: reduce)` and `prefers-color-scheme`. If main animates bounds, read `systemPreferences.getAnimationSettings().prefersReducedMotion` and skip the animation when it is true.

## Panel window type

macOS `type: 'panel'` creates a non-activating panel that floats over full-screen apps. Check its availability and behaviour in the pinned Electron version before relying on it; the options above work without it.
