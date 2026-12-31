# Tinted

A local screen protector for AI tools. Tinted watches what you copy, and when the clipboard holds an API key, token, password, or private key, it offers to replace each secret with a placeholder such as `[[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]` before you paste it into Claude, ChatGPT, Cursor, or any other AI app.

Everything runs on your machine. Tinted sends nothing anywhere: no servers, no accounts, no telemetry.

> **Status: 0.1.0, the first release.** The menu-bar app watches what you copy. When the clipboard holds a secret, the pill shows it and offers to replace it with a placeholder. The release is an unsigned Apple silicon dmg with its own Java runtime inside, so installing takes one trip through System Settings, see [`docs/install.md`](docs/install.md). What changed and what is known to be wrong is in [`CHANGELOG.md`](CHANGELOG.md), and what was checked by hand is in [`docs/manual-checks.md`](docs/manual-checks.md). See [`docs/IMPLEMENTATION_PLAN.md`](docs/IMPLEMENTATION_PLAN.md) for the roadmap.

## How it works

- A macOS menu-bar app (Electron, TypeScript) shows a small glass pill at the top of the screen. Blue means protected, grey means paused, red means not protected.
- A local Java 21 daemon detects secrets with rules based on the open gitleaks rule set and redacts them with deterministic placeholders. It listens on `127.0.0.1` only.
- A global hotkey, `⌘⇧E`, turns protection on and off. A second one, `⌘\`, hides and shows the pill.

Design: [`docs/DESIGN.md`](docs/DESIGN.md), visual reference [`design/mockup.html`](design/mockup.html). How the pieces fit: [`docs/architecture.md`](docs/architecture.md).

## Limitations

Tinted v1 only sees what you copy. It does not see files or command output an AI agent reads by itself (planned for v2 as a local proxy), text you type by hand, or secrets its rules do not recognize. It is a guardrail you can switch off, not enforcement.

By default it offers to clean and does not do it unasked, so a secret stays in the clipboard until you press Clean, or turn on auto-clean in the menu-bar icon's menu. Other apps and clipboard managers can read it before that. Text over 1 MiB is not checked at all. After a Clean, the original stays in Tinted's memory for 30 s for Undo.

The rules match secrets as written. A key inside base64, split across two strings, or spelled with look-alike letters gets through: 2 of the 14 shapes in `fixtures/adversarial/` are caught. The full list, and everything else Tinted does not protect against, is in [`docs/threat-model.md`](docs/threat-model.md). How fast it is, and how well the rules do on the fixture corpus, is in [`docs/benchmarks.md`](docs/benchmarks.md).

## How it was built

Tinted is built with an AI coding agent, Claude Code, and the way the agent is directed is part of the repository:

- [`docs/IMPLEMENTATION_PLAN.md`](docs/IMPLEMENTATION_PLAN.md) is the plan the agent works from, one phase at a time. A phase ends with its checks, a list of what was done and what deviated, and a stop for review.
- [`CLAUDE.md`](CLAUDE.md) holds the standing instructions: the security rules that may not be broken, the commands that must pass, and the conventions.
- [`.claude/skills`](.claude/skills) holds what the agent has to know about this codebase: detection rules and fixtures, leak safety, the local daemon, the Electron shell, and Java and TypeScript practice.

The agent does not get the last word. Each phase is one pull request, and only a person merges it. What a test cannot prove is checked by hand and recorded in [`docs/manual-checks.md`](docs/manual-checks.md), with the checks that did not run marked as such.

## Repository layout

```
core/       Java 21 Maven build: core-engine, core-daemon, core-cli, core-bench
app/        Electron app: src/main, src/preload, src/renderer
rules/      detection rules: the gitleaks import, the curated rules, and the generated rule file
policies/   shipped policies
fixtures/   fake, format-valid test inputs; never real credentials
docs/       plan, design spec, architecture, threat model, policy reference, benchmarks
design/     visual mockup
.claude/    skills for the coding agent; its standing instructions are in CLAUDE.md
```

## Install

Download the dmg from the [latest release](../../releases/latest), or build it, then open it and drag Tinted to Applications. The first launch is blocked by Gatekeeper because the app is unsigned; [`docs/install.md`](docs/install.md) has the steps past that, and what the app does and does not touch. No Java has to be installed: a trimmed runtime is inside the app.

## Development

Tool versions are pinned in [`mise.toml`](mise.toml) (Java 21, Maven, Node). With [mise](https://mise.jdx.dev) installed, run once in the repository root:

```bash
mise install
```

The pinned versions apply only inside this folder.

```bash
# core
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

# app
cd app && npm ci
cd app && npm run lint && npm run typecheck && npm test
cd app && npm run e2e             # the real app and core, needs the daemon jar and Java 21

# run the app: build the daemon jar first, then start with Java 21 on hand
cd core && mvn -pl core-daemon -am package -DskipTests -DskipITs
cd app && mise exec -- npm run dev

# the dmg for this machine: link the Java runtime, prove the daemon runs on it, then package
cd app && mise exec -- npm run jre && mise exec -- npm run package
```

The first `npm run dev` downloads the Electron binary (checksum-verified). Quit the dev app from its menu-bar icon or with Ctrl+C in the terminal.

If `npm run dev` fails with `Cannot read properties of undefined (reading 'isPackaged')`, the environment has `ELECTRON_RUN_AS_NODE` set (VS Code extension hosts set it). Run `env -u ELECTRON_RUN_AS_NODE npm run dev`.

## License

[Apache License 2.0](LICENSE). Third-party notices: [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
