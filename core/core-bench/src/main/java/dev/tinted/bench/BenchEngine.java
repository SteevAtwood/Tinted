package dev.tinted.bench;

import dev.tinted.engine.DefaultGuardEngine;
import dev.tinted.engine.GuardEngine;
import dev.tinted.engine.detection.RuleSet;
import dev.tinted.engine.policy.Policy;
import dev.tinted.engine.policy.PolicyLoader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/** The engine as the benchmarks run it: bundled rules, a policy that redacts, and a fixed salt. */
final class BenchEngine {
  private static final String POLICY =
      """
      {"id":"bench","version":1,"defaultAction":"REDACT","maxInputBytes":4194304,"rules":[]}
      """;

  private BenchEngine() {}

  static Policy policy() {
    return PolicyLoader.load(new ByteArrayInputStream(POLICY.getBytes(StandardCharsets.UTF_8)));
  }

  static GuardEngine create() {
    return new DefaultGuardEngine(RuleSet.bundled(), policy(), new byte[32]);
  }
}
