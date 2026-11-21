// Checks a packed Tinted.app the way the release checklist asks, and exits non-zero on the first
// problem. The launch itself is a separate, manual step: this only looks at what is on disk.
//
//   node scripts/checkBundle.cjs                      the build for this machine, under dist/
//   node scripts/checkBundle.cjs dist/mac-arm64/Tinted.app
const { execFileSync, spawnSync } = require('node:child_process');
const { accessSync, constants, readFileSync, statSync } = require('node:fs');
const { join } = require('node:path');
const { listPackage } = require('@electron/asar');
const { getCurrentFuseWire, FuseV1Options, FuseState } = require('@electron/fuses');

const app =
  process.argv[2] ?? join('dist', process.arch === 'arm64' ? 'mac-arm64' : 'mac', 'Tinted.app');
const problems = [];
const check = (ok, what) => {
  if (!ok) {
    problems.push(what);
  }
};

const java = join(app, 'Contents', 'Resources', 'jre', 'bin', 'java');
try {
  accessSync(java, constants.X_OK);
  // java -version writes to stderr.
  const run = spawnSync(java, ['-version'], { encoding: 'utf8' });
  check(run.status === 0, 'the bundled java exits with an error');
  check(/version "21/.test(run.stderr), 'the bundled java is not 21');
} catch (error) {
  problems.push(`the bundled java does not run: ${error.code ?? error.name}`);
}

const jar = join(app, 'Contents', 'Resources', 'core', 'core-daemon.jar');
try {
  check(statSync(jar).size > 1_000_000, 'the daemon jar is too small to be the shaded jar');
} catch {
  problems.push('the daemon jar is missing');
}

const plist = readFileSync(join(app, 'Contents', 'Info.plist'), 'utf8');
check(
  /<key>LSUIElement<\/key>\s*<(true\/|string>1<\/string)/.test(plist),
  'LSUIElement is not set',
);
check(/<key>ElectronAsarIntegrity<\/key>/.test(plist), 'asar integrity is not recorded');

// What the app loads from the asar. A files: edit that drops one of these builds without a word
// and leaves a blank pill or a tray with no icon.
const asar = join(app, 'Contents', 'Resources', 'app.asar');
try {
  const entries = new Set(listPackage(asar).map((entry) => entry.replace(/^\//, '')));
  for (const required of [
    'package.json',
    'out/main/index.js',
    'out/preload/index.js',
    'out/renderer/index.html',
    'out/renderer/edge.html',
    'assets/icons/trayOn.png',
    'assets/icons/trayOn@2x.png',
    'assets/icons/trayOffTemplate.png',
    'assets/icons/trayOffTemplate@2x.png',
    'assets/icons/trayError.png',
    'assets/icons/trayError@2x.png',
  ]) {
    check(entries.has(required), `app.asar lacks ${required}`);
  }
  check(
    [...entries].some((entry) => /^out\/renderer\/assets\/.*\.js$/.test(entry)),
    'app.asar has no renderer script',
  );
} catch (error) {
  problems.push(`cannot list app.asar: ${error.code ?? error.name}`);
}

const binary = join(app, 'Contents', 'MacOS', 'Tinted');
getCurrentFuseWire(binary)
  .then((wire) => {
    const expect = (option, state, name) =>
      check(
        wire[option] === state,
        `fuse ${name} is not ${state === FuseState.ENABLE ? 'on' : 'off'}`,
      );
    expect(FuseV1Options.RunAsNode, FuseState.DISABLE, 'RunAsNode');
    expect(FuseV1Options.EnableNodeOptionsEnvironmentVariable, FuseState.DISABLE, 'NODE_OPTIONS');
    expect(FuseV1Options.EnableNodeCliInspectArguments, FuseState.DISABLE, 'inspect arguments');
    expect(FuseV1Options.OnlyLoadAppFromAsar, FuseState.ENABLE, 'OnlyLoadAppFromAsar');
    expect(FuseV1Options.EnableEmbeddedAsarIntegrityValidation, FuseState.ENABLE, 'asar integrity');
    expect(FuseV1Options.GrantFileProtocolExtraPrivileges, FuseState.DISABLE, 'file: privileges');
    try {
      execFileSync('codesign', ['--verify', '--deep', '--strict', app], { stdio: 'ignore' });
    } catch {
      problems.push('codesign --verify fails');
    }
    if (problems.length > 0) {
      for (const problem of problems) {
        console.error(`bundle: ${problem}`);
      }
      process.exit(1);
    }
    console.log(`bundle ok: ${app}`);
  })
  .catch((error) => {
    console.error(`cannot read the fuses: ${error.name}`);
    process.exit(1);
  });
