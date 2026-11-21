// electron-builder afterPack hook: flips Electron's fuses on the packed binary.
//
// RunAsNode matters most. Left on, any local process could run arbitrary Node under Tinted's
// identity and whatever macOS permissions it has. Flipping fuses edits the binary, which breaks its
// signature, so the hook re-signs ad hoc on macOS: Apple silicon refuses to run an unsigned binary.
const { join } = require('node:path');
const { flipFuses, FuseVersion, FuseV1Options } = require('@electron/fuses');

module.exports = async function afterPack(context) {
  if (context.electronPlatformName !== 'darwin') {
    throw new Error('afterPack: only macOS is packaged for v1');
  }
  const app = join(context.appOutDir, `${context.packager.appInfo.productFilename}.app`);
  await flipFuses(join(app, 'Contents', 'MacOS', context.packager.appInfo.productFilename), {
    version: FuseVersion.V1,
    resetAdHocDarwinSignature: true,
    [FuseV1Options.RunAsNode]: false,
    // Off: the app keeps no cookies (connect-src is none), and on macOS this fuse keys the store
    // through the Keychain, where an ad hoc signature changes every build and could prompt.
    [FuseV1Options.EnableCookieEncryption]: false,
    [FuseV1Options.EnableNodeOptionsEnvironmentVariable]: false,
    [FuseV1Options.EnableNodeCliInspectArguments]: false,
    [FuseV1Options.EnableEmbeddedAsarIntegrityValidation]: true,
    [FuseV1Options.OnlyLoadAppFromAsar]: true,
    [FuseV1Options.GrantFileProtocolExtraPrivileges]: false,
  });
};
