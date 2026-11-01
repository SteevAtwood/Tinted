package dev.tinted.engine.audit;

import java.io.IOException;

/** Receives audit events. A slow or failing sink must not change the decision they describe. */
public interface AuditSink {
  void append(AuditEvent event) throws IOException;
}
