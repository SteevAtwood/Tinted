package dev.tinted.daemon;

import dev.tinted.engine.GuardEngine;
import dev.tinted.engine.InputTooLargeException;
import dev.tinted.engine.audit.AuditEvent;
import dev.tinted.engine.audit.AuditSink;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.GuardInput;
import dev.tinted.engine.model.Source;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/** Runs one check under its deadline, then records it. Owns the mode. */
final class Checker implements AutoCloseable {
  private static final System.Logger LOG = System.getLogger(Checker.class.getName());
  private static final int QUEUED_SCANS = 16;
  private static final int CHARS_PER_EXTRA_MILLI = 1024;

  private final GuardEngine engine;
  private final String policyId;
  private final Duration timeout;
  private final Counters counters;
  private final List<AuditSink> sinks;
  private final Function<Finding, Action> actionFor;
  private final ExecutorService scans;
  private final AtomicLong nextEventId = new AtomicLong();
  private final Decision skipped;
  private volatile Mode mode = Mode.ON;

  Checker(
      GuardEngine engine,
      String policyId,
      Duration timeout,
      Counters counters,
      List<AuditSink> sinks,
      Function<Finding, Action> actionFor) {
    this.engine = engine;
    this.policyId = policyId;
    this.timeout = timeout;
    this.counters = counters;
    this.sinks = List.copyOf(sinks);
    this.actionFor = actionFor;
    this.skipped = new Decision(Action.ALLOW, List.of(), Optional.empty(), policyId, 0, 0);
    // A scan that missed its deadline keeps its thread until the engine notices the interrupt. The
    // bounds stop a burst of those from taking every core.
    int threads = Math.max(2, Runtime.getRuntime().availableProcessors() / 2);
    this.scans =
        new ThreadPoolExecutor(
            threads,
            threads,
            0,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUED_SCANS),
            Thread.ofPlatform().daemon().name("tinted-scan-", 0).factory());
  }

  Mode mode() {
    return mode;
  }

  void setMode(Mode mode) {
    this.mode = mode;
  }

  /** True for the answer given while paused: nothing was scanned, which is not a clean result. */
  boolean wasSkipped(Decision decision) {
    return decision == skipped;
  }

  Decision check(String text, Source source) {
    counters.checks.increment();
    if (mode == Mode.OFF) {
      counters.skippedOff.increment();
      return skipped;
    }
    counters.scans.increment();
    GuardInput input = new GuardInput(text, source, policyId);
    Decision decision = run(() -> engine.evaluate(input), text.length());
    counters.record(decision);
    // A check that found nothing is not an event: the log should not become a timeline of copies.
    if (!decision.findings().isEmpty()) {
      publish(
          AuditEvent.of(nextEventId.incrementAndGet(), Instant.now(), source, decision, actionFor));
    }
    return decision;
  }

  /**
   * The user pressed Clean. Works in any mode, because the choice is theirs. The check that found
   * these secrets was already recorded, so this adds no event and no second count on the feed.
   */
  Decision redact(String text, Source source) {
    counters.redactions.increment();
    GuardInput input = new GuardInput(text, source, policyId);
    return run(() -> engine.redactAll(input), text.length());
  }

  private Decision run(Callable<Decision> work, int chars) {
    Future<Decision> scan;
    try {
      scan = scans.submit(work);
    } catch (RejectedExecutionException e) {
      counters.busy.increment();
      throw new ApiError.Failure(ApiError.BUSY);
    }
    try {
      return scan.get(deadline(timeout, chars).toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      scan.cancel(true);
      counters.timeouts.increment();
      throw new ApiError.Failure(ApiError.TIMEOUT);
    } catch (InterruptedException e) {
      scan.cancel(true);
      Thread.currentThread().interrupt();
      throw new ApiError.Failure(ApiError.INTERNAL);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof InputTooLargeException) {
        counters.tooLarge.increment();
        throw new ApiError.Failure(ApiError.PAYLOAD_TOO_LARGE);
      }
      // The class name only: the engine saw the input, so its messages are not trusted here.
      LOG.log(System.Logger.Level.WARNING, "scan failed: " + e.getCause().getClass().getName());
      throw new ApiError.Failure(ApiError.INTERNAL);
    }
  }

  /**
   * The base plus 1 ms per 1024 chars. A fixed deadline small enough for a typical copy would leave
   * text inside the policy's limit with no verdict at all. Chars and not bytes, because the scan
   * walks chars.
   */
  static Duration deadline(Duration base, int chars) {
    return base.plusMillis(chars / CHARS_PER_EXTRA_MILLI);
  }

  private void publish(AuditEvent event) {
    for (AuditSink sink : sinks) {
      try {
        sink.append(event);
      } catch (IOException | RuntimeException e) {
        // The user still needs the decision, so a full disk costs a counter and not protection.
        counters.auditFailures.increment();
        LOG.log(System.Logger.Level.WARNING, "audit sink failed: " + e.getClass().getName());
      }
    }
  }

  @Override
  public void close() {
    scans.shutdownNow();
  }
}
