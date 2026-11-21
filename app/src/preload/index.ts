// The only bridge between the renderer and main: one function per user intent and two
// subscriptions. It never exposes ipcRenderer, and no call carries text.
import { contextBridge, ipcRenderer, type IpcRendererEvent } from 'electron';
import { Channel, type EdgeCommand, type Snapshot, type TintedApi } from '../shared/ipc';

function subscribe<T>(channel: string, listener: (payload: T) => void): () => void {
  const wrapped = (_event: IpcRendererEvent, payload: T) => listener(payload);
  ipcRenderer.on(channel, wrapped);
  return () => ipcRenderer.removeListener(channel, wrapped);
}

const api: TintedApi = {
  toggleMode: () => ipcRenderer.send(Channel.toggleMode),
  retry: () => ipcRenderer.send(Channel.retry),
  setExpanded: (expanded) => ipcRenderer.send(Channel.setExpanded, expanded),
  setPointerInside: (inside) => ipcRenderer.send(Channel.pointer, inside),
  openAuditLog: () => ipcRenderer.send(Channel.openAuditLog),
  drag: (deltaX) => ipcRenderer.send(Channel.drag, deltaX),
  dragEnd: () => ipcRenderer.send(Channel.dragEnd),
  clean: () => ipcRenderer.send(Channel.clean),
  keep: () => ipcRenderer.send(Channel.keep),
  undo: () => ipcRenderer.send(Channel.undo),
  allow: (rowId) => ipcRenderer.send(Channel.allow, rowId),
  onSnapshot: (listener) => subscribe<Snapshot>(Channel.snapshot, listener),
  onEdge: (listener) => subscribe<EdgeCommand>(Channel.edge, listener),
};

contextBridge.exposeInMainWorld('tinted', api);
