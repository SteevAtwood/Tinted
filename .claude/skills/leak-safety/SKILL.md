---
name: leak-safety
description: "Use when code logs, throws, formats, serializes, emits events or IPC, writes audit or temp files, prints CLI output, or tests anything that touches input text or secret values in Tinted."
---

# Leak safety

Tinted exists to keep secrets from leaving the machine. A tool that copies the secret into its own logs has failed at its only job. This is the first hard rule in `CLAUDE.md`, and it applies to core, CLI, daemon, Electron main, preload, renderer, tests, and docs.

## What counts as sensitive

Treat all of these as **sensitive content**:

- the raw input text (`GuardInput.text`, clipboard text, request bodies);
- any secret value or secret group;
- `redactedText`, because it is still the user's text with only the secrets replaced;
- fixture and canary secrets inside tests, so the leak tests stay meaningful;
- the salt and the daemon token;
- unsalted hashes of clipboard text (a SHA-256 of a short password is a verifier that can be brute-forced).

Only **metadata** may leave the engine boundary: ruleId, category, severity, offsets, length, fingerprint (HMAC), source, action, duration, counters. `docs/IMPLEMENTATION_PLAN.md` §2 rule 3 is the authority.

The one intended exit is `redactedText` returned to the Electron main process for `REDACT`, and `tinted scan --redact` printing it to stdout because the user asked for it. Nothing else carries content.

## Channels and their safe form

| Channel | How it leaks | Safe form |
| --- | --- | --- |
| Logs (any level) | `log.debug("input={}", text)`, logging a whole object | Log metadata fields by name. Debug level counts. |
| Exception messages and causes | `new IllegalArgumentException("bad: " + value)`, wrapped parser errors | Fixed message plus an error code. Keep content out of `getMessage()` and out of `cause` chains that get logged. |
| `toString()` | Records print every component; `Optional<String>` prints its value | Override `toString` on every record that holds content, or hold content in `SensitiveText` (below). |
| Jackson errors | Parse and mapping exceptions can quote the input or the offending value | Disable `StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION` (verify the default for the pinned Jackson), catch at the HTTP boundary, map to a fixed error body. |
| HTTP error bodies | Echoing the request, partial body on `413` | Fixed JSON error: `{ "error": "payload_too_large" }`. |
| SSE and audit JSONL | Serializing `Finding` or `Decision` directly | Build `AuditEvent` field by field from metadata. Never serialize a type that has a content field. |
| Policy validation | Echoing a bad allowlist regex | Report JSON path and problem only. Allowlist regexes may be sensitive (§11). |
| IPC main to renderer | Spreading `{ ...decision }` | An explicit DTO with picked keys. The renderer never sees text or `redactedText`. |
| Renderer DOM and devtools | Text rendered into the feed | Only rule names, counts, source, placeholders. |
| CLI output and errors | Printing the match in the findings table | Table of ruleId, severity, line:col, length, fingerprint. Errors to stderr without content. |
| Crash reports | Minidumps contain heap memory | No upload. If `crashReporter` is ever enabled, local only, and say so in the threat model. |
| Temp files | Writing input to disk to "process it" | Process in memory. If a file is unavoidable: `0600`, app-support dir, deleted in `finally`. |
| Undo buffer | Original clipboard kept for 30 s (DESIGN.md §5) | Main process only, single reference, dropped on timer. Conflicts with §8 "do not keep raw clipboard text after the check"; surface the conflict, do not pick silently. |
| OS clipboard history | Clipboard managers record the secret before Tinted cleans it | Unavoidable race, document it (§11). When restoring an original on Undo, consider the nspasteboard.org concealed/transient markers; verify Electron can write them alongside text. |
| Test output | AssertJ and Vitest print actual values on failure | See [tests.md](tests.md). |

## Patterns

**SensitiveText wrapper (Java).** Content-bearing fields use a type whose `toString` is fixed. It does not implement `CharSequence`, because that contract requires `toString` to return the characters.

```java
public final class SensitiveText {
    private final String value;
    public SensitiveText(String value) { this.value = Objects.requireNonNull(value); }
    public String reveal() { return value; }                // the only way to read it; grep for callers
    public int length() { return value.length(); }
    @Override public String toString() { return "SensitiveText[length=" + value.length() + "]"; }
}
```

If records keep `String text` instead (the §5 sketch does), each such record overrides `toString`:

```java
public record GuardInput(String text, Source source, String policyId) {
    @Override public String toString() {
        return "GuardInput[length=" + text.length() + ", source=" + source + ", policyId=" + policyId + "]";
    }
}
```

**Central error mapping.** One place at the HTTP boundary (and one in the CLI) converts exceptions into fixed codes. Log the exception class and the code. Do not log `getMessage()` of parser, mapper, or regex exceptions that saw input.

**Metadata DTOs (TypeScript).** Build what crosses IPC by picking keys:

```ts
function toFeedEvent(d: CheckResult, source: "clipboard"): FeedEvent {
  return {
    action: d.action,
    source,
    findings: d.findings.map((f) => ({
      ruleId: f.ruleId, category: f.category, severity: f.severity, fingerprint: f.fingerprint,
    })),
  };
}
```

**Short lifetimes.** Java `String` is immutable and JavaScript strings cannot be zeroed, so "zeroed" (DESIGN.md §5) is not achievable for strings. Keep one reference, drop it as soon as the check or Undo window ends, never cache inputs in static or module-level collections, and state the limit plainly in `docs/threat-model.md`.

## Hard guardrails

- Never log, print, throw, emit, or persist sensitive content through any channel above. Emit metadata instead.
- Never add a `toString`, `JSON.stringify`, or serializer path for a type that holds content without a test proving it is safe.
- Never write tests or fixtures to real user directories (`~/Library/...`). Inject the base directory so tests use `@TempDir` or a temp folder, and the grep test can read everything that was written.
- Never put a real secret into an issue, commit message, PR, or doc. Describe the format or use a fixture value.

## Before you finish

1. Search the diff for new log calls, exception constructors, `toString`, `console.*`, `JSON.stringify`, IPC `send`/`invoke`, and file writes. Each one emits metadata only.
2. New records or DTOs are covered by the toString and payload tests in [tests.md](tests.md).
3. If you changed a channel's behaviour, the Phase 3 grep test still runs over it.
