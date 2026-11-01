import { lstat, readFile } from 'node:fs/promises';
import { join } from 'node:path';

export interface DaemonInfo {
  port: number;
  token: string;
  pid: number;
  version: string;
}

const MAX_BYTES = 4096;

function parse(value: unknown): DaemonInfo | null {
  if (typeof value !== 'object' || value === null) {
    return null;
  }
  const v = value as Record<string, unknown>;
  const { port, token, pid, version } = v;
  const valid =
    typeof port === 'number' &&
    Number.isInteger(port) &&
    port >= 1 &&
    port <= 65535 &&
    typeof token === 'string' &&
    token.length > 0 &&
    typeof pid === 'number' &&
    typeof version === 'string';
  return valid ? { port, token, pid, version } : null;
}

/**
 * Null until the file is usable: present, private, ours, well formed, and written by this child. A
 * killed daemon leaves its file behind, and the pid is what tells that one apart.
 */
export async function readDaemonFile(dir: string, childPid: number): Promise<DaemonInfo | null> {
  const file = join(dir, 'daemon.json');
  try {
    const stat = await lstat(file);
    const mine = process.getuid === undefined || stat.uid === process.getuid();
    if (!stat.isFile() || !mine || stat.size > MAX_BYTES || (stat.mode & 0o077) !== 0) {
      return null;
    }
    const info = parse(JSON.parse(await readFile(file, 'utf8')) as unknown);
    return info?.pid === childPid ? info : null;
  } catch {
    return null;
  }
}
