import { join, isAbsolute } from 'node:path';

type Env = Record<string, string | undefined>;

// Mirrors AppDirs in core-engine: the app reads daemon.json where the daemon writes it.

export function dataDir(home: string, platform: string, env: Env): string {
  if (platform === 'darwin') {
    return join(home, 'Library', 'Application Support', 'Tinted');
  }
  if (platform === 'win32') {
    return env['APPDATA'] ? join(env['APPDATA'], 'Tinted') : join(home, 'Tinted');
  }
  const xdg = env['XDG_DATA_HOME'];
  return xdg && isAbsolute(xdg) ? join(xdg, 'tinted') : join(home, '.local', 'share', 'tinted');
}

export function logDir(home: string, platform: string, env: Env): string {
  if (platform === 'darwin') {
    return join(home, 'Library', 'Logs', 'Tinted');
  }
  if (platform === 'win32') {
    return join(dataDir(home, platform, env), 'Logs');
  }
  const xdg = env['XDG_STATE_HOME'];
  return xdg && isAbsolute(xdg) ? join(xdg, 'tinted') : join(home, '.local', 'state', 'tinted');
}
