package dev.tinted.engine.audit;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.Severity;
import dev.tinted.engine.model.Source;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class AuditEventTest {
  @Test
  void anEventCarriesOnlyTheAgreedMetadata() {
    assertThat(names(AuditEvent.class))
        .containsExactly("id", "timestamp", "source", "action", "findings", "durationMicros");
    assertThat(names(AuditEvent.AuditFinding.class))
        .containsExactly("ruleId", "category", "severity", "fingerprint", "action");
  }

  @Test
  void anEventIsMappedFromADecisionWithoutItsText() {
    Decision decision =
        new Decision(
            Action.REDACT,
            List.of(new Finding("rule", "category", Severity.HIGH, 3, 9, "0123456789abcdef")),
            Optional.of("redacted text"),
            "default",
            2_500,
            0);

    AuditEvent event =
        AuditEvent.of(7, Instant.EPOCH, Source.CLIPBOARD, decision, f -> Action.WARN);

    assertThat(event)
        .isEqualTo(
            new AuditEvent(
                7,
                "1970-01-01T00:00:00Z",
                Source.CLIPBOARD,
                Action.REDACT,
                List.of(
                    new AuditEvent.AuditFinding(
                        "rule", "category", Severity.HIGH, "0123456789abcdef", Action.WARN)),
                2));
  }

  private static List<String> names(Class<?> record) {
    return Stream.of(record.getRecordComponents()).map(RecordComponent::getName).toList();
  }
}
