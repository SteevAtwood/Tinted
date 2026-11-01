import { clipboard } from 'electron';
import type { ClipboardPort } from './clipboardSensor';

export const electronClipboard: ClipboardPort = {
  readText: () => clipboard.readText(),
  writeText: (text) => clipboard.writeText(text),
  clear: () => clipboard.clear(),
};

/**
 * For smoke tests on a developer's machine, which must not overwrite what the developer copied. The
 * test reaches it through the global. Only ever created when !app.isPackaged.
 */
export function memoryClipboard(): ClipboardPort {
  const store = { text: '' };
  (globalThis as { __tintedClipboard?: typeof store }).__tintedClipboard = store;
  return {
    readText: () => Promise.resolve(store.text),
    writeText: (text) => {
      store.text = text;
      return Promise.resolve();
    },
    clear: () => {
      store.text = '';
    },
  };
}
