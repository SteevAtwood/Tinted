# Leak tests

Read this when adding a record, DTO, endpoint, event, log statement, or test that handles sensitive content. These tests turn the leak rule into something CI can fail on.

## Canary secrets

A canary is a fake secret, unique per test run, that matches a real rule so it travels the full detection path. After the run, every output channel is searched for it.

```java
static final String CANARY = "ghp_TINTEDCANARY" + randomAlnum(24);   // 36 chars after ghp_, verify against the rule
```

- Generate it from `SecureRandom` per run so a stale value in some cache cannot make a test pass.
- Assert first that the engine detects it. A canary the rules miss proves nothing.
- Search for the fixture secret values too (read them from `fixtures/manifest.json` spans), and for the canary in common encodings: as is, lower-cased, URL-encoded, and JSON-escaped.

## Record and model `toString`

Required by Phase 1 AC. Cover every record in the model package automatically, so a new record cannot be forgotten.

```java
@Test
void noModelToStringContainsContent() throws Exception {
    Path root = Path.of(GuardInput.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    Path pkg = root.resolve("dev/tinted/engine/model");
    try (Stream<Path> files = Files.list(pkg)) {
        for (Path f : files.filter(p -> p.toString().endsWith(".class")).toList()) {
            String name = "dev.tinted.engine.model." + f.getFileName().toString().replace(".class", "");
            Class<?> type = Class.forName(name);
            if (!type.isRecord()) continue;
            Object instance = newWithCanary(type);
            assertThat(instance.toString().contains(CANARY))
                .as("%s.toString() leaks content", type.getSimpleName())
                .isFalse();
        }
    }
}
```

`newWithCanary` reads `type.getRecordComponents()`, finds the canonical constructor with those types, and passes the canary for `String`/`CharSequence`/`SensitiveText`, `Optional.of(CANARY)` for `Optional`, `List.of()` for lists, the first constant for enums, and zero for numbers. This works while `target/classes` is a directory (Surefire); if the module is ever tested from a jar, switch to listing records explicitly plus a test that the list matches the package. Apply the same idea to daemon DTOs and `AuditEvent`.

## The grep test (Phase 3 AC)

Run the daemon integration suite with every output captured, then search all of it.

1. Point the daemon at a temp base directory so `daemon.json`, `audit.jsonl`, and any logs land there.
2. Capture logs with a handler on the logging backend in use (for `System.Logger` on JUL, a `Handler` on the root logger that stores formatted records), and capture `System.out`/`System.err` for the duration.
3. Record every HTTP response body, including errors (401, 403, 413, 503, malformed JSON), and every SSE event the test client receives.
4. After the suite (`@AfterAll` or a JUnit extension), assert that none of the captured text contains the canary or any fixture secret.

Drive the risky paths on purpose: malformed JSON whose string fields carry the canary, a wrong type for `mode` set to the canary, an oversize body ending in the canary, a policy file with an invalid allowlist regex containing the canary.

## Assertion hygiene

A failing assertion prints its actual value into test reports and CI logs. With fake values that is not a real leak, but it trains bad habits and pollutes captured output.

- Compare booleans or lengths for secret-bearing strings: `assertThat(out.contains(secret)).as("redacted output contains the secret").isFalse()`.
- Or replace the message: `assertThat(out).withFailMessage("redacted output contains secret (length %d)", secret.length()).doesNotContain(secret)`.
- Use parameterized test names built from rule id and fixture file name, never from fixture content.
- Vitest: `expect(json.includes(CANARY), "payload leaks canary").toBe(false)` instead of `expect(json).not.toContain(CANARY)`.

## App side (Vitest)

The renderer receives metadata only (§8). Test the functions that build IPC payloads, with a fake core response that includes `redactedText` and a canary.

```ts
import { describe, expect, it } from "vitest";

describe("feed events", () => {
  it("carry metadata only", () => {
    const event = toFeedEvent(fakeRedactDecision({ redactedText: `x ${CANARY} y` }), "clipboard");
    expect(Object.keys(event).sort()).toEqual(["action", "findings", "source"]);
    for (const f of event.findings) {
      expect(Object.keys(f).sort()).toEqual(["category", "fingerprint", "ruleId", "severity"]);
    }
    expect(JSON.stringify(event).includes(CANARY), "feed event leaks content").toBe(false);
  });
});
```

Also test the IPC layer itself: wrap the main-process `webContents.send` (or whatever channel helper the app uses) with a fake that records payloads during a clipboard-sensor test, then assert the recorded payloads contain no canary and no `redactedText` key. Main-process logging gets the same capture-and-search treatment as the daemon.

## Done when

- Adding a record with a `String` field and no `toString` override fails the build.
- The grep test covers logs, stdout/stderr, audit, SSE, and every error body, and fails if a canary appears.
- IPC payload tests pin the exact key sets sent to the renderer.
