---
name: java-best-practices
description: "Use when writing or reviewing Tinted core Java code: models, detectors, policy loading, redaction, CLI, Maven modules, JUnit tests, or JMH benchmarks."
---

# Java best practices for the Tinted core

The core is a Java 21 Maven build under `core/` with four modules: `core-engine` (pure library), `core-daemon` (HTTP API), `core-cli`, and `core-bench` (JMH). Read `CLAUDE.md`, the core design rules in `docs/IMPLEMENTATION_PLAN.md` §2, and the contracts in §5 before changing core code. Check the pinned versions in `core/pom.xml` before using any library API.

Branch references:

- Read [testing.md](testing.md) when writing or reviewing tests, fixtures wiring, leak tests, or daemon integration tests.
- Read [jmh.md](jmh.md) when writing, running, or reporting benchmarks.
- Read [maven.md](maven.md) when changing a `pom.xml`, adding a dependency or plugin, or packaging jars.
- Use the `local-daemon-security` skill for anything in the daemon's HTTP API, token, `daemon.json`, SSE, or audit log.
- Use the `leak-safety` skill whenever code touches logging, exceptions, `toString`, events, or test output.

## Models

- Use records for models (`GuardInput`, `Finding`, `Decision`, `AuditEvent`). Keep them in `dev.tinted.engine.model`.
- A record's generated `toString` prints every component. Any record holding input text, a secret, a redacted text, a token, or a salt must override `toString` with metadata only. `GuardInput` and `Decision` always need this.
- Validate in the compact constructor and keep messages free of content: `if (start < 0 || end < start) throw new IllegalArgumentException("invalid span for rule " + ruleId);`
- Copy collections on the way in: `findings = List.copyOf(findings);`
- Use enums for closed sets (`Source`, `Severity`, `Action`). Use sealed interfaces with record implementations for closed result shapes, and switch over them with pattern matching so the compiler checks exhaustiveness.

```java
public record GuardInput(String text, Source source, String policyId) {
  public GuardInput {
    Objects.requireNonNull(text, "text");
    Objects.requireNonNull(source, "source");
  }

  @Override
  public String toString() {
    return "GuardInput[source=" + source + ", policyId=" + policyId + ", length=" + text.length() + "]";
  }
}
```

## Plain Java only

Write plain JDK code plus the libraries in the plan: RE2/J, Jackson, JUnit 5, AssertJ, JMH. No Lombok, no Spring, no DI container, no reflection-heavy frameworks. A new dependency needs a named requirement and an exact pinned version (see [maven.md](maven.md)).

## Regular expressions

Use RE2/J (`com.google.re2j.Pattern`, `com.google.re2j.Matcher`) for every detection rule and every allowlist regex, including regexes read from policy files. RE2/J runs in linear time, so a hostile or sloppy pattern cannot cause ReDoS.

- RE2/J has no backreferences, lookahead, or lookbehind. A rule that needs them is skipped and reported, never rewritten to `java.util.regex`.
- `String.matches`, `String.split`, `replaceAll`, and `replaceFirst` use `java.util.regex` internally. Keep them out of detection, policy, and redaction code.
- Compile each pattern once when rules load. `Pattern` is thread-safe; `Matcher` is not, so create one per evaluation.
- `Matcher.start(g)` and `end(g)` are UTF-16 indices into the `CharSequence`, the same unit as JavaScript string indices. Keep offsets in that unit end to end; convert to line:col only for CLI display.
- Run a rule's regex only after its keyword prefilter hits (case-insensitive). That is the main performance lever.

## JSON with Jackson

Build one strict `JsonMapper` for policies, rule files, and API payloads:

```java
JsonMapper mapper = JsonMapper.builder()
    .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
    .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
    .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
    .build();
```

Jackson deserializes records directly. Leave `FAIL_ON_MISSING_CREATOR_PROPERTIES` off unless the format has no optional fields: policy rules match on `severity`, `category`, or `ruleId`, so most `match` objects omit some keys; validate required fields in the policy validator instead, with precise paths. Jackson exception messages can quote the offending token, which may be part of a secret or an allowlist regex. Catch `JacksonException` at the boundary and map it to a fixed error code plus a JSON pointer path (`/rules/2/action`). Never forward `e.getMessage()` to a response, log, or CLI output.

## Exceptions and logging

- Exception messages carry rule ids, error codes, offsets, lengths, and paths. They never carry input text, secret values, tokens, salts, or policy allowlist regexes.
- Wrap third-party exceptions at the boundary and drop their message. Log the exception class and a code.
- If the repo has not chosen a logger, use `System.Logger` (no dependency). Log metadata only: action, rule ids, counts, durations, source.

## Concurrency

- The daemon runs requests on `Executors.newVirtualThreadPerTaskExecutor()`. Create virtual threads per task; never pool them.
- In Java 21 a virtual thread that blocks inside `synchronized` pins its carrier thread. Guard blocking I/O (file writes, socket writes) with `ReentrantLock` instead. Diagnose with `-Djdk.tracePinnedThreads=full`.
- Avoid `ThreadLocal` caches of heavy objects; with one virtual thread per task they are rebuilt every time.
- `GuardEngine.evaluate` must be safe to call concurrently. Keep loaded rules and policy immutable and swap them by replacing a reference.
- Make long evaluations cooperatively cancellable: check `Thread.currentThread().isInterrupted()` between rules so a timed-out request stops consuming CPU.

## Randomness, HMAC, and fingerprints

- Use `SecureRandom` for the salt (32 bytes) and the daemon token.
- `javax.crypto.Mac` is not thread-safe. Create it per evaluation: `Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(salt, "HmacSHA256"));`
- Fingerprint the secret group's UTF-8 bytes. `fp6` is `HexFormat.of().formatHex(mac.doFinal(bytes)).substring(0, 6)`.
- Inject the salt into the engine as bytes. Tests pass a fixed salt; only the daemon and CLI read the salt file.

## Files and directories

- Resolve platform directories in one class: macOS `~/Library/Application Support/Tinted` and `~/Library/Logs/Tinted`, XDG directories on Linux, `%APPDATA%` on Windows. Inject the resolved paths so tests use `@TempDir`.
- Set permissions at creation time, never by `chmod` after writing:

```java
Files.createFile(tmp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
```

- Directories holding the salt, `daemon.json`, or logs get `rwx------`. When the file system has no POSIX view (check `FileSystems.getDefault().supportedFileAttributeViews().contains("posix")`), use the platform alternative and document it.
- Write state files to a temp file in the same directory, then `Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE)`.

## Bounded work

- Reject input whose UTF-8 length exceeds the policy's `maxInputBytes` before scanning.
- Keep per-request timeouts in the daemon (200 ms for `/v1/check`).
- The core makes no network calls. Nothing in `core-engine` opens a socket.

## Before calling it done

Run `cd core && mvn -B verify`. For detection changes also run `java -jar core/core-cli/target/core-cli.jar scan < <fixture>` and confirm the output shows rule id, severity, position, length, and fingerprint, never the value. Report what passed and what remains unverified.
