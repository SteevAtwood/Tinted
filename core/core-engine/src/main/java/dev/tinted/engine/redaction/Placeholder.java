package dev.tinted.engine.redaction;

import com.google.re2j.Pattern;
import java.util.Locale;

/** The text that replaces a secret: {@code [[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]}. */
public final class Placeholder {
  private static final int SHORT_FINGERPRINT = 6;
  private static final Pattern FORM =
      Pattern.compile("\\[\\[TINT:([A-Z0-9_]+):[0-9a-f]{6}(?:-[0-9]{1,4})?\\]\\]");

  private Placeholder() {}

  /** Matches any placeholder inside a text. Group 1 is the rule slot. */
  public static Pattern pattern() {
    return FORM;
  }

  /** How a rule id appears in a placeholder. */
  public static String ruleSlot(String ruleId) {
    return ruleId.toUpperCase(Locale.ROOT).replace('-', '_');
  }

  public static String shortFingerprint(String fingerprint) {
    return fingerprint.substring(0, SHORT_FINGERPRINT);
  }

  /**
   * @param collision 1 for the first secret with this rule and short fingerprint in an input, 2 for
   *     the next distinct one, and so on
   */
  public static String format(String ruleId, String fingerprint, int collision) {
    String rule = ruleSlot(ruleId);
    String suffix = collision > 1 ? "-" + collision : "";
    return "[[TINT:" + rule + ":" + shortFingerprint(fingerprint) + suffix + "]]";
  }
}
