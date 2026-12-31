# Benchmarks with JMH

Benchmarks live in `core/core-bench` and ship as `core/core-bench/target/benchmarks.jar`. Phase 6 asks for `GuardEngine.evaluate()` on 1 KB, 10 KB, 100 KB, and 1 MB inputs, with and without findings, plus end-to-end `/v1/check` latency over loopback. The target (P95 under 10 ms for 10 KB on an M-series Mac) is a hypothesis to test. Report the real numbers whatever they are.

## Benchmark shape

```java
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 10, time = 1)
@Fork(2)
@State(Scope.Benchmark)
public class EvaluateBench {
  @Param({"1024", "10240", "102400", "1048576"})
  int sizeBytes;

  @Param({"none", "dense"})
  String findings;

  GuardEngine engine;
  GuardInput input;

  @Setup(Level.Trial)
  public void setUp() {
    engine = BenchEngines.withFixedSalt();
    input = new GuardInput(SyntheticText.generate(sizeBytes, findings, 42L), Source.CLI, "bench");
  }

  @Benchmark
  public Decision evaluate() {
    return engine.evaluate(input);
  }
}
```

- `Mode.SampleTime` reports percentiles (p0.50, p0.95, p0.99). Use it for latency claims; `AverageTime` hides the tail.
- Keep inputs in non-final `@State` fields so the JIT cannot constant-fold them.
- Return the result, or pass it to a `Blackhole`, so the JIT cannot remove the work.
- Build inputs in `@Setup(Level.Trial)`. Work done inside the benchmark method is measured.
- Avoid loops inside a benchmark method. If you need one, declare `@OperationsPerInvocation`.
- Keep at least one fork. `-f 0` is for debugging only; results without forking are not reportable.

## Synthetic input

- Generate code-like text (identifiers, braces, assignments, comments) from a seeded `SplittableRandom`. Random bytes rarely hit rule keywords and make the keyword prefilter look better than it is.
- For the `dense` variant, insert generated format-valid fakes at a fixed density, for example `"AKIA"` plus 16 random characters from the rule's alphabet (gitleaks' AWS rule uses `A-Z` and `2-7`; check the pinned rule). Values outside the alphabet never match and silently turn the `dense` variant into `none`. Generate them at runtime; do not commit them.
- Use a bench policy without the default `example|dummy` allowlist, or the documented example keys get dropped before evaluation and the benchmark measures the allowlist.
- Never print the generated text.

## Running

```bash
cd core && mvn -B -pl core-bench -am package
java -jar core/core-bench/target/benchmarks.jar EvaluateBench -rf json -rff evaluate.json
java -jar core/core-bench/target/benchmarks.jar EvaluateBench -prof gc   # allocation per op
```

`-prof gc` reports `gc.alloc.rate.norm` (bytes per operation). Large allocation per call usually means copying the input or building strings for findings that later get dropped.

Run on AC power, with other heavy apps closed, after the machine has cooled down. Laptop thermal throttling shows up as drift between forks.

## Loopback latency

Measure `/v1/check` with a small Java harness in `core-bench` (a plain `main`, not JMH): start the daemon, warm up with a few thousand requests, then send N requests with `HttpClient`, record `System.nanoTime()` deltas into a `long[]`, sort, and read P50/P95/P99. Report the payload size and whether the connection was reused.

## Reporting in docs/benchmarks.md

Record enough for someone else to reproduce and judge the numbers:

- date and commit hash;
- machine: chip, core count, memory, macOS version, power state;
- JDK vendor and exact version, JMH version, JVM flags;
- the exact command and parameters;
- a table of P50, P95, P99 per size and findings variant, plus allocation per op;
- caveats: noise between forks, anything that looked off.

State whether the target was met. If it was missed, say by how much and what the profile suggests. Do not round numbers in Tinted's favor.
