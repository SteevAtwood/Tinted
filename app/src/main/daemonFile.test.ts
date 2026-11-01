import { mkdtempSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { readDaemonFile } from './daemonFile';

const VALID = { port: 5000, token: 'tok', pid: 42, version: '0.1.0' };

function dirWith(content: string, mode = 0o600): string {
  const dir = mkdtempSync(join(tmpdir(), 'tinted-daemon-'));
  writeFileSync(join(dir, 'daemon.json'), content, { mode });
  return dir;
}

describe('readDaemonFile', () => {
  it('returns a valid private file written by this child', async () => {
    await expect(readDaemonFile(dirWith(JSON.stringify(VALID)), 42)).resolves.toEqual(VALID);
  });

  it('is null when the file is missing', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'tinted-daemon-'));

    await expect(readDaemonFile(dir, 42)).resolves.toBeNull();
  });

  it('ignores a stale file left by another process', async () => {
    await expect(readDaemonFile(dirWith(JSON.stringify(VALID)), 43)).resolves.toBeNull();
  });

  it('refuses a file other users can read', async () => {
    await expect(readDaemonFile(dirWith(JSON.stringify(VALID), 0o644), 42)).resolves.toBeNull();
  });

  it('refuses a symlink', async () => {
    const target = join(dirWith(JSON.stringify(VALID)), 'daemon.json');
    const dir = mkdtempSync(join(tmpdir(), 'tinted-daemon-'));
    symlinkSync(target, join(dir, 'daemon.json'));

    await expect(readDaemonFile(dir, 42)).resolves.toBeNull();
  });

  it.each([
    ['broken JSON', '{'],
    ['a bad port', JSON.stringify({ ...VALID, port: 70000 })],
    ['an empty token', JSON.stringify({ ...VALID, token: '' })],
    ['a missing version', JSON.stringify({ port: 5000, token: 'tok', pid: 42 })],
  ])('refuses %s', async (_name, content) => {
    await expect(readDaemonFile(dirWith(content), 42)).resolves.toBeNull();
  });
});
