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
site/       the website: one static page in site/public, and the check of its numbers
integrations/  the Claude Code hooks lab, the ground for the agent guard of v2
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

## Website

```bash
# preview on the loopback address; there is nothing to build
python3 -m http.server 4173 --bind 127.0.0.1 --directory site/public

# the page's numbers and wording against their sources, no script, nothing from another host
mise exec -- node --test site/site.test.mjs

# format, with the app's Prettier settings
cd app && mise exec -- npx prettier --config .prettierrc.json --write ../site
```

`site/public/` is the whole website: one HTML file, one stylesheet, the icon in three forms, and two typefaces with their licenses. It runs no script and has no build step. The preview is at `http://127.0.0.1:4173/`.

The page quotes numbers from this repository: how many rules there are, how many the default policy marks for replacing and how many it only flags, the version, the name of the dmg, the speed measured in `docs/benchmarks.md`. Each sits in an element with a `data-fact` attribute, and `site/site.test.mjs` compares it with its source and, where the wording carries the meaning, reads the words around it, so a change to the rules, the policy, the fixtures, the benchmarks or the app version fails CI until the page agrees. Two numbers have no source a test can read: the count of tests is held to the README's sentence, and the size of the dmg is updated by hand at a release.

The markup is held to a short list of elements and attributes, which the test names, so that everything the page loads or links to is something the test reads. A new element or attribute is added to that list on purpose. A comment in the HTML fails the check, because the test reads the markup as text.

The pill, the toast and the panel rows on the page are drawn in CSS, in the page's three colors: ink, paper and a neutral grey, with red kept for "Not protected". They are not pictures of the app, and the page says so once, beside the three states. Their wording is the app's: each label carries a `data-ui` attribute that names a string in `app/src/renderer/i18n/en.json`, and the test compares the two.

`favicon-32.png` and `apple-touch-icon.png` are the mark of `favicon.svg` in paper on an ink tile, for browsers that do not take an SVG icon. Draw them again if the mark changes.

The `site` workflow runs the check on every pull request that touches the page or a file the check reads; the check fails when the workflow's list of paths misses one of them. On `main` it also publishes `site/public/` with GitHub Pages at <https://steevatwood.github.io/Tinted/>, and it can be started by hand from the Actions tab to publish again. Pages is switched on once in the repository settings: Settings, Pages, Source: GitHub Actions. A domain of its own is added on the same settings page.

## The hooks lab

```bash
# every case; needs a logged-in Claude Code, so it runs by hand and not in CI
mise exec -- node integrations/claude-code/lab/run.mjs

# some cases, by the start of their ids; CLAUDE_BIN picks another Claude Code than the one on the PATH
CLAUDE_BIN=/path/to/claude mise exec -- node integrations/claude-code/lab/run.mjs --only replace-,stop

# no session: look through the kept results and recordings for a name or a path of this machine
mise exec -- node integrations/claude-code/lab/run.mjs --check-kept
```

The lab runs headless Claude Code sessions with a hook that records what it is given and answers as each case asks, to find out what hooks do before the agent guard (plan §13) is built on them. It uses a marker string and no real secret, and it starts no part of Tinted. What it found is in [`agent-hooks.md`](agent-hooks.md); how it works and what it leaves behind is in the [lab's README](../integrations/claude-code/lab/README.md).

A full run rewrites `results/<version>.json` and `recordings/<version>/` in the lab's folder for the Claude Code it ran, so a change to either is a new measurement and belongs in a commit of its own. Run `--check-kept` before that commit.
