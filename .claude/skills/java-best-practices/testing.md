# Testing the Tinted core

JUnit 5 and AssertJ, run by `mvn -B verify`. Test output counts as output: the leak rules in `CLAUDE.md` apply to test names, assertion messages, and logs too, even though fixtures hold only fake values.

## Fixture-driven detector tests

Drive detector tests from `fixtures/manifest.json`. Resolve the fixtures directory from the module, not from the shell's working directory:

```xml
<!-- core-engine/pom.xml, surefire configuration -->
<systemPropertyVariables>
  <tinted.fixtures>${project.basedir}/../../fixtures</tinted.fixtures>
</systemPropertyVariables>
```

```java
static Stream<Arguments> cases() throws IOException {
  Path root = Path.of(System.getProperty("tinted.fixtures"));
  Manifest manifest = MAPPER.readValue(root.resolve("manifest.json").toFile(), Manifest.class);
  return manifest.cases().stream().map(c -> Arguments.of(c.id(), root.resolve(c.file()), c.expected()));
}

@ParameterizedTest(name = "{0}")
@MethodSource("cases")
void detectsExpectedFindings(String caseId, Path file, List<ExpectedFinding> expected) throws IOException {
  Decision decision = engine.evaluate(new GuardInput(Files.readString(file), Source.CLI, "default"));
  assertThat(ruleIdsAndSpans(decision)).as(caseId).containsExactlyInAnyOrderElementsOf(expected);
}
```

- Name parameterized tests by case id (`name = "{0}"`). The default display name prints every argument, which would put fixture text into reports.
- Pass paths and ids as arguments, not file contents.
- Assert on rule id, category, severity, and offsets. A true-positive case proves the finding; a false-positive case proves its absence.

## Leak tests and assertion hygiene

The record `toString` leak test, the canary approach, assertion hygiene (AssertJ prints actual values on failure), and the Phase 3 grep test are defined once in the `leak-safety` skill, in `tests.md`. Follow it; do not write a second variant here.

## Exception and log capture

- For every error path you add (invalid policy, oversized input, malformed JSON), assert the exception message and any CLI or HTTP error body do not contain the sentinel or the fixture value.
- With `System.Logger` on the default JUL backend, capture logs with a `java.util.logging.Handler` attached to the root logger in a JUnit extension. Store formatted messages and assert on them after each test.
- Capture `System.err` around CLI tests when the CLI prints errors.

## Determinism and idempotence

- Inject a fixed salt (`byte[32]` of a known pattern). Never read `~/Library` in tests.
- Same input and salt twice must give byte-identical `redactedText`.
- A different salt must change the placeholders.
- Re-scanning redacted output must give zero findings for the redacted rules.
- Use `@TempDir` for the salt file, `daemon.json`, and audit logs, and assert permissions: `assertThat(Files.getPosixFilePermissions(path)).isEqualTo(PosixFilePermissions.fromString("rw-------"));`

## Source rule check

Keep a test that fails when detection, policy, or redaction code references `java.util.regex`:

```java
@Test
void engineDoesNotReferenceJavaUtilRegex() throws IOException {
  try (Stream<Path> files = Files.walk(Path.of("src/main/java/dev/tinted/engine"))) {
    List<String> offenders = files.filter(p -> p.toString().endsWith(".java"))
        .filter(p -> readUnchecked(p).contains("java.util.regex"))
        .map(Path::toString).toList();
    assertThat(offenders).isEmpty();
  }
}
```

A text scan cannot reliably catch `String.matches`, `String.split`, `String.replaceAll`, and `String.replaceFirst`, which use `java.util.regex` internally, because RE2/J's `Matcher` and `Pattern` have methods with the same names. Treat those `String` calls as a review item in engine code, or use a bytecode-level check if the repo adopts one.

## Daemon integration tests

Start the daemon in-process on port 0 with temp directories and a fixed salt. Call it through the real loopback socket with `java.net.http.HttpClient`.

- `Host` is a restricted header in `java.net.http`. To test a non-loopback `Host`, send a raw request over `java.net.Socket`, or set `-Djdk.httpclient.allowRestrictedHeaders=host` in the surefire `argLine`. `Origin` can be set normally.
- Read SSE with `HttpResponse.BodyHandlers.ofInputStream()` on a separate thread and hand events over a `BlockingQueue`. Time delivery with `System.nanoTime()` from the moment `/v1/check` returns.
- Wait with deadlines (`queue.poll(1, SECONDS)`, `CountDownLatch.await`), not `Thread.sleep`.
- Collect everything the suite emits (captured logs, `audit.jsonl`, SSE bytes, error bodies) and grep it at the end for every fixture secret value. That grep is a Phase 3 acceptance check.
- Shut the daemon down in `@AfterEach` and assert `daemon.json` is gone.
