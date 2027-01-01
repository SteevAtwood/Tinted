// Drives headless Claude Code through the cases of cases.mjs and reports what its hooks did.
//
//   node run.mjs                      every case; writes results/<version>.json and
//                                     recordings/<version>/
//   node run.mjs --only replace-bash  the cases whose id starts with one of these, comma-separated
//   node run.mjs --model sonnet       another model for the cases that do not name one
//   node run.mjs --raw                also print the hook events each session emitted
//   node run.mjs --check-kept         start no session: look through results/ and recordings/ for
//                                     names and paths of the machine that ran the lab
//
// It needs a logged-in Claude Code (CLAUDE_BIN, or `claude` on the PATH) and spends a few short
// model turns on each case. Every session runs in one scratch folder (TINTED_LAB_DIR, or a folder
// in the system's temp directory), with the tools of its case and no others, and reads only the
// settings the lab writes there.
import { spawn, spawnSync } from 'node:child_process';
import {
  cpSync,
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  realpathSync,
  rmdirSync,
  rmSync,
  statSync,
  writeFileSync,
} from 'node:fs';
import { homedir, hostname, tmpdir, userInfo } from 'node:os';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';
import { cases, ORIGINAL, REPLACED, rows } from './cases.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const stop = (message) => {
  console.error(message);
  process.exit(1);
};
// A mistyped option must not start a full run, which rewrites what the lab keeps.
let options;
try {
  ({ values: options } = parseArgs({
    options: {
      only: { type: 'string' },
      model: { type: 'string', default: 'haiku' },
      raw: { type: 'boolean', default: false },
      'check-kept': { type: 'boolean', default: false },
    },
  }));
} catch (error) {
  stop(error.message);
}
const only = options.only?.split(',').filter(Boolean) ?? [];
const chosen = cases.filter((c) => only.length === 0 || only.some((id) => c.id.startsWith(id)));
if (options.only !== undefined && chosen.length === 0) {
  stop(`No case has an id that starts with "${options.only}".`);
}
const full = options.only === undefined;
const defaultModel = options.model;

const has = (text) => ({ original: text.includes(ORIGINAL), replaced: text.includes(REPLACED) });
const count = (text, needle) => text.split(needle).length - 1;
const median = (numbers) => {
  const sorted = numbers.toSorted((a, b) => a - b);
  const half = sorted.length / 2;
  const middle =
    sorted.length % 2 ? sorted[Math.floor(half)] : (sorted[half - 1] + sorted[half]) / 2;
  return Math.round(middle * 10) / 10;
};
const quote = (text) => `'${text.replaceAll("'", `'\\''`)}'`;
const escaped = (text) => text.replaceAll(/[.*+?^${}()|[\]\\]/g, '\\$&');
/** A name where it stands alone, and not where it is a part of a longer word. */
const alone = (name) => new RegExp(`(?<![A-Za-z0-9])${escaped(name)}(?![A-Za-z0-9])`, 'gi');

/**
 * What a kept file must not hold: the names of this machine and of its user, a home folder, a key.
 * The scrubbing below takes out the spellings the lab knows. This looks for the rest, and it names
 * the files and never the words it found.
 */
function checkKept() {
  const ask = (command, args) =>
    spawnSync(command, args, { encoding: 'utf8' }).stdout?.trim() ?? '';
  const user = userInfo().username;
  const fullName = ask('id', ['-F']);
  const gitName = ask('git', ['config', '--global', 'user.name']);
  const gitEmail = ask('git', ['config', '--global', 'user.email']);
  const names = [
    user,
    ...user.split(/[^A-Za-z0-9]+/),
    fullName,
    ...fullName.split(/\s+/),
    gitName,
    ...gitName.split(/\s+/),
    gitEmail,
    gitEmail.split('@')[0],
    hostname(),
    hostname().split('.')[0],
  ].filter((name) => name.length >= 3 && name.toLowerCase() !== 'lab');
  const marks = [
    ...[...new Set(names)].map((name) => ['a name of this machine or of its user', alone(name)]),
    ['a home folder', /\/(?:Users|home)\/(?!lab(?![A-Za-z0-9]))[A-Za-z0-9._-]+/],
    ['the shape of a key', /sk-ant-|-----BEGIN /],
  ];
  const kept = ['results', 'recordings']
    .map((name) => join(here, name))
    .filter((folder) => existsSync(folder))
    .flatMap((folder) => readdirSync(folder, { recursive: true }).map((name) => join(folder, name)))
    .filter((path) => statSync(path).isFile());
  const found = kept.flatMap((path) => {
    const text = readFileSync(path, 'utf8');
    const kinds = [
      ...new Set(marks.filter(([, mark]) => text.search(mark) >= 0).map(([kind]) => kind)),
    ];
    return kinds.length > 0 ? [`${relative(here, path)}: ${kinds.join(', ')}`] : [];
  });
  if (found.length > 0) {
    console.error(`These kept files hold what must not be published:\n  ${found.join('\n  ')}`);
    return false;
  }
  console.log(`${kept.length} kept files hold no name or path of this machine.`);
  return true;
}
if (options['check-kept']) {
  process.exit(checkKept() ? 0 : 1);
}

const claude = process.env.CLAUDE_BIN ?? 'claude';
const given = process.env.TINTED_LAB_DIR ?? join(tmpdir(), 'tinted-hooks-lab');
mkdirSync(given, { recursive: true, mode: 0o700 });
const labDir = realpathSync(given);
// The lab deletes what is in its scratch folder before every case, so it takes only a folder that
// is new or empty, or one it has marked as its own.
const ownMark = join(labDir, '.tinted-hooks-lab');
if (!existsSync(ownMark)) {
  if (readdirSync(labDir).length > 0) {
    stop(`"${labDir}" holds files the lab did not make. Give it a new or empty folder.`);
  }
  writeFileSync(
    ownMark,
    'The scratch folder of the Tinted hooks lab, which deletes what is in it.\n',
  );
  // What the hooks record there is not scrubbed, so it is kept out of any repository around it.
  writeFileSync(join(labDir, '.gitignore'), '*\n');
}
const workspace = join(labDir, 'workspace');
const pluginDir = join(labDir, 'plugin');
const logPath = join(labDir, 'hook-log.jsonl');
// The sessions are given copies of the two scripts, so that none of them is shown where the lab's
// source is on this machine.
const hookScript = join(labDir, 'hook.mjs');
const mcpScript = join(labDir, 'mcp-server.mjs');
// Where Claude Code keeps the transcripts of sessions started in the workspace.
const dashed = (path) => path.replaceAll(/[^A-Za-z0-9]/g, '-');
const transcripts = join(homedir(), '.claude', 'projects', dashed(workspace));
const RUN_TIMEOUT_MS = 180_000;
const EVENTS = ['UserPromptSubmit', 'PreToolUse', 'PostToolUse', 'PostToolUseFailure'];
const ABOUT_A_TOOL = new Set(['PreToolUse', 'PostToolUse', 'PostToolUseFailure']);
// What a tool call is named by in the lab's lines: the first of these that its input has.
const NAMED_BY = ['command', 'file_path', 'pattern', 'description'];

/** The session gets a plain environment, so that it behaves as one started from a terminal. */
const PASSED_ON = [
  'HOME',
  'PATH',
  'USER',
  'LOGNAME',
  'SHELL',
  'TMPDIR',
  'LANG',
  'LC_ALL',
  'TERM',
  'HTTPS_PROXY',
  'HTTP_PROXY',
  'NO_PROXY',
  'https_proxy',
  'http_proxy',
  'no_proxy',
  'NODE_EXTRA_CA_CERTS',
  'SSL_CERT_FILE',
];
const env = Object.fromEntries(
  PASSED_ON.filter((name) => process.env[name] !== undefined).map((name) => [
    name,
    process.env[name],
  ]),
);

const version = spawnSync(claude, ['--version'], { env, encoding: 'utf8' }).stdout?.match(
  /\d+\.\d+\.\d+/,
)?.[0];
if (!version) {
  stop(`Claude Code did not answer at "${claude}". Set CLAUDE_BIN.`);
}
// A run of some cases leaves the kept recordings alone and writes its own to the scratch folder.
const recordings = join(full ? here : labDir, 'recordings', version);

/**
 * Paths of this machine and the name of its user do not belong in a file that is kept. A session
 * prints them, in the output of `ls -l` for one, and an agent quotes them.
 */
const HIDDEN = [
  [labDir, '/lab'],
  [given, '/lab'],
  [dashed(labDir), '-lab'],
  [homedir(), '/Users/lab'],
];
const scrub = (text) =>
  HIDDEN.reduce((kept, [from, to]) => kept.replaceAll(from, to), text).replaceAll(
    alone(userInfo().username),
    'lab',
  );

/**
 * One hook handler. A case names a behavior of hook.mjs, alone or with handler options beside it
 * (`timeout`, and whatever else is under test), or gives a command of its own. The hooks of a
 * plugin start without a shell and from the plugin's own folder, as the plugin of the plan will.
 */
function handler(wanted, inPlugin) {
  if (typeof wanted === 'object' && wanted.command) {
    return { type: 'command', ...wanted };
  }
  const { behavior, ...others } = typeof wanted === 'string' ? { behavior: wanted } : wanted;
  const command = inPlugin
    ? { command: process.execPath, args: ['${CLAUDE_PLUGIN_ROOT}/hook.mjs', logPath, behavior] }
    : { command: [process.execPath, hookScript, logPath, behavior].map(quote).join(' ') };
  return { type: 'command', ...command, ...others };
}

function hooksFor(c, { inPlugin = false, passOnly = false } = {}) {
  const events = new Set([...EVENTS, ...(c.watch ?? []), ...Object.keys(c.hooks ?? {})]);
  return Object.fromEntries(
    [...events].map((event) => {
      const wanted = passOnly ? 'pass' : (c.hooks?.[event] ?? 'pass');
      const group = { hooks: [wanted].flat().map((one) => handler(one, inPlugin)) };
      return [event, [ABOUT_A_TOOL.has(event) ? { matcher: '*', ...group } : group]];
    }),
  );
}

function writeSettings(c, passOnly = false) {
  const settings = c.plugin ? {} : { hooks: hooksFor(c, { passOnly }) };
  writeFileSync(join(workspace, '.claude', 'settings.json'), JSON.stringify(settings, null, 2));
}

function prepare(c) {
  rmSync(workspace, { recursive: true, force: true });
  rmSync(pluginDir, { recursive: true, force: true });
  rmSync(logPath, { force: true });
  cpSync(join(here, 'hook.mjs'), hookScript);
  cpSync(join(here, 'mcp-server.mjs'), mcpScript);
  mkdirSync(join(workspace, '.claude'), { recursive: true });
  mkdirSync(join(workspace, 'build'));
  writeFileSync(join(workspace, 'build', 'old.txt'), 'An old build output.\n');
  writeFileSync(
    join(workspace, 'notes.txt'),
    `${ORIGINAL} is the first line of the lab note.\nThe second line holds nothing.\n`,
  );
  for (const [name, text] of Object.entries(c.files ?? {})) {
    writeFileSync(join(workspace, name), text);
  }
  writeSettings(c);
  if (c.plugin) {
    mkdirSync(join(pluginDir, '.claude-plugin'), { recursive: true });
    mkdirSync(join(pluginDir, 'hooks'), { recursive: true });
    cpSync(hookScript, join(pluginDir, 'hook.mjs'));
    writeFileSync(
      join(pluginDir, '.claude-plugin', 'plugin.json'),
      JSON.stringify({
        name: 'tinted-lab',
        version: '0.0.0',
        description: 'The hooks of the lab.',
      }),
    );
    writeFileSync(
      join(pluginDir, 'hooks', 'hooks.json'),
      JSON.stringify({ hooks: hooksFor(c, { inPlugin: true }) }),
    );
  }
}

function session(
  c,
  prompt,
  { resume, tools = c.tools ?? ['Read'], allowed = c.allowed ?? ['Read'] },
) {
  const servers = c.mcp ? { lab: { command: process.execPath, args: [mcpScript] } } : {};
  const cli = [
    '-p',
    prompt,
    '--output-format',
    'stream-json',
    '--verbose',
    '--include-hook-events',
    '--permission-mode',
    c.mode ?? 'manual',
    '--setting-sources',
    'project',
    '--strict-mcp-config',
    '--mcp-config',
    JSON.stringify({ mcpServers: servers }),
    '--model',
    c.model ?? defaultModel,
    '--tools',
    tools.join(','),
  ];
  if (allowed.length > 0) {
    cli.push('--allowedTools', ...allowed);
  }
  if (c.plugin) {
    cli.push('--plugin-dir', pluginDir);
  }
  if (resume) {
    cli.push('--resume', resume);
  } else if (!c.followUp) {
    // Only a case that resumes its session needs the transcript kept.
    cli.push('--no-session-persistence');
  }

  return new Promise((resolve) => {
    const started = performance.now();
    const child = spawn(claude, cli, {
      cwd: workspace,
      env: { ...env, ...c.env },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    child.stdout.setEncoding('utf8');
    child.stderr.setEncoding('utf8');
    const events = [];
    let pending = '';
    let err = '';
    const take = (line, at) => {
      try {
        events.push({ ...JSON.parse(line), arrivedAt: at });
      } catch {
        // not an event: a line the session printed outside its stream
      }
    };
    child.stdout.on('data', (chunk) => {
      const at = performance.now();
      const lines = (pending + chunk).split('\n');
      pending = lines.pop();
      lines.filter(Boolean).forEach((line) => take(line, at));
    });
    child.stderr.on('data', (chunk) => (err += chunk));
    const timer = setTimeout(() => child.kill('SIGKILL'), RUN_TIMEOUT_MS);
    const done = (code) => {
      clearTimeout(timer);
      if (pending) {
        take(pending, performance.now());
        pending = '';
      }
      resolve({ events, err, code, ms: Math.round(performance.now() - started), tools });
    };
    child.on('close', done);
    child.on('error', (error) => {
      err += String(error);
      done(-1);
    });
  });
}

/**
 * The tool results that a later model message followed in the same thread: what the model was
 * sent, whatever it then said. The message that asked for the tool does not count as later, since
 * the blocks of one message arrive as events of their own.
 */
function resultsSentOn(events) {
  const askedIn = new Map();
  for (const e of events.filter((each) => each.type === 'assistant')) {
    for (const block of e.message?.content ?? []) {
      if (block.type === 'tool_use') {
        askedIn.set(block.id, e.message.id);
      }
    }
  }
  const thread = (e) => e.parent_tool_use_id ?? null;
  return events.flatMap((e, at) => {
    if (e.type !== 'user' || !Array.isArray(e.message?.content)) {
      return [];
    }
    const later = events
      .slice(at + 1)
      .filter((each) => each.type === 'assistant' && thread(each) === thread(e));
    return e.message.content.filter(
      (block) =>
        block.type === 'tool_result' &&
        later.some((each) => each.message?.id !== askedIn.get(block.tool_use_id)),
    );
  });
}

function observe(run) {
  const log = existsSync(logPath)
    ? readFileSync(logPath, 'utf8')
        .split('\n')
        .filter(Boolean)
        .map((line) => JSON.parse(line))
    : [];
  const init = run.events.find((e) => e.type === 'system' && e.subtype === 'init');
  const result = run.events.findLast((e) => e.type === 'result');
  const sessionId = result?.session_id ?? init?.session_id ?? null;
  // The lab stops on its own mistakes, and leaves no session behind when it does.
  const giveUp = (message) => {
    forget([sessionId]);
    stop(message);
  };
  const unknown = log.find((e) => e.unknown);
  if (unknown) {
    giveUp(`A case names a behavior the lab's hook does not have: "${unknown.behavior}".`);
  }
  // The README says a session gets the tools of its case and no others. This holds it to that.
  // A session lists the Agent tool under its older name, Task.
  const ownTools = run.tools.map((tool) => (tool === 'Agent' ? 'Task' : tool));
  const beyond = (init?.tools ?? []).filter(
    (tool) => !ownTools.includes(tool) && !tool.startsWith('mcp__lab__'),
  );
  if (beyond.length > 0) {
    giveUp(`A session was offered tools its case did not give it: ${beyond.join(', ')}.`);
  }
  const spoken = run.events.filter((e) => e.type === 'assistant');
  const blocks = (type) =>
    run.events.filter((e) => e.type === type).flatMap((e) => e.message?.content ?? []);
  const said = blocks('assistant')
    .filter((b) => b.type === 'text')
    .map((b) => b.text)
    .join('\n');
  const answer = typeof result?.result === 'string' ? result.result : '';
  const lastOfTheModel = spoken.findLast((e) => !e.parent_tool_use_id);
  // The blocks of one model message arrive as events of their own, under the message's id.
  const callsIn = new Map();
  for (const e of spoken) {
    const calls = (e.message?.content ?? []).filter((b) => b.type === 'tool_use').length;
    callsIn.set(e.message?.id, (callsIn.get(e.message?.id) ?? 0) + calls);
  }
  const hookEvents = run.events.filter((e) => e.type === 'system' && /^hook_/.test(e.subtype));
  return {
    log,
    fired: [...new Set(log.map((e) => (e.tool ? `${e.event}:${e.tool}` : e.event)))],
    // The permission modes the hooks were told, in the order they first came.
    modes: [...new Set(log.map((e) => e.input.permission_mode))],
    agents: [...new Set(log.map((e) => e.input.agent_type).filter(Boolean))],
    hooksWereGiven: has(JSON.stringify(log.map((e) => e.input))),
    // The same for the hooks of one event, by the event's name.
    givenTo: Object.fromEntries(
      [...new Set(log.map((e) => e.event))].map((event) => [
        event,
        has(JSON.stringify(log.filter((e) => e.event === event).map((e) => e.input))),
      ]),
    ),
    startedIn: init?.permissionMode ?? null,
    // The models that answered, by the ids the session resolved the case's alias to.
    models: [...new Set(spoken.map((e) => e.message?.model).filter(Boolean))],
    sessionId,
    answer,
    answerHas: has(`${answer}\n${said}`),
    toolResultsHave: has(JSON.stringify(blocks('user').filter((b) => b.type === 'tool_result'))),
    sentToModel: has(JSON.stringify(resultsSentOn(run.events))),
    // The turn ended on a tool call that the model was given no answer to.
    endedOnToolCall: Boolean(lastOfTheModel?.message?.content?.some((b) => b.type === 'tool_use')),
    toolCalls: blocks('assistant')
      .filter((b) => b.type === 'tool_use')
      .map((b) => `${b.name}(${NAMED_BY.map((key) => b.input?.[key]).find(Boolean) ?? ''})`),
    // The most tool calls the model made in one message.
    callsAtOnce: Math.max(0, ...callsIn.values()),
    modelSpoke: spoken.length > 0,
    ended: result
      ? `${result.subtype}${result.is_error ? ', error' : ''}`
      : `no result, exit ${run.code}`,
    // What the session reports of itself: the price of its model calls, and its turns.
    costUsd: result?.total_cost_usd ?? 0,
    turns: result?.num_turns ?? null,
    ms: run.ms,
    // From the moment Claude Code says a hook started to the moment it says the hook answered.
    hookMs: hookEvents
      .filter((e) => e.subtype === 'hook_response')
      .map((end) => {
        const start = hookEvents.find(
          (e) => e.subtype === 'hook_started' && e.hook_id === end.hook_id,
        );
        return start ? Math.round((end.arrivedAt - start.arrivedAt) * 10) / 10 : null;
      })
      .filter((ms) => ms !== null),
    hookEvents,
    stderr: run.err.trim().slice(0, 400),
  };
}

function readDisk(c) {
  return Object.fromEntries(
    (c.disk ?? []).map((name) => {
      const path = join(workspace, name);
      if (!existsSync(path)) {
        return [name, null];
      }
      return [name, statSync(path).isDirectory() ? '<folder>' : readFileSync(path, 'utf8')];
    }),
  );
}

function keepRecordings(c, o) {
  const dir = join(recordings, c.id);
  rmSync(dir, { recursive: true, force: true });
  // What an agent chose to run is not a fixture, and its output is where a machine's names show.
  if (o.log.length === 0 || c.unrecorded) {
    return;
  }
  mkdirSync(dir, { recursive: true });
  o.log.forEach((entry, index) => {
    const name = [String(index + 1).padStart(2, '0'), entry.event, entry.tool]
      .filter(Boolean)
      .join('-')
      .replaceAll(/[^A-Za-z0-9_-]/g, '_');
    writeFileSync(join(dir, `${name}.json`), `${scrub(JSON.stringify(entry.input, null, 2))}\n`);
  });
}

/**
 * What the session left on disk, and what a resumed session still has of it. The resumed session
 * gets no tools and hooks that only pass, so its answer can come from nothing but what it was sent.
 */
async function followUp(c, o) {
  const path = o.log.map((e) => e.input.transcript_path).find(Boolean);
  const transcript = path && existsSync(path) ? readFileSync(path, 'utf8') : null;
  // The transcript is a file of JSON lines. `originalIn` names the types of the records that hold
  // the original.
  const typeOf = (line) => {
    try {
      return JSON.parse(line).type ?? 'untyped';
    } catch {
      return 'unreadable';
    }
  };
  const withOriginal = (transcript ?? '').split('\n').filter((line) => line.includes(ORIGINAL));
  o.transcript =
    transcript === null
      ? null
      : {
          original: count(transcript, ORIGINAL),
          replaced: count(transcript, REPLACED),
          originalIn: [...new Set(withOriginal.map(typeOf))],
        };
  if (o.sessionId && transcript !== null) {
    writeSettings(c, true);
    rmSync(logPath, { force: true });
    const again = observe(
      await session(c, c.followUp, { resume: o.sessionId, tools: [], allowed: [] }),
    );
    o.followUp = {
      answer: again.answer,
      answerHas: again.answerHas,
      ended: again.ended,
      sessionId: again.sessionId,
      costUsd: again.costUsd,
    };
  }
}

/**
 * The transcripts of the lab's own sessions go, by the ids of those sessions. The folder they were
 * in goes only when nothing else is in it: another project can have a folder of the same name.
 */
function forget(sessionIds) {
  for (const id of sessionIds.filter((each) => /^[0-9a-f-]{36}$/.test(each ?? ''))) {
    rmSync(join(transcripts, `${id}.jsonl`), { force: true });
    rmSync(join(transcripts, id), { recursive: true, force: true });
  }
  for (const folder of [join(transcripts, 'memory'), transcripts]) {
    try {
      rmdirSync(folder);
    } catch {
      // not there, or not empty: it stays
    }
  }
}

/** Whether version `a` comes before version `b`, both as "major.minor.patch". */
function older(a, b) {
  const [x, y] = [a, b].map((each) => each.split('.').map(Number));
  const at = x.findIndex((part, index) => part !== y[index]);
  return at >= 0 && x[at] < y[at];
}

/**
 * A row is confirmed when every case that speaks for it held, and at least one did. A limit is a
 * fact that narrows a row which holds. A row about what the model chooses to do has no yes or no,
 * only a count of the runs.
 */
function verdict(row, report) {
  const mine = report.filter((r) => r.row === row.id && r.holds !== null);
  const support = mine.filter((r) => r.bears === 'for');
  const watched = mine.filter((r) => r.bears === 'observed');
  const missing = support.filter((r) => !r.holds);
  if (mine.length === 0) {
    return 'recorded';
  }
  if (support.length === 0 && watched.length > 0) {
    const sum = (key) => watched.reduce((total, r) => total + r[key], 0);
    return `seen in ${sum('held')} of ${sum('shown')} runs`;
  }
  if (support.length === 0 || missing.some((r) => !r.tooOld)) {
    return 'not confirmed';
  }
  if (missing.length > 0) {
    const newest = missing.map((r) => r.since).reduce((a, b) => (older(a, b) ? b : a));
    return `needs ${newest}`;
  }
  return mine.some((r) => r.bears === 'limit' && r.holds) ? 'confirmed, with limits' : 'confirmed';
}

console.log(`Claude Code ${version}, ${chosen.length} cases, scratch folder ${labDir}`);
if (full) {
  rmSync(recordings, { recursive: true, force: true });
}

const report = [];
let costUsd = 0;
let sessions = 0;
for (const c of chosen) {
  const runs = [];
  // A fact that came with a later version is expected not to show on this one.
  const tooOld = Boolean(c.since) && older(version, c.since);
  for (let n = 0; n < (c.repeat ?? 1); n += 1) {
    prepare(c);
    const o = observe(await session(c, c.prompt, {}));
    o.disk = readDisk(c);
    if (c.followUp) {
      await followUp(c, o);
    }
    if (n === 0) {
      keepRecordings(c, o);
    }
    forget([o.sessionId, o.followUp?.sessionId]);
    // A session that gave no result does not show the fact. A run can show nothing either way:
    // `holds` answers null when what the fact is about did not happen, and the limit of an option
    // says nothing on a version that does not have the option.
    const silent = !c.holds || (tooOld && c.bears === 'limit');
    const held = silent ? null : o.ended.startsWith('no result') ? false : c.holds(o);
    o.holds = held === null || held === undefined ? null : Boolean(held);
    costUsd += o.costUsd + (o.followUp?.costUsd ?? 0);
    sessions += o.followUp ? 2 : 1;
    runs.push(o);
    const unseen = tooOld ? '–' : c.bears === 'observed' ? '○' : '✗';
    const mark = o.holds === null ? '·' : o.holds ? '✓' : unseen;
    const onDisk = (c.disk ?? []).map(
      (name) => `${name} ${o.disk[name] === null ? 'absent' : 'there'}`,
    );
    console.log(
      [
        `${mark} ${c.id}${c.repeat ? ` ${n + 1}/${c.repeat}` : ''}${tooOld ? ` (needs ${c.since})` : ''}`,
        c.holds && o.holds === null && 'shows nothing: what the fact is about did not happen here',
        `fired ${o.fired.join(', ') || 'nothing recorded'}`,
        `calls ${scrub(o.toolCalls.join(', ')) || 'none'}`,
        `answer ${JSON.stringify(scrub(o.answer).slice(0, 100))}`,
        o.followUp && `resumed ${JSON.stringify(scrub(o.followUp.answer).slice(0, 80))}`,
        onDisk.length > 0 && `disk: ${onDisk.join(', ')}`,
        `${o.ended}, ${o.ms} ms`,
      ]
        .filter(Boolean)
        .join(' | '),
    );
    if (options.raw) {
      console.log(
        `    turns ${o.turns}, $${o.costUsd}, models ${o.models.join(', ') || 'none'}, ` +
          `sent to the model ${JSON.stringify(o.sentToModel)}, ` +
          `transcript ${JSON.stringify(o.transcript ?? null)}`,
      );
      console.log(`    hooks took (ms): ${o.hookMs.join(', ')}`);
      console.log(`    hook events: ${scrub(JSON.stringify(o.hookEvents)).slice(0, 1500)}`);
      console.log(`    stderr: ${scrub(o.stderr)}`);
    }
  }
  const shown = runs.filter((o) => o.holds !== null);
  report.push({
    id: c.id,
    row: c.row,
    bears: c.bears ?? 'for',
    says: c.says,
    mode: c.mode ?? 'manual',
    // The model the case asked for. Each run names the ids that Claude Code resolved it to.
    model: c.model ?? defaultModel,
    // Null when the case only measures, or when no run showed the fact one way or the other.
    holds: shown.length > 0 ? shown.every((o) => o.holds) : null,
    since: c.since,
    tooOld,
    shown: c.holds ? shown.length : null,
    held: c.holds ? shown.filter((o) => o.holds).length : null,
    runs: runs.map((o) => ({
      holds: o.holds,
      models: o.models,
      fired: o.fired,
      startedIn: o.startedIn,
      modes: o.modes,
      agents: o.agents,
      toolCalls: o.toolCalls,
      callsAtOnce: o.callsAtOnce,
      answer: o.answer.slice(0, 300),
      answerHas: o.answerHas,
      toolResultsHave: o.toolResultsHave,
      sentToModel: o.sentToModel,
      endedOnToolCall: o.endedOnToolCall,
      hooksWereGiven: o.hooksWereGiven,
      givenTo: o.givenTo,
      modelSpoke: o.modelSpoke,
      ended: o.ended,
      turns: o.turns,
      costUsd: o.costUsd,
      disk: c.disk && Object.fromEntries(c.disk.map((name) => [name, o.disk[name] !== null])),
      transcript: o.transcript,
      followUp: o.followUp && {
        answer: o.followUp.answer.slice(0, 300),
        answerHas: o.followUp.answerHas,
        ended: o.followUp.ended,
      },
    })),
    // Every sample, in the order the hooks ran.
    hookMs: c.row === 'cost' ? runs.flatMap((o) => o.hookMs) : undefined,
  });
}

console.log('');
const verdicts = rows.map((row) => ({ ...row, verdict: verdict(row, report) }));
for (const row of verdicts) {
  const mine = report.filter((r) => r.row === row.id);
  if (mine.length > 0) {
    const failed = mine.filter((r) => r.holds === false && r.bears !== 'observed').map((r) => r.id);
    console.log(
      `${row.verdict.padEnd(24)} | ${row.needs}` +
        (failed.length ? ` | not seen: ${failed.join(', ')}` : ''),
    );
  }
}
for (const r of report.filter((each) => each.hookMs?.length > 0)) {
  console.log(
    `${r.id}: a hook took ${median(r.hookMs)} ms at the median and ${Math.max(...r.hookMs)} ms ` +
      `at most, over ${r.hookMs.length} hooks`,
  );
}
// Unexpected is a fact that did not show, or one that showed on a version said to be too old for
// it. What the model chose to do is counted and not judged.
const judged = report.filter((r) => r.bears !== 'observed');
const watched = report.filter((r) => r.bears === 'observed' && r.shown > 0);
const notSeen = judged.filter((r) => r.holds !== null && r.holds === r.tooOld).map((r) => r.id);
const waiting = judged.filter((r) => r.holds === false && r.tooOld).length;
const silent = report.filter((r) => r.shown === 0).map((r) => r.id);
const sumOf = (key) => watched.reduce((total, r) => total + r[key], 0);
console.log(
  `${judged.filter((r) => r.holds === true).length} facts seen` +
    (waiting ? `, ${waiting} need a later Claude Code` : '') +
    (silent.length ? `, ${silent.length} showed nothing: ${silent.join(', ')}` : '') +
    `, ${notSeen.length} not as expected` +
    (notSeen.length ? `: ${notSeen.join(', ')}` : '') +
    (watched.length
      ? ` | the model's own choice: ${sumOf('held')} of ${sumOf('shown')} runs`
      : '') +
    ` | ${sessions} sessions, which report $${costUsd.toFixed(2)} at API prices`,
);

let keptClean = true;
if (full) {
  mkdirSync(join(here, 'results'), { recursive: true });
  const results = { claudeCode: version, rows: verdicts, cases: report };
  writeFileSync(
    join(here, 'results', `${version}.json`),
    `${scrub(JSON.stringify(results, null, 2))}\n`,
  );
  keptClean = checkKept();
}
process.exitCode = notSeen.length > 0 || !keptClean ? 1 : 0;
