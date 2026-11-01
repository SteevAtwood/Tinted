import { defineConfig } from '@playwright/test';

// Electron only: no browser download. Each test starts its own app and its own core.
export default defineConfig({
  testDir: 'e2e',
  timeout: 60_000,
  workers: 1,
  reporter: 'list',
});
