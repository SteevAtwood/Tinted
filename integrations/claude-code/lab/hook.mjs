// The lab's hook. It records what Claude Code sends to a hook and answers the way the case under
// test asks for. It knows nothing about secrets: the "secret" of the lab is a marker string.
//
// As a hook command: node hook.mjs <log.jsonl> <behavior>[:<option>]
import { appendFileSync, readFileSync } from 'node:fs';

const ORIGINAL = 'LAB-ORIGINAL-4821';
const REPLACED = 'LAB-REPLACED-0000';

const [logPath, spec = 'pass'] = process.argv.slice(2);
const [behavior, option = ''] = spec.split(/:(.*)/s);
const input = JSON.parse(readFileSync(0, 'utf8'));
const event = input.hook_event_name;

/** The same value with the marker replaced in every string, and the shape kept. */
function replaced(value) {
  if (typeof value === 'string') {
    return value.replaceAll(ORIGINAL, REPLACED);
  }
  if (Array.isArray(value)) {
    return value.map(replaced);
  }
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, replaced(item)]));
  }
  return value;
}

const deny = (reason) => ({
  hookSpecificOutput: {
    hookEventName: 'PreToolUse',
    permissionDecision: 'deny',
    permissionDecisionReason: reason,
  },
});
const replace = (field, value = replaced(input.tool_response)) => ({
  hookSpecificOutput: { hookEventName: 'PostToolUse', [field]: value },
});
const stop = { continue: false, stopReason: 'Stopped by the lab hook.' };
/** For the behaviors that act on one Bash command: the option is "<pattern>=<reason>". */
const commandMatches = () => {
  const [pattern, reason] = option.split(/=(.*)/s);
  const hit = input.tool_name === 'Bash' && new RegExp(pattern).test(input.tool_input?.command);
  return hit ? reason : null;
};

let output = null;
let exitCode = 0;
let sleepMs = 0;
let unknown = false;
switch (behavior) {
  case 'pass':
    break;
  case 'deny':
    output = deny('Refused by the lab hook.');
    break;
  // Refuses one tool and lets the others through. The option is "<tool>=<reason>".
  case 'deny-tool': {
    const [tool, reason] = option.split(/=(.*)/s);
    if (input.tool_name === tool) {
      output = deny(reason);
    }
    break;
  }
  // The same, only where the hook runs in the session itself and not inside a subagent.
  case 'deny-tool-in-parent': {
    const [tool, reason] = option.split(/=(.*)/s);
    if (input.tool_name === tool && !input.agent_type) {
      output = deny(reason);
    }
    break;
  }
  // Refuses the Bash commands that match, and lets everything else through.
  case 'deny-command': {
    const reason = commandMatches();
    if (reason !== null) {
      output = deny(reason);
    }
    break;
  }
  // The same, and ends the turn.
  case 'stop-command': {
    const reason = commandMatches();
    if (reason !== null) {
      output = { ...stop, ...deny(reason) };
    }
    break;
  }
  // Exit code 2 is the answer without JSON: before a tool it refuses the call.
  case 'exit2':
    process.stderr.write('Refused by the lab hook.\n');
    exitCode = 2;
    break;
  // After a failed command there is no tool_response, and the text is in `error`. The hooks
  // reference gives PostToolUseFailure no field to replace it with, so this offers the one of
  // PostToolUse, to see whether it is taken.
  case 'replace':
    output =
      event === 'PostToolUseFailure'
        ? {
            hookSpecificOutput: {
              hookEventName: event,
              updatedToolOutput: replaced(input.error),
            },
          }
        : replace('updatedToolOutput');
    break;
  case 'replace-mcp':
    output = replace('updatedMCPToolOutput');
    break;
  // A replacement that is a plain string, whatever the shape of the tool's own output.
  case 'replace-wrong-shape':
    output = replace('updatedToolOutput', `${REPLACED} is what the lab hook put in place.`);
    break;
  // What a second hook does when it hands the output back as it received it. The option is the
  // milliseconds it waits first, so that it answers after the other hook.
  case 'identity':
    sleepMs = Number(option);
    output = replace('updatedToolOutput', input.tool_response);
    break;
  case 'block-after':
    output = { decision: 'block', reason: 'Blocked by the lab hook.' };
    break;
  case 'stop':
    output = { ...stop };
    if (event === 'PreToolUse') {
      Object.assign(output, deny('Refused by the lab hook, which also ends the turn.'));
    } else if (event === 'PostToolUse') {
      Object.assign(output, replace('updatedToolOutput'));
    }
    break;
  // Ends the turn and leaves the call or its output as it is.
  case 'stop-only':
    output = { ...stop };
    break;
  // The same, only where the hook runs inside a subagent.
  case 'stop-in-subagent':
    if (input.agent_type) {
      output = { ...stop };
    }
    break;
  case 'block-prompt':
    output = {
      decision: 'block',
      reason: 'Blocked by the lab hook.',
      hookSpecificOutput: { hookEventName: 'UserPromptSubmit', suppressOriginalPrompt: true },
    };
    break;
  // The same without the field that keeps the prompt out of the message about the block.
  case 'block-prompt-shown':
    output = { decision: 'block', reason: 'Blocked by the lab hook.' };
    break;
  // Blocks only a prompt that holds the marker: the report of a subagent, for one, where it comes
  // back to the session as a prompt.
  case 'block-marked-prompt':
    if (JSON.stringify(input.prompt ?? '').includes(ORIGINAL)) {
      output = {
        decision: 'block',
        reason: 'Blocked by the lab hook.',
        hookSpecificOutput: { hookEventName: 'UserPromptSubmit', suppressOriginalPrompt: true },
      };
    }
    break;
  // What a hook does when it breaks: the answer it meant to give is never printed.
  case 'fail':
    process.stderr.write('The lab hook failed on purpose.\n');
    exitCode = 1;
    break;
  // Answers after the option's milliseconds: to outlast the handler's timeout, or, after a tool,
  // to give its replacement later than another hook gives its own.
  case 'slow':
    sleepMs = Number(option);
    if (event === 'PostToolUse') {
      output = replace('updatedToolOutput');
    }
    break;
  // A misspelled behavior would act as `fail` and pass for one. The driver stops on this mark.
  default:
    unknown = true;
    process.stderr.write(`The lab hook does not know the behavior "${behavior}".\n`);
    exitCode = 1;
}

// Recorded before the hook waits or answers, so that a slow or failing one still leaves its trace.
// `at` is when: the driver tells from it whether a tool ran before a slow hook had answered.
const record = { at: Date.now(), behavior, unknown, event, tool: input.tool_name ?? null, input };
appendFileSync(logPath, `${JSON.stringify(record)}\n`);
if (sleepMs > 0) {
  Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, sleepMs);
}
if (output) {
  process.stdout.write(JSON.stringify(output));
}
process.exitCode = exitCode;
