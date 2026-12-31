# Electron security for Tinted

Read when creating a window, changing `webPreferences`, CSP, the preload API, IPC handlers, how the renderer is loaded, permissions, build fuses, or the Electron version.

Tinted's renderer loads only bundled code, but design as if it were compromised: a hostile renderer must not be able to read the clipboard, reach the core, run Node, or make the main process write arbitrary text. Source: the official checklist at electronjs.org/docs/latest/tutorial/security, applied below.

## Window baseline

Set every flag explicitly, even where the pinned version already defaults to it, so a reviewer can see it and a default change cannot weaken it.

```ts
const webPreferences: Electron.WebPreferences = {
  preload: path.join(__dirname, '../preload/index.js'),
  contextIsolation: true,
  nodeIntegration: false,
  sandbox: true,
  webSecurity: true,
  allowRunningInsecureContent: false,
  experimentalFeatures: false,
  spellcheck: false,
};
```

No `<webview>`, no `enableBlinkFeatures`, no remote URLs. With `sandbox: true` the preload can only require a small allowlist (the renderer-side `electron` modules plus a few Node built-ins; check the pinned version's sandbox docs), so Vite bundles the preload into one file.

## Loading the renderer

- Packaged builds load bundled files. Prefer a custom protocol over `file://` (checklist item "avoid file://"):

```ts
protocol.registerSchemesAsPrivileged([
  { scheme: 'tinted', privileges: { standard: true, secure: true } },
]); // before app 'ready'

protocol.handle('tinted', (request) => {
  const root = path.join(__dirname, '../renderer');
  const target = path.normalize(path.join(root, new URL(request.url).pathname));
  if (!target.startsWith(root + path.sep)) return new Response(null, { status: 404 });
  return net.fetch(pathToFileURL(target).toString());
});
```

- Dev loads the Vite dev server URL only when `!app.isPackaged`.

## Content Security Policy

Ship a CSP in `index.html` and, for the custom protocol, as a response header too. The renderer never talks to the network, including the core, so `connect-src` is `'none'`.

```
default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:;
font-src 'self'; connect-src 'none'; base-uri 'none'; form-action 'none'
```

`frame-ancestors` is ignored in a meta tag; put it in the header if needed. Vite HMR in dev needs `ws:` for the dev server and inline styles; scope that relaxation to dev builds and check the built `index.html` contains the strict policy. Set dynamic styles through the CSSOM (`el.style.setProperty('--edge-opacity', '0.45')`, `data-state` attributes), which CSP allows, instead of inline `style` attributes.

## Navigation, windows, permissions

```ts
app.on('web-contents-created', (_event, contents) => {
  contents.on('will-navigate', (event) => event.preventDefault());
  contents.on('will-attach-webview', (event) => event.preventDefault());
  contents.setWindowOpenHandler(() => ({ action: 'deny' }));
});

app.whenReady().then(() => {
  session.defaultSession.setPermissionRequestHandler((_wc, _permission, callback) => callback(false));
  session.defaultSession.setPermissionCheckHandler(() => false);
});
```

Denying all permissions also blocks `navigator.clipboard` in the renderer, which is the point: only main reads the clipboard.

"Open audit log" and "Preferences" use `shell.openPath` or `shell.showItemInFolder` with a path computed in main. Tinted v1 has no reason to call `shell.openExternal`; if one appears, accept only constant `https:` URLs defined in main.

## Preload: narrow API

Expose one function per intent and one subscription. Never expose `ipcRenderer`, the IPC event object, or a generic channel sender.

```ts
import { contextBridge, ipcRenderer, type IpcRendererEvent } from 'electron';
import type { Snapshot, TintedApi } from '../shared/ipc';

const api: TintedApi = {
  toggleMode: () => ipcRenderer.invoke('tinted:toggle-mode'),
  clean: (rowId) => ipcRenderer.invoke('tinted:clean', rowId),
  setPointerInside: (inside) => ipcRenderer.send('tinted:pointer', inside),
  onSnapshot: (listener) => {
    const wrapped = (_event: IpcRendererEvent, snapshot: Snapshot) => listener(snapshot);
    ipcRenderer.on('tinted:snapshot', wrapped);
    return () => ipcRenderer.removeListener('tinted:snapshot', wrapped);
  },
};

contextBridge.exposeInMainWorld('tinted', api);
```

## Main: validate sender and arguments

```ts
function assertFromPill(event: Electron.IpcMainInvokeEvent | Electron.IpcMainEvent): void {
  if (event.sender !== pillWindow?.webContents) throw new Error('untrusted IPC sender');
  const url = event.senderFrame?.url ?? '';
  if (!url.startsWith(APP_ORIGIN)) throw new Error('untrusted IPC frame');
}

ipcMain.handle('tinted:clean', (event, rowId: unknown) => {
  assertFromPill(event);
  if (typeof rowId !== 'string' || !ROW_ID.test(rowId)) throw new Error('invalid row id');
  return sensor.clean(rowId);
});
```

Arguments are ids or booleans, never text. Error messages thrown from handlers reach the renderer, so they name the problem, never a value.

## Fuses

Flip fuses on the packaged binary with `@electron/fuses` (in an electron-builder `afterPack` hook, or the builder's own fuse config if the pinned version has one).

```ts
await flipFuses(electronBinaryPath, {
  version: FuseVersion.V1,
  resetAdHocDarwinSignature: true, // arm64 macOS needs a valid signature after flipping
  [FuseV1Options.RunAsNode]: false,
  [FuseV1Options.EnableNodeOptionsEnvironmentVariable]: false,
  [FuseV1Options.EnableNodeCliInspectArguments]: false,
  [FuseV1Options.EnableEmbeddedAsarIntegrityValidation]: true,
  [FuseV1Options.OnlyLoadAppFromAsar]: true,
  [FuseV1Options.EnableCookieEncryption]: true,
});
```

`RunAsNode` matters for Tinted: left on, any local process can run arbitrary Node under Tinted's identity and macOS permissions (Accessibility in v1.5). With the custom protocol in place, also turn `GrantFileProtocolExtraPrivileges` off. Verify the packaged app still starts after flipping.

## Upgrades

Stay on a supported Electron major and pin the exact version. Read the breaking-changes page for every major crossed. Re-check this file's snippets against the new version's API.

## Review checklist

- [ ] Window flags set explicitly; no `webview`, no remote content.
- [ ] CSP strict in the built output; `connect-src 'none'`.
- [ ] Navigation, new windows, permissions denied.
- [ ] Preload exposes intents only; IPC handlers check sender and arguments.
- [ ] No text content in IPC payloads, errors, or logs.
- [ ] Fuses flipped in packaged builds; app still launches.
