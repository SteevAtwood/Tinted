package dev.tinted.daemon;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.Severity;
import dev.tinted.engine.model.Source;
import java.util.List;
import java.util.function.Function;

/** JSON bodies of the API. Responses are built field by field, never from a whole engine type. */
final class ApiTypes {
  private ApiTypes() {}

  record CheckRequest(String text, Source source) {
    @Override
    public String toString() {
      return "CheckRequest[source="
          + source
          + ", length="
          + (text == null ? 0 : text.length())
          + "]";
    }
  }

  record ModeRequest(Mode mode) {}

  record AllowlistRequest(String fingerprint) {}

  /** {@code added} is false when the fingerprint was already allowed. */
  record AllowlistResponse(boolean added, int size) {}

  record FindingBody(
      String ruleId,
      String category,
      Severity severity,
      int start,
      int end,
      String fingerprint,
      Action action) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record CheckResponse(
      Action action,
      List<FindingBody> findings,
      String redactedText,
      String policyId,
      long durationNanos,
      Boolean skipped) {
    static CheckResponse of(Decision decision, Function<Finding, Action> actionFor) {
      return of(decision, actionFor, false);
    }

    static CheckResponse of(
        Decision decision, Function<Finding, Action> actionFor, boolean skipped) {
      return new CheckResponse(
          decision.action(),
          decision.findings().stream().map(f -> body(f, actionFor.apply(f))).toList(),
          decision.redactedText().orElse(null),
          decision.policyId(),
          decision.durationNanos(),
          skipped ? Boolean.TRUE : null);
    }

    private static FindingBody body(Finding f, Action action) {
      return new FindingBody(
          f.ruleId(), f.category(), f.severity(), f.start(), f.end(), f.fingerprint(), action);
    }

    @Override
    public String toString() {
      return "CheckResponse[action=" + action + ", findings=" + findings.size() + "]";
    }
  }

  record HealthResponse(String status, String version, Mode mode) {}

  record StatusResponse(
      Mode mode,
      String version,
      String policyId,
      int ruleCount,
      int maxInputBytes,
      int allowlistSize,
      Counters.Snapshot counters) {}

  record ShutdownResponse(String status) {}

  record RuleBody(String id, String name) {}

  record RulesResponse(List<RuleBody> rules) {}

  record ErrorResponse(ErrorBody error) {
    static ErrorResponse of(ApiError error) {
      return new ErrorResponse(new ErrorBody(error.code));
    }
  }

  record ErrorBody(String code) {}
}
