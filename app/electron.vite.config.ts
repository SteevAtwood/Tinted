import { resolve } from 'node:path';
import { defineConfig } from 'electron-vite';
import type { Plugin } from 'vite';

// The renderer never talks to the network, so the shipped policy allows nothing but bundled files.
const STRICT_CSP = [
  "default-src 'none'",
  "script-src 'self'",
  "style-src 'self'",
  "img-src 'self' data:",
  "font-src 'self'",
  "connect-src 'none'",
  "base-uri 'none'",
  "form-action 'none'",
].join('; ');

// Dev only: Vite injects styles inline and talks to its dev server over a websocket for HMR.
const DEV_CSP = [
  "default-src 'none'",
  "script-src 'self'",
  "style-src 'self' 'unsafe-inline'",
  "img-src 'self' data:",
  "font-src 'self'",
  "connect-src 'self' ws:",
  "base-uri 'none'",
  "form-action 'none'",
].join('; ');

function contentSecurityPolicy(): Plugin {
  return {
    name: 'tinted-csp',
    transformIndexHtml: {
      order: 'pre',
      handler(html, ctx) {
        return html.replace('%TINTED_CSP%', ctx.server ? DEV_CSP : STRICT_CSP);
      },
    },
  };
}

export default defineConfig({
  main: {},
  preload: {},
  renderer: {
    plugins: [contentSecurityPolicy()],
    build: {
      rollupOptions: {
        input: {
          index: resolve(__dirname, 'src/renderer/index.html'),
          edge: resolve(__dirname, 'src/renderer/edge.html'),
        },
      },
    },
  },
});
