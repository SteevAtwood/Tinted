package dev.tinted.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tinted.daemon.ApiTypes.CheckRequest;
import dev.tinted.daemon.ApiTypes.CheckResponse;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Source;
import java.util.List;
import org.junit.jupiter.api.Test;

class DaemonToStringLeakTest {
  private static final String CANARY = "CANARY-text-or-token";

  @Test
  void aCheckRequestPrintsOnlyItsLength() {
    assertThat(new CheckRequest(CANARY, Source.CLIPBOARD).toString().contains(CANARY)).isFalse();
  }

  @Test
  void aCheckResponsePrintsNoRedactedText() {
    CheckResponse response =
        new CheckResponse(Action.REDACT, List.of(), CANARY, "default", 0, null);

    assertThat(response.toString().contains(CANARY)).isFalse();
  }

  @Test
  void daemonFileContentsPrintNoToken() {
    assertThat(new DaemonFile.Contents(1, CANARY, 2, "v").toString().contains(CANARY)).isFalse();
  }
}
