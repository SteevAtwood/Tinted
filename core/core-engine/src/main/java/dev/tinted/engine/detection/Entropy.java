package dev.tinted.engine.detection;

import java.util.HashMap;
import java.util.Map;

/** Shannon entropy over UTF-16 code units. */
final class Entropy {
  private Entropy() {}

  /** Bits per character of {@code text[start, end)}. */
  static double shannon(CharSequence text, int start, int end) {
    int length = end - start;
    if (length <= 0) {
      return 0;
    }
    Map<Character, Integer> counts = new HashMap<>();
    for (int i = start; i < end; i++) {
      counts.merge(text.charAt(i), 1, Integer::sum);
    }
    double bits = 0;
    for (int count : counts.values()) {
      double p = (double) count / length;
      bits -= p * (Math.log(p) / Math.log(2));
    }
    return bits;
  }
}
