package dev.tinted.engine.redaction;

import dev.tinted.engine.model.Finding;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Replaces finding spans with placeholders. Text around the spans stays byte-identical. */
public final class Redactor {
  private Redactor() {}

  /**
   * @param findings sorted by start and not overlapping
   */
  public static String redact(String text, List<Finding> findings) {
    // Secrets are told apart by their full fingerprint, so a short-fingerprint collision between
    // two different secrets gets a suffix and the same secret twice shares one placeholder.
    Map<String, List<String>> seen = new HashMap<>();
    StringBuilder out = new StringBuilder(text.length());
    int cursor = 0;
    for (Finding finding : findings) {
      String key = finding.ruleId() + ":" + Placeholder.shortFingerprint(finding.fingerprint());
      List<String> distinct = seen.computeIfAbsent(key, k -> new ArrayList<>());
      if (!distinct.contains(finding.fingerprint())) {
        distinct.add(finding.fingerprint());
      }
      int collision = distinct.indexOf(finding.fingerprint()) + 1;
      out.append(text, cursor, finding.start());
      out.append(Placeholder.format(finding.ruleId(), finding.fingerprint(), collision));
      cursor = finding.end();
    }
    out.append(text, cursor, text.length());
    return out.toString();
  }
}
