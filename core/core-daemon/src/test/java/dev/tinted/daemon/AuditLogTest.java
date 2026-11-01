package dev.tinted.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.tinted.engine.audit.AuditEvent;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Severity;
import dev.tinted.engine.model.Source;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuditLogTest {
  private static final long LINE_BYTES = lineBytes();

  @TempDir Path dir;

  private static AuditEvent event(long id) {
    return new AuditEvent(
        id,
        "2026-01-01T00:00:00Z",
        Source.CLIPBOARD,
        Action.REDACT,
        List.of(
            new AuditEvent.AuditFinding(
                "rule", "category", Severity.HIGH, "0123456789abcdef", Action.REDACT)),
        12);
  }

  private static long lineBytes() {
    try {
      return Json.bytes(event(1000)).length + 1;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private Path log() {
    return dir.resolve("audit.jsonl");
  }

  private static List<Long> ids(Path file) throws IOException {
    List<Long> ids = new ArrayList<>();
    for (String line : Files.readAllLines(file)) {
      JsonNode node = Json.MAPPER.readTree(line);
      ids.add(node.get("id").asLong());
    }
    return ids;
  }

  @Test
  void eachEventIsOneJsonLineInAPrivateFile() throws Exception {
    try (AuditLog audit = new AuditLog(log(), 1024 * 1024)) {
      audit.append(event(1));
      audit.append(event(2));
    }

    assertThat(ids(log())).containsExactly(1L, 2L);
    assertThat(Files.getPosixFilePermissions(log()))
        .isEqualTo(PosixFilePermissions.fromString("rw-------"));
  }

  @Test
  void anExistingLogKeepsGrowingAndGetsPrivate() throws Exception {
    Files.writeString(log(), Json.MAPPER.writeValueAsString(event(1)) + "\n");
    Files.setPosixFilePermissions(log(), PosixFilePermissions.fromString("rw-r--r--"));

    try (AuditLog audit = new AuditLog(log(), 1024 * 1024)) {
      audit.append(event(2));
    }

    assertThat(ids(log())).containsExactly(1L, 2L);
    assertThat(Files.getPosixFilePermissions(log()))
        .isEqualTo(PosixFilePermissions.fromString("rw-------"));
  }

  @Test
  void aFullFileRotatesAndOnlyThreeArchivesStay() throws Exception {
    try (AuditLog audit = new AuditLog(log(), LINE_BYTES)) {
      for (long id = 1000; id < 1006; id++) {
        audit.append(event(id));
      }
    }

    assertThat(ids(log())).containsExactly(1005L);
    assertThat(ids(dir.resolve("audit.1.jsonl"))).containsExactly(1004L);
    assertThat(ids(dir.resolve("audit.2.jsonl"))).containsExactly(1003L);
    assertThat(ids(dir.resolve("audit.3.jsonl"))).containsExactly(1002L);
    assertThat(dir.resolve("audit.4.jsonl")).doesNotExist();
    assertThat(Files.getPosixFilePermissions(dir.resolve("audit.2.jsonl")))
        .isEqualTo(PosixFilePermissions.fromString("rw-------"));
  }

  @Test
  void theDefaultLimitIsFiveMegabytes() {
    assertThat(AuditLog.MAX_BYTES).isEqualTo(5L * 1024 * 1024);
  }

  @Test
  void aLineLargerThanTheLimitIsStillWritten() throws Exception {
    try (AuditLog audit = new AuditLog(log(), 1)) {
      audit.append(event(1));
    }

    assertThat(ids(log())).containsExactly(1L);
  }

  @Test
  void concurrentAppendsNeverInterleaveLines() throws Exception {
    try (AuditLog audit = new AuditLog(log(), 1024 * 1024)) {
      List<CompletableFuture<Void>> writers = new ArrayList<>();
      for (int w = 0; w < 8; w++) {
        long base = w * 1000L;
        writers.add(
            CompletableFuture.runAsync(
                () -> {
                  for (long i = 0; i < 100; i++) {
                    try {
                      audit.append(event(base + i));
                    } catch (IOException e) {
                      throw new IllegalStateException(e.getClass().getName());
                    }
                  }
                }));
      }
      writers.forEach(CompletableFuture::join);
    }

    assertThat(ids(log())).hasSize(800).doesNotHaveDuplicates();
  }

  @Test
  void aLineCutShortByAFullDiskDoesNotSwallowTheNextEvent() throws Exception {
    Files.writeString(log(), "{\"id\":1,\"cut\":");

    try (AuditLog audit = new AuditLog(log(), 1024 * 1024)) {
      audit.append(event(2));
    }

    List<String> lines = Files.readAllLines(log());
    assertThat(lines).hasSize(2);
    assertThat(Json.MAPPER.readTree(lines.get(1)).get("id").asLong()).isEqualTo(2);
  }

  @Test
  void anEventAfterCloseIsIgnored() throws Exception {
    AuditLog audit = new AuditLog(log(), 1024);
    audit.append(event(1));
    audit.close();

    audit.append(event(2));

    assertThat(ids(log())).containsExactly(1L);
  }

  @Test
  void aFailedWriteThrowsAndTheNextAppendRecovers() throws Exception {
    Path blocked = dir.resolve("blocked");
    Files.createDirectory(blocked);
    Path file = blocked.resolve("audit.jsonl");
    Files.setPosixFilePermissions(blocked, PosixFilePermissions.fromString("r-x------"));
    try (AuditLog audit = new AuditLog(file, 1024)) {
      boolean failed = false;
      try {
        audit.append(event(1));
      } catch (IOException e) {
        failed = true;
      }
      assertThat(failed).isTrue();

      Files.setPosixFilePermissions(blocked, PosixFilePermissions.fromString("rwx------"));
      audit.append(event(2));
    }

    assertThat(ids(file)).containsExactly(2L);
  }
}
