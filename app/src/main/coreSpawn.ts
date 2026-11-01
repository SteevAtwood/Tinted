import { spawn } from 'node:child_process';
import { join, resolve } from 'node:path';
import { app } from 'electron';
import type { CoreChild } from './coreProcess';

/**
 * The JVM reads JAVA_TOOL_OPTIONS and friends and can load agents from them, so only these pass. The
 * last three decide where the core writes daemon.json, and the app reads it from the same place. A
 * dev run takes Java from JAVA_HOME, which `mise exec` sets, or else from PATH.
 */
function coreEnv(): NodeJS.ProcessEnv {
  const env: NodeJS.ProcessEnv = {};
  for (const name of [
    'PATH',
    'HOME',
    'LANG',
    'TMPDIR',
    'XDG_DATA_HOME',
    'XDG_STATE_HOME',
    'APPDATA',
  ]) {
    const value = process.env[name];
    if (value !== undefined) {
      env[name] = value;
    }
  }
  return env;
}

function javaBinary(): string {
  if (app.isPackaged) {
    return join(process.resourcesPath, 'jre', 'bin', 'java');
  }
  const javaHome = process.env['JAVA_HOME'];
  return javaHome ? join(javaHome, 'bin', 'java') : 'java';
}

function coreJar(): string {
  return app.isPackaged
    ? join(process.resourcesPath, 'core', 'core-daemon.jar')
    : resolve(app.getAppPath(), '..', 'core', 'core-daemon', 'target', 'core-daemon.jar');
}

/**
 * The stdin pipe is never written to. Its only job is to close when this process dies, which stops
 * the core. Output is ignored: nothing the core prints belongs anywhere in the app.
 *
 * @param homeOverride a temp home for tests, passed on so the core stays out of the real one
 */
export function spawnCore(homeOverride: string | null): CoreChild {
  const args = [
    ...(homeOverride ? [`-Duser.home=${homeOverride}`] : []),
    '-jar',
    coreJar(),
    '--exit-on-stdin-eof',
  ];
  const child = spawn(javaBinary(), args, {
    shell: false,
    stdio: ['pipe', 'ignore', 'ignore'],
    env: coreEnv(),
  });
  child.stdin?.on('error', () => undefined);
  return child as CoreChild;
}
