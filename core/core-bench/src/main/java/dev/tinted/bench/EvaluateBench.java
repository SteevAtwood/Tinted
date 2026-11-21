package dev.tinted.bench;

import dev.tinted.engine.GuardEngine;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.GuardInput;
import dev.tinted.engine.model.Source;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * {@code GuardEngine.evaluate} on 1 KB, 10 KB, 100 KB, and 1 MB of code-like text, with no secrets,
 * one, or one on every tenth line. Sample time, so the tail shows.
 */
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 10, time = 1)
@Fork(2)
@State(Scope.Benchmark)
public class EvaluateBench {
  @Param({"1024", "10240", "102400", "1048576"})
  int sizeBytes;

  @Param({"none", "sparse", "dense"})
  String findings;

  GuardEngine engine;
  GuardInput input;

  @Setup(Level.Trial)
  public void setUp() {
    engine = BenchEngine.create();
    input = new GuardInput(SyntheticText.generate(sizeBytes, findings, 42L), Source.CLI, "bench");
  }

  @Benchmark
  public Decision evaluate() {
    return engine.evaluate(input);
  }
}
