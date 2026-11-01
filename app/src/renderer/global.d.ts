import type { TintedApi } from '../shared/ipc';

declare global {
  interface Window {
    tinted: TintedApi;
  }
}
