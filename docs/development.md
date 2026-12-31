# Development

Building, testing, and running Tinted from source. To use Tinted, [install the release](install.md).

## Setup

Tool versions are pinned in [`mise.toml`](../mise.toml) (Java 21, Maven, Node). With [mise](https://mise.jdx.dev) installed, run once in the repository root:

```bash
mise install
```

The pinned versions apply only inside this folder.

## Repository layout

```
core/       Java 21 Maven build: core-engine, core-daemon, core-cli, core-bench
app/        Electron app: src/main, src/preload, src/renderer
rules/      detection rules: the gitleaks import, the curated rules, and the generated rule file
policies/   shipped policies
fixtures/   fake, format-valid test inputs; never real credentials
docs/       plan, design spec, architecture, threat model, policy reference, benchmarks, README pictures
design/     visual mockup
.claude/    skills for the coding agent; its standing instructions are in CLAUDE.md
```

## Core

```bash
cd core && mvn -B verify          # or ./mvnw -B verify without mise

# scan text for secrets; prints metadata only, never the value (exit 0 clean, 1 findings, 2 error)
java -jar core/core-cli/target/core-cli.jar scan < some-file

# print the text with secrets replaced by placeholders
java -jar core/core-cli/target/core-cli.jar scan --redact < some-file

# check a policy file
java -jar core/core-cli/target/core-cli.jar policy validate policies/default.json

# score the rules over the fixture corpus: precision and recall per rule, adversarial cases
java -jar core/core-cli/target/core-cli.jar eval fixtures/manifest.json

# benchmarks: the engine under JMH, and /v1/check latency over loopback
cd core && mvn -pl core-bench -am package -DskipTests -DskipITs
java -jar core/core-bench/target/benchmarks.jar EvaluateBench
java -cp core/core-bench/target/benchmarks.jar dev.tinted.bench.LoopbackLatency

# run the daemon: loopback only, port and token go to daemon.json (owner-only), stops on SIGTERM
java -jar core/core-daemon/target/core-daemon.jar

# after changing anything in rules/: regenerate the rule file, then rebuild
java -jar core/core-cli/target/core-cli.jar rules import
```

## App

```bash
cd app && npm ci
cd app && npm run lint && npm run typecheck && npm test
cd app && npm run e2e             # the real app and core, needs the daemon jar and Java 21

# run the app: build the daemon jar first, then start with Java 21 on hand
cd core && mvn -pl core-daemon -am package -DskipTests -DskipITs
cd app && mise exec -- npm run dev
```

The first `npm run dev` downloads the Electron binary (checksum-verified). Quit the dev app from its menu-bar icon or with Ctrl+C in the terminal.

If `npm run dev` fails with `Cannot read properties of undefined (reading 'isPackaged')`, the environment has `ELECTRON_RUN_AS_NODE` set (VS Code extension hosts set it). Run `env -u ELECTRON_RUN_AS_NODE npm run dev`.

`npm run e2e` gives every test its own temporary home and a fake clipboard; the one test that uses the real clipboard runs only in CI. A test that fails in CI is also written as an annotation on the run, so its name shows on the commit's checks without opening the log.

## Packaging

```bash
# the dmg for this machine: link the Java runtime, prove the daemon runs on it, then package
cd app && mise exec -- npm run jre && mise exec -- npm run package
```

[`release-checklist.md`](release-checklist.md) has what a dmg is checked for before anyone downloads it.

## README pictures

```bash
# build the daemon jar first, as for npm run dev
cd app && mise exec -- npm run readme-images
```

Tinted keeps its windows out of screen capture, so the pictures in the README cannot be screenshots. The script starts the built app with a temporary home and an in-memory clipboard, copies fake keys from `fixtures/`, has each window draw itself, and sets the results on a drawn desktop (`app/scripts/readmeImages.html`). It writes to `docs/images/`. A pill appears on the screen for about ten seconds while it runs. Placeholder ids differ from run to run: they are made with a salt kept in the app's home, and each run has its own.
