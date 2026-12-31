# Packaging

Read when changing electron-builder config, the bundled Java runtime, the dmg, or the signing and install docs (Phase 7). Acceptance: a fresh macOS user account installs the dmg, launches, the pill turns blue, the clipboard flow works, and no system Java is required.

## Minimal Java runtime with jlink

```bash
# which JDK modules the daemon needs
# (the daemon jar is shaded, see java-best-practices/maven.md, so no --class-path is needed)
jdeps --multi-release 21 --ignore-missing-deps --print-module-deps \
  core/core-daemon/target/core-daemon.jar

# build the runtime from that list
jlink --add-modules <modules from jdeps> \
  --strip-debug --no-header-files --no-man-pages --compress=zip-6 \
  --output app/build/jre
```

- Check `jlink --help` for the compression syntax of the JDK in use.
- `jdeps` can miss modules needed through reflection or optional dependencies (Jackson is a common source). Prove the runtime by starting the daemon with `app/build/jre/bin/java -jar ...` in CI and calling `/v1/health`.
- Build the runtime with a JDK of the target architecture. An arm64 dmg needs an arm64 runtime; an x64 dmg needs an x64 one (or the target JDK's `jmods` via `--module-path`).
- Use the same JDK 21 build that compiled the core.

## electron-builder

```yaml
# app/electron-builder.yml (sketch)
appId: dev.tinted.app
productName: Tinted
asar: true
extraResources:
  - from: build/jre
    to: jre
  - from: ../core/core-daemon/target/core-daemon.jar
    to: core/core-daemon.jar
mac:
  target:
    - target: dmg
      arch: [arm64]
  extendInfo:
    LSUIElement: true
```

- The runtime and jar go in `extraResources`, outside the asar, and are found at runtime through `process.resourcesPath` (see core-process.md). Confirm `Contents/Resources/jre/bin/java` is executable in the built `.app`.
- Add x64 only if it is easy: it needs its own runtime, so build per architecture rather than a universal app.
- Flip fuses after packing (see security.md).
- Pin the electron-builder version like every other dependency.

## Unsigned builds

v1 ships unsigned. Gatekeeper blocks unsigned downloads. The plan documents right-click, Open; on recent macOS versions that bypass was replaced by approving the app in System Settings, Privacy & Security. Verify on the target macOS and document the exact steps that work, with the macOS version.

Apple silicon refuses to run binaries without at least an ad-hoc signature. Flipping fuses or editing the bundle invalidates signatures. After building, run `codesign --verify --deep --strict --verbose=2 Tinted.app`; if it fails, ad-hoc sign (`codesign --force --deep --sign - Tinted.app`) and document the step.

## Signing and notarization (documented, not automated)

Write the steps in `docs/`, do not wire them into CI:

1. Developer ID Application certificate.
2. Hardened runtime with entitlements. A JVM usually needs JIT-related entitlements (for example `com.apple.security.cs.allow-jit`); determine the exact set by testing the signed build, and record why each one is there.
3. Sign every Mach-O binary and dylib in the bundled runtime, inside out, then the app.
4. `xcrun notarytool submit Tinted.dmg --wait`, then `xcrun stapler staple Tinted.dmg`.

electron-builder can do this through its signing environment variables; check the names for the pinned version.

## Clean-machine checklist

Keep it as a file in `docs/` and fill it on every release candidate:

- [ ] Fresh macOS user account or VM; `/usr/libexec/java_home` reports no Java.
- [ ] Install the dmg; record the first-launch Gatekeeper steps that were needed.
- [ ] Pill turns blue within 5 s; tray icon is blue; no Dock icon.
- [ ] Hotkey toggles OFF and ON.
- [ ] Copy a fixture with a fake AWS key, see the row, Clean, paste shows `[[TINT:AWS_ACCESS_KEY_ID:...]]`.
- [ ] `kill` the Java process: pill red within 3 s, recovers.
- [ ] Quit: no Java process left (`pgrep -fl core-daemon`).
- [ ] `~/Library/Application Support/Tinted/salt` and `daemon.json` (while running) have mode `600` (`stat -f %Lp`).
- [ ] Record macOS version, chip, dmg SHA-256, and build commit.
