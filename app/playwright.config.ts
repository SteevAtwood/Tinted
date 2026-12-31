import { defineConfig } from '@playwright/test';

// Electron only: no browser download. Each test starts its own app and its own core.
// On CI the github reporter also turns each failure into an annotation on the run, so the
// failed test is named on the commit's checks without opening the log.
export default defineConfig({
  testDir: 'e2e',
  timeout: 60_000,
  workers: 1,
  reporter: process.env['CI'] ? [['list'], ['github']] : 'list',
});
