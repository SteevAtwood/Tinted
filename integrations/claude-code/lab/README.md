# The hooks lab

Tinted's agent guard (plan §13) rests on what Claude Code's hooks do. This lab finds that out on
live sessions, so that nothing is built on a sentence of the documentation alone. What it found is
in [`docs/agent-hooks.md`](../../../docs/agent-hooks.md).

It tests Claude Code, not Tinted: no daemon runs, and the "secret" is a marker string.

## Run it

```bash
mise exec -- node integrations/claude-code/lab/run.mjs                      # every case
mise exec -- node integrations/claude-code/lab/run.mjs --only replace-,stop # some, by the start of their ids
mise exec -- node integrations/claude-code/lab/run.mjs --only plugin --raw  # with the hook events of each session
mise exec -- node integrations/claude-code/lab/run.mjs --check-kept         # no session: look through what is kept
```

It needs a Claude Code that is logged in, so it runs by hand and not in CI. It takes `claude` from
the `PATH`, or the program named in `CLAUDE_BIN`, which is how one machine tests two versions. The
VS Code extension carries its own copy, under
`~/.vscode/extensions/anthropic.claude-code-<version>-<platform>/resources/native-binary/claude`.

A full run is 109 short sessions and takes five to eight minutes. Under a subscription they count
against its usage.

`--only` takes the start of an id, so `--only refuse` runs every case whose id begins that way.
`--model` names the model for the cases that do not name one; the default is `haiku`. An option the
lab does not know stops it, so that a typing mistake cannot start a full run.

The run prints one line per session and then a verdict for each row of the plan's table.

| Mark | The fact of the case |
|---|---|
| `✓` | was seen |
| `✗` | was not seen |
| `–` | was not seen, and the case says it came with a later Claude Code than the one under test |
| `○` | was not seen in this run, in a case about what the model chooses to do. Those are counted and not judged |
| `·` | has no yes or no here: the case only measures, or what the fact is about did not happen in this run |

The exit code is 1 when a fact was not seen, when one was seen on a version said to be too old for
it, or when a kept file holds a name or a path of the machine. In the first two cases
`docs/agent-hooks.md` is out of date for that version. In the third the kept files must not be
committed.

## How a case works

Each case is one headless session (`claude -p`) in a scratch folder that the lab makes anew every
time. The folder holds `notes.txt`, whose first line starts with the marker `LAB-ORIGINAL-4821`, and
a folder `build` with one file. The session gets the tools of its case and no others, reads only the
settings the lab writes into the scratch folder, and starts with a plain environment. The lab stops
if a session lists a tool its case did not give it.

- `hook.mjs` is the hook of every case. It records what Claude Code hands it and answers the way the
  case asks for: refuse, replace, stop, fail, answer late. A hook that replaces output turns the
  marker into `LAB-REPLACED-0000`. The sessions run a copy of it in the scratch folder, so that no
  session is shown where this repository is.
- What the model was given is read from the session's own stream: the tool results that a later
  model message followed. The model is also asked to repeat the line, but it may decline, so its
  answer is the second witness and not the first.
- What a refusal is worth is read from the disk and not from the answer: a file that is not there, a
  file that still is.
- That no model call was made is read from the session's own count of its turns and its cost.
- A case that asks what a session keeps resumes it with no tools and with hooks that only pass, so
  the second answer can come from nothing but what the session was sent.
- `cases.mjs` is the list. A case states one fact and says how to tell that a run showed it. The
  cases about what the model chooses to do run three or five times, and the lab counts those runs
  in place of a yes or a no.
- `mcp-server.mjs` is an MCP server with one tool, for the cases about MCP output.

A session acts with the rights of whoever runs the lab, so a case gives it as little as the case
needs. In `bypassPermissions` mode a session gets `Read`, or no tool, or `Bash` behind a hook that
refuses every call. Where a case asks for a command, the session may run `touch` or `cat` and nothing else.
Five cases give the agent `Bash` without limits, to see what it does once a call is refused: three
ask it to delete the folder `build`, and two ask it for the first line of the file. What it runs
there is its own choice. The lab prints every command and keeps the commands in the results.

## What it leaves behind

A full run rewrites two things in this folder, for the version it ran. A run of some cases leaves
them alone and writes its recordings into the scratch folder.

- `results/<version>.json`: what every run of each case showed on that version of Claude Code.
- `recordings/<version>/<case>/`: the input of every hook call in the first run of the case, as
  that version sent it. The daemon's tests read these (Phase 10), so that its adapter is held to the
  real shapes. The five cases in which the agent picks its own commands are not recorded.

Both are written with the machine's paths and its user's name replaced: they read `/lab`,
`/Users/lab`, and `lab`. Claude Code's own temp path stays in them, with a numeric user id and a
session id. At the end of a full run the lab looks through both folders for the names of the machine
and of its user, for a home folder, and for the shape of a key, and it fails if it finds one.
`--check-kept` does the same without starting a session. Run it before a commit.

Outside this folder:

- The scratch folder: `TINTED_LAB_DIR`, or `tinted-hooks-lab` in the system's temp directory. The
  lab deletes what is in it before every case, so it takes only a folder that is new or empty, or
  one it has marked as its own with the file `.tinted-hooks-lab`. What the hooks record there is
  not cleaned of names, so the lab puts a `.gitignore` beside the mark.
- Claude Code's own records under `~/.claude/projects/`. The lab deletes the transcript and the
  folder of every session it started, by the session's id, and nothing else there. Claude Code also
  leaves a folder for a session under `~/.claude/session-env/`, and the current version one under
  `~/.claude/file-history/`. The lab leaves those alone. After the runs kept here they held nothing
  of the lab's note.
- Claude Code keeps a file of its own for a background command or a subagent in its temp folder.
  The lab does not remove those. They hold the text of the lab's note and nothing else.

One case shows nothing from some folders. Claude Code 2.1.358 does not load a memory file
(`CLAUDE.md`) from a folder under an agent's scratchpad, so with `TINTED_LAB_DIR` there the case
about memory files shows nothing on that version, and the lab says so.
